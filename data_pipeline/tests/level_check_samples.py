"""Valid level-check components for the tests, and a stand-in model that answers every prompt with them.

Nothing here talks to a model. A component is made of invented letter-words (`tok`), so every stem, topic and
quote is its own and two papers never repeat each other; the text is built to the blueprint's word ranges and
sentence lengths, and each question quotes a sentence that is really in its text.
"""

from __future__ import annotations

import copy
import hashlib
import re

from level_check import blueprint as bp
from level_check import build

# Mean words per sentence, comfortably inside every level's ceiling and floor.
READING_SENTENCE = {"A1": 6, "A2": 8, "B1": 10, "B2": 16, "C1": 20}
LISTENING_SENTENCE = {"A1": 6, "A2": 8, "B1": 10, "B2": 14, "C1": 18}
EXPLANATION = "Đáp án đúng vì cấu trúc của câu cần dạng này; các lựa chọn còn lại không hợp về ngữ pháp."
NAMES = ["Anna", "Ben", "Chloe"]


def tok(*parts) -> str:
    """An invented eight-letter word, the same for the same parts and unlike any other."""
    digest = hashlib.sha1("|".join(map(str, parts)).encode()).digest()
    return "".join(chr(97 + b % 26) for b in digest[:8])


def sentences(count: int, length: int, *seed) -> list[str]:
    return [" ".join(tok(*seed, i, j) for j in range(length)) + "." for i in range(count)]


def choice(*seed, correct: int = 0, **extra) -> dict:
    """A question whose correct option is shorter than the wrong ones, so it is never 'the longest'."""
    options = [" ".join(tok(*seed, "wrong", i) for _ in range(2)) for i in range(4)]
    options[correct] = tok(*seed, "right")
    return {"stem": f"{tok(*seed, 'a')} ___ {tok(*seed, 'b')} {tok(*seed, 'c')}.", "options": options,
            "answer": correct, "explanation_vi": EXPLANATION, **extra}


def valid_plan(paper: int = 0) -> dict:
    return {"title": f"Paper {tok('title', paper)}",
            "reading": [f"{tok('r', paper, lv, 1)} {tok('r', paper, lv, 2)}" for lv in bp.LEVELS],
            "listening": [f"{tok('l', paper, lv, 1)} {tok('l', paper, lv, 2)}" for lv in bp.LEVELS],
            "speaking": f"{tok('s', paper, 1)} {tok('s', paper, 2)}"}


def valid_reading(level: str, paper: int = 0) -> dict:
    want = bp.READING[level]
    length = READING_SENTENCE[level]
    count = ((want.passage_words[0] + want.passage_words[1]) // 2) // length
    body = sentences(count, length, "passage", paper, level)
    questions = []
    for i, kind in enumerate(k for k, n in bp.READING_KINDS.items() for _ in range(n)):
        extra = {"kind": kind}
        if kind == "comprehension":
            extra["evidence"] = body[0] if i % 2 == 0 else body[-1]
        questions.append(choice("reading", paper, level, i, correct=i % 4, **extra))
    return {"topic": f"{tok('r', paper, level, 1)} {tok('r', paper, level, 2)}",
            "passage": {"title": f"Title {tok('t', paper, level)}", "text": " ".join(body)},
            "questions": questions}


def valid_listening(level: str, paper: int = 0) -> dict:
    want = bp.LISTENING[level]
    length = LISTENING_SENTENCE[level]
    count = ((want.words[0] + want.words[1]) // 2) // length
    body = sentences(count, length, "recording", paper, level)
    people = want.speakers[0]
    speakers = [{"name": NAMES[i], "accent": want.accents[i % len(want.accents)],
                 "gender": bp.GENDERS[i % 2]} for i in range(people)]
    lines = [{"speaker": speakers[n % people]["name"], "text": " ".join(body[i:i + 2])}
             for n, i in enumerate(range(0, count, 2))]
    if people > 1 and len(lines) < people:
        raise AssertionError("sample too short for its speakers")
    marks = [0, count // 3, 2 * count // 3, count - 1]  # in the order of the recording
    questions = [choice("listening", paper, level, i, correct=(i + 1) % 4, evidence=body[at])
                 for i, at in enumerate(marks)]
    return {"topic": f"{tok('l', paper, level, 1)} {tok('l', paper, level, 2)}", "speakers": speakers,
            "transcript": lines, "questions": questions}


def valid_speaking(paper: int = 0) -> dict:
    return {
        "part1": [f"Tell me about {tok('p1', paper, i)} {tok('p1', paper, i, 'b')}?" for i in range(3)],
        "part2": {"cue": f"Describe {tok('p2', paper)} {tok('p2', paper, 'b')} you know.",
                  "points": [f"what {tok('pt', paper, i)}" for i in range(3)],
                  "explain": f"and explain why {tok('ex', paper)}."},
        "part3": [f"Do you think {tok('p3', paper, i)} and {tok('p3', paper, i, 'b')} will matter more than "
                  f"{tok('p3', paper, i, 'c')} in the future of society?" for i in range(3)],
    }


def valid_components(paper: int = 0) -> dict[str, dict]:
    return {"plan": valid_plan(paper),
            **{f"reading-{lv}": valid_reading(lv, paper) for lv in bp.LEVELS},
            **{f"listening-{lv}": valid_listening(lv, paper) for lv in bp.LEVELS},
            "speaking": valid_speaking(paper)}


def valid_paper(paper: int = 0, seed: str = "lc-test") -> dict:
    parts = valid_components(paper)
    return build.build_paper(parts["plan"]["title"], {lv: parts[f"reading-{lv}"] for lv in bp.LEVELS},
                             {lv: parts[f"listening-{lv}"] for lv in bp.LEVELS}, parts["speaking"], seed)


class StandIn:
    """A model that answers each prompt with a valid component of the paper it is on.

    `broken[component]` lists replies to give first (a component that fails once, or never). The paper number
    moves on each time a plan is asked for, so one StandIn can write several papers in a row, each with its own
    topics and stems.
    """

    def __init__(self, broken: dict[str, list[dict]] | None = None):
        self.broken = {k: list(v) for k, v in (broken or {}).items()}
        self.paper = -1
        self.calls: list[list[dict]] = []

    @staticmethod
    def component(ask: str) -> str:
        if ask.startswith("Plan one level check paper"):
            return "plan"
        for kind in ("Reading block", "Listening recording"):
            found = re.match(rf"Write the {kind} for CEFR level (\w\d)", ask)
            if found:
                return f"{kind.split()[0].lower()}-{found.group(1)}"
        if ask.startswith("Write the Speaking tasks"):
            return "speaking"
        raise AssertionError(f"unrecognised prompt: {ask[:60]}")

    def complete(self, messages: list[dict]) -> dict:
        self.calls.append(messages)
        component = self.component(messages[1]["content"])
        if component == "plan":
            self.paper += 1
        if self.broken.get(component):
            return self.broken[component].pop(0)
        return copy.deepcopy(valid_components(self.paper)[component])
