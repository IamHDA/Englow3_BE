"""What every AI-written level-check component must satisfy before it is built into a paper.

Each check returns plain-English problems; an empty list means the component is accepted. The problems
go back to the model verbatim (generators/generate_ielts_set.write), so they say what to change, not
just what is wrong. Nothing here raises on a malformed reply: a model that sends a string where a list
belongs is told so like any other mistake.

Component shapes (the model's replies):

    plan       {"title": str, "reading": [5 x str], "listening": [5 x str], "speaking": str}
    reading    {"topic": str, "passage": {"title": str, "text": str},
                "questions": [{"kind": "grammar" | "vocabulary" | "comprehension", "stem": str,
                               "options": [4 x str], "answer": 0-3, "explanation_vi": str,
                               "evidence": str  (comprehension only)}]}
    listening  {"topic": str, "speakers": [{"name", "accent", "gender"}],
                "transcript": [{"speaker": str, "text": str}],
                "questions": [{"stem", "options", "answer", "explanation_vi", "evidence"}]}
    speaking   {"part1": [3 x str], "part2": {"cue": str, "points": [3 x str], "explain": str},
                "part3": [3 x str]}

`check_paper` then checks the built authoring JSON itself, so a mistake in the builder is caught as well.
"""

from __future__ import annotations

import math
import re
from collections import Counter
from collections.abc import Iterable

from ielts import rules as ielts_rules  # re-exported by the package: it has no module file of its own
from ielts.topics import taken

from level_check import blueprint as bp
from level_check import history

Source = ielts_rules.Source
normalise = ielts_rules.normalise
words = ielts_rules.words
COPIED_HEARD_OPTION = ielts_rules.COPIED_HEARD_OPTION
COPIED_READ_OPTION = ielts_rules.COPIED_READ_OPTION

GAP = re.compile(r"_{3,}")
# Vietnamese letters that no other language written in the Latin alphabet here uses together.
VIETNAMESE = re.compile(
    "[ăâđêôơưàáạảãầấậẩẫằắặẳẵèéẹẻẽềếệểễìíịỉĩòóọỏõồốộổỗờớợởỡùúụủũừứựửữỳýỵỷỹ]", re.IGNORECASE
)
# An option that points at the other options cannot survive the answer positions being balanced, and
# is not a real answer anyway.
POINTS_AT_OPTIONS = re.compile(r"\b(?:all|none) of (?:the )?above\b|\bboth [A-D]\b|\b[A-D] (?:and|&) [A-D]\b")
# An explanation that names a letter would be wrong after the options are reordered.
NAMES_A_LETTER = re.compile(r"\b(?:đáp án|phương án|lựa chọn|option|answer|choice)\s+\(?[A-Da-d]\b", re.IGNORECASE)
NOT_SPEECH = re.compile(r"[\[\]()*#<>]")  # stage directions and markdown would be read out loud
MAX_STEM_WORDS = 60
MIN_EXPLANATION_CHARS = 20
# From this level the correct option must reword the text; below it a learner is meant to be able to match.
COPY_CHECK_FROM = ("B1", "B2", "C1")
LONGEST_SHARE = 0.35  # of the questions of a component or paper whose correct option is the longest
POSITION_SHARE = (0.2, 0.3)  # each of A-D is the correct answer in this share of the objective questions
GAPPED = ("grammar", "vocabulary")


# --- Helpers -------------------------------------------------------------------------------------------


def _text(value) -> str:
    return value.strip() if isinstance(value, str) else ""


def sentences(text: str) -> list[str]:
    parts = re.split(r"(?<=[.!?…])\s+|\n+", text.strip())
    return [p for p in parts if p.strip()]


def mean_sentence_words(text: str) -> float:
    found = sentences(text)
    return sum(words(s) for s in found) / len(found) if found else 0.0


def topics_of(plan: dict) -> dict[str, str]:
    """What a finished paper used up, by slot, for the next plan to avoid."""
    slots = {f"reading-{level}": topic for level, topic in zip(bp.LEVELS, plan.get("reading", []), strict=False)}
    slots |= {f"listening-{level}": topic for level, topic in zip(bp.LEVELS, plan.get("listening", []), strict=False)}
    slots["speaking"] = plan.get("speaking", "")
    return {slot: topic for slot, topic in slots.items() if topic}


# --- Plan ----------------------------------------------------------------------------------------------


def check_plan(plan: dict, used: list[dict]) -> list[str]:
    """Fresh topics: none repeats the record (`used`, in seeds/level_check/topics.json's format) or another."""
    problems: list[str] = []
    if not isinstance(plan, dict):
        return ["plan: reply with one JSON object."]
    if not _text(plan.get("title")):
        problems.append("plan: give a short title for the paper.")
    for field in ("reading", "listening"):
        value = plan.get(field)
        if not isinstance(value, list) or len(value) != len(bp.LEVELS) or not all(_text(t) for t in value):
            problems.append(f"plan: give exactly {len(bp.LEVELS)} {field} topics, one per level A1-C1, each a string.")
    if not _text(plan.get("speaking")):
        problems.append("plan: give the speaking theme.")
    if problems:
        return problems
    chosen = [*plan["reading"], *plan["listening"], plan["speaking"]]
    earlier: list[dict] = []
    for topic in chosen:
        repeat = taken(topic, used) or taken(topic, earlier)
        if repeat:
            problems.append(f"{topic!r} repeats a topic already used ({repeat!r}); choose another.")
        earlier.append({"topic": topic})
    return problems


# --- One objective question ----------------------------------------------------------------------------


def check_question(q, where: str, kind: str, level: str, source: Source | None) -> list[str]:
    """A four-option question: stem, options, one answer, a Vietnamese explanation, and (when it is about
    a text) the words of the text that settle it."""
    if not isinstance(q, dict):
        return [f"{where}: a question must be an object."]
    problems: list[str] = []
    stem = _text(q.get("stem"))
    if not stem:
        problems.append(f"{where}: give the stem.")
    elif words(stem) > MAX_STEM_WORDS:
        problems.append(f"{where}: the stem is {words(stem)} words; keep it under {MAX_STEM_WORDS}.")
    if kind in GAPPED and stem and len(GAP.findall(stem)) != 1:
        problems.append(f"{where}: a {kind} item is one sentence with exactly one gap written ___.")

    options = q.get("options")
    correct: str | None = None
    if not isinstance(options, list) or len(options) != bp.OPTIONS or not all(isinstance(o, str) for o in options):
        problems.append(f"{where}: give exactly {bp.OPTIONS} options, each a string.")
    else:
        clean = [o.strip() for o in options]
        if any(not o for o in clean):
            problems.append(f"{where}: an option is empty.")
        elif len({history.normalise(o) for o in clean}) != len(clean):  # a full stop is not a difference
            problems.append(f"{where}: two options say the same thing; the four must differ.")
        if any(POINTS_AT_OPTIONS.search(o) for o in clean):
            problems.append(f"{where}: no option may refer to the other options (all of the above, both A and B).")
        answer = q.get("answer")
        if isinstance(answer, bool) or not isinstance(answer, int) or not 0 <= answer < bp.OPTIONS:
            problems.append(f"{where}: answer must be the index, 0 to {bp.OPTIONS - 1}, of the one correct option.")
        else:
            correct = clean[answer]

    explanation = _text(q.get("explanation_vi"))
    if len(explanation) < MIN_EXPLANATION_CHARS or not VIETNAMESE.search(explanation):
        problems.append(
            f"{where}: explanation_vi must explain in Vietnamese why the answer is right and why the "
            "tempting option is wrong (at least a sentence)."
        )
    elif NAMES_A_LETTER.search(explanation):
        problems.append(f"{where}: explanation_vi must quote the words, not name a letter; the options are reordered.")

    if source is not None:
        medium = "recording" if kind == "listening" else "passage"
        quote = _text(q.get("evidence"))
        if not quote:
            problems.append(f'{where}: give "evidence" - the exact words of the {medium} that settle the answer.')
        elif source.find(quote) < 0:
            problems.append(
                f"{where}: the evidence {quote!r} is not in the {medium} word for word; copy the exact words.")
        if correct and level in COPY_CHECK_FROM:
            run = COPIED_HEARD_OPTION if kind == "listening" else COPIED_READ_OPTION
            copied = source.copied(correct, run)
            if copied:
                problems.append(
                    f"{where}: the correct option repeats the {medium} word for word ({copied!r}); reword it "
                    "(synonyms, another word class) so that matching words is not enough - only a wrong option "
                    "may echo the text."
                )
    return problems


def _longest_correct(questions: list[dict]) -> int:
    count = 0
    for q in questions:
        options, answer = q.get("options"), q.get("answer")
        if (isinstance(options, list) and isinstance(answer, int) and not isinstance(answer, bool)
                and 0 <= answer < len(options)):
            sizes = [len(str(o)) for o in options]
            if sizes[answer] > max(s for i, s in enumerate(sizes) if i != answer):
                count += 1
    return count


def check_longest(questions: list[dict], where: str) -> list[str]:
    """The correct option is not the longest more often than chance (docs/exam-quality-bar.md, B-2)."""
    limit = math.floor(LONGEST_SHARE * len(questions))
    longest = _longest_correct(questions)
    if longest > limit:
        return [
            f"{where}: the correct option is the longest in {longest} of {len(questions)} questions (at most "
            f"{limit}); make the wrong options as long and as detailed as the right one."
        ]
    return []


def check_stems(stems: list[str], seen: Iterable[str], where: str) -> list[str]:
    """No stem repeats one of an earlier component, an earlier paper, or one before it in this component."""
    problems: list[str] = []
    earlier = list(seen)
    for i, stem in enumerate(stems, 1):
        hit = history.repeated(stem, earlier)
        if hit:
            problems.append(
                f"{where}, question {i}: the stem repeats an earlier question ({hit!r}); write a different one.")
        earlier.append(stem)
    return problems


# --- Reading, Listening, Speaking components -----------------------------------------------------------


def check_reading(level: str, spec: dict, seen: Iterable[str] = ()) -> list[str]:
    where = f"Reading {level}"
    want = bp.READING[level]
    if not isinstance(spec, dict):
        return [f"{where}: reply with one JSON object."]
    problems: list[str] = []
    if not _text(spec.get("topic")):
        problems.append(f"{where}: give the topic.")

    passage = spec.get("passage")
    text = ""
    if not isinstance(passage, dict) or not _text(passage.get("title")) or not _text(passage.get("text")):
        problems.append(f'{where}: give "passage" as {{"title": ..., "text": ...}}.')
    else:
        text = passage["text"].strip()
        count = words(text)
        low, high = want.passage_words
        if not low <= count <= high:
            problems.append(f"{where}: the passage is {count} words; it must be {low}-{high} for {level}.")
        mean = mean_sentence_words(text)
        floor, ceiling = want.sentence_words
        if mean > ceiling:
            problems.append(
                f"{where}: the sentences average {mean:.1f} words; for {level} keep them under {ceiling} "
                "(shorter sentences, simpler structure)."
            )
        elif mean < floor:
            problems.append(
                f"{where}: the sentences average {mean:.1f} words; {level} text needs at least {floor} "
                "(subordinate clauses, longer constructions)."
            )

    questions = spec.get("questions")
    if not isinstance(questions, list) or not all(isinstance(q, dict) for q in questions):
        return problems + [f"{where}: give questions as a list of objects."]
    kinds = Counter(q.get("kind") for q in questions)
    if len(questions) != bp.READING_PER_LEVEL or any(kinds[k] != n for k, n in bp.READING_KINDS.items()):
        problems.append(
            f"{where}: give exactly " + ", ".join(f"{n} {k}" for k, n in bp.READING_KINDS.items())
            + f" questions ({bp.READING_PER_LEVEL} in all); found "
            + (", ".join(f"{n} {k}" for k, n in kinds.items()) or "none")
            + "."
        )
    source = Source(text) if text else None
    for i, q in enumerate(questions, 1):
        kind = q.get("kind")
        passage_bound = kind == "comprehension"
        problems += check_question(q, f"{where}, question {i}", str(kind), level, source if passage_bound else None)
    problems += check_longest(questions, where)
    problems += check_stems([_text(q.get("stem")) for q in questions if _text(q.get("stem"))], seen, where)
    return problems


def check_listening(level: str, spec: dict, seen: Iterable[str] = ()) -> list[str]:
    where = f"Listening {level}"
    want = bp.LISTENING[level]
    if not isinstance(spec, dict):
        return [f"{where}: reply with one JSON object."]
    problems: list[str] = []
    if not _text(spec.get("topic")):
        problems.append(f"{where}: give the topic.")

    speakers = spec.get("speakers")
    names: list[str] = []
    if not isinstance(speakers, list) or not all(isinstance(s, dict) for s in speakers):
        problems.append(f"{where}: give speakers as a list of objects with name, accent and gender.")
        speakers = []
    low, high = want.speakers
    if not low <= len(speakers) <= high:
        problems.append(f"{where}: give {low if low == high else f'{low} to {high}'} speaker(s) for {level}.")
    for s in speakers:
        name = _text(s.get("name"))
        names.append(name)
        if not name or re.search(r"[:*]", name):
            problems.append(f"{where}: a speaker needs a plain name (no colon or asterisk).")
        if s.get("accent") not in want.accents or s.get("gender") not in bp.GENDERS:
            problems.append(
                f"{where}: speaker {name!r} needs accent in {want.accents} and gender in {bp.GENDERS}."
            )
    if len({n.lower() for n in names}) != len(names):
        problems.append(f"{where}: speaker names must be different.")

    transcript = spec.get("transcript")
    spoken = ""
    if not isinstance(transcript, list) or not transcript or not all(isinstance(t, dict) for t in transcript):
        problems.append(f"{where}: give transcript as a list of {{speaker, text}} lines.")
    else:
        lines = [(t.get("speaker"), _text(t.get("text"))) for t in transcript]
        if any(not text for _, text in lines):
            problems.append(f"{where}: a transcript line has no text.")
        stray = next((s for s, _ in lines if s not in names), None)
        if stray is not None:
            problems.append(f"{where}: transcript line by {stray!r}, who is not in speakers.")
        elif names and {s for s, _ in lines} != set(names):
            problems.append(f"{where}: every speaker must say something.")
        if any(NOT_SPEECH.search(text) for _, text in lines):
            problems.append(
                f"{where}: the transcript is read out loud as written; remove stage directions, brackets and markdown."
            )
        if any(words(text) > bp.MAX_LINE_WORDS for _, text in lines):
            problems.append(
                f"{where}: a transcript line is longer than {bp.MAX_LINE_WORDS} words; split a long turn into "
                "several lines by the same speaker."
            )
        spoken = "\n".join(text for _, text in lines)
        count = words(spoken)
        if not want.words[0] <= count <= want.words[1]:
            problems.append(
                f"{where}: the recording is {count} words; it must be {want.words[0]}-{want.words[1]} for {level}.")
        mean = mean_sentence_words(spoken)
        if mean > want.sentence_words[1]:
            problems.append(
                f"{where}: the sentences average {mean:.1f} words; for {level} keep them under "
                f"{want.sentence_words[1]} (short, simple sentences)."
            )

    questions = spec.get("questions")
    if not isinstance(questions, list) or not all(isinstance(q, dict) for q in questions):
        return problems + [f"{where}: give questions as a list of objects."]
    if len(questions) != bp.LISTENING_PER_LEVEL:
        problems.append(f"{where}: give exactly {bp.LISTENING_PER_LEVEL} questions; found {len(questions)}.")
    source = Source(spoken)
    reached = 0
    for i, q in enumerate(questions, 1):
        here = f"{where}, question {i}"
        problems += check_question(q, here, "listening", level, source if spoken else None)
        quote = _text(q.get("evidence"))
        if spoken and quote and source.find(quote) >= 0:
            at = source.find(quote, reached)
            if at < 0:
                problems.append(
                    f"{here}: it is answered earlier in the recording than the question before it; "
                    "questions follow the order of the recording."
                )
            else:
                reached = at
    problems += check_longest(questions, where)
    problems += check_stems([_text(q.get("stem")) for q in questions if _text(q.get("stem"))], seen, where)
    return problems


def check_speaking(spec: dict, seen: Iterable[str] = ()) -> list[str]:
    where = "Speaking"
    if not isinstance(spec, dict):
        return [f"{where}: reply with one JSON object."]
    problems: list[str] = []
    part1, card, part3 = spec.get("part1"), spec.get("part2"), spec.get("part3")

    def strings(value, count: int, what: str) -> list[str]:
        if not isinstance(value, list) or len(value) != count or not all(_text(v) for v in value):
            problems.append(f"{where}: give exactly {count} {what}, each a non-empty string.")
            return []
        return [v.strip() for v in value]

    questions1 = strings(part1, bp.PART1_QUESTIONS, "Part 1 questions")
    if any(words(q) > bp.PART1_MAX_WORDS for q in questions1):
        problems.append(
            f"{where}: a Part 1 question is short and about the candidate: at most {bp.PART1_MAX_WORDS} words.")
    cue, explain = "", ""
    if not isinstance(card, dict):
        problems.append(f'{where}: give "part2" as {{"cue": ..., "points": [...], "explain": ...}}.')
    else:
        cue, explain = _text(card.get("cue")), _text(card.get("explain"))
        strings(card.get("points"), bp.PART2_POINTS, "Part 2 points")  # only to report a wrong count
        if not cue.lower().startswith("describe"):
            problems.append(f"{where}: the Part 2 cue starts with 'Describe ...'.")
        if not explain.lower().startswith("and explain"):
            problems.append(f"{where}: the Part 2 'explain' line starts with 'and explain ...'.")
    questions3 = strings(part3, bp.PART3_QUESTIONS, "Part 3 questions")
    if any(words(q) < bp.PART3_MIN_WORDS for q in questions3):
        problems.append(
            f"{where}: a Part 3 question is abstract and takes a full sentence to ask: at least "
            f"{bp.PART3_MIN_WORDS} words, about society rather than the candidate."
        )
    earlier = list(seen)
    for what, stem in [*[(f"Part 1 question {i}", q) for i, q in enumerate(questions1, 1)], ("Part 2 cue", cue),
                       *[(f"Part 3 question {i}", q) for i, q in enumerate(questions3, 1)]]:
        hit = history.repeated(stem, earlier) if stem else None
        if hit:
            problems.append(f"{where}, {what}: it repeats an earlier prompt ({hit!r}); write a different one.")
        earlier.append(stem)
    return problems


# --- The built paper -----------------------------------------------------------------------------------


def _questions(section: dict) -> list[dict]:
    return [q for part in section["parts"] for qs in part["questionSets"] for q in qs["questions"]]


def check_paper(paper: dict, seen: Iterable[str] = ()) -> list[str]:
    """The built authoring JSON against the blueprint: counts per section and per level, one correct option
    of four distinct ones, Vietnamese explanations, the speaking tasks, points, clocks and numbering."""
    problems: list[str] = []
    meta = paper.get("metadata") or {}
    sections = (paper.get("content") or {}).get("sections") or []
    if meta.get("examType") != "LEVEL_CHECK":
        problems.append(f"examType must be LEVEL_CHECK, not {meta.get('examType')!r}.")
    if meta.get("certificateType") is not None or meta.get("certificateVariant") is not None:
        problems.append("a level check carries no certificate type or variant.")
    types = [s.get("sectionType") for s in sections]
    if types != ["READING", "LISTENING", "SPEAKING"]:
        return problems + [f"the sections must be READING, LISTENING, SPEAKING in that order; found {types}."]
    reading, listening, speaking = sections

    objective: list[dict] = []
    for section, per_level, total, clock, skill in (
        (reading, bp.READING_PER_LEVEL, bp.READING_TOTAL, bp.READING_SECONDS, "READING"),
        (listening, bp.LISTENING_PER_LEVEL, bp.LISTENING_TOTAL, bp.LISTENING_SECONDS, "LISTENING"),
    ):
        questions = _questions(section)
        objective += questions
        if len(questions) != total:
            problems.append(f"{skill} has {len(questions)} questions; it must have {total}.")
        levels = [bp.level_of(q.get("questionCategory")) for q in questions]
        for level in bp.LEVELS:
            if levels.count(level) != per_level:
                problems.append(f"{skill} has {levels.count(level)} {level} questions; it must have {per_level}.")
        known = [bp.LEVELS.index(lv) for lv in levels if lv]
        if known != sorted(known):
            problems.append(f"{skill} questions must run from the easiest level to the hardest.")
        if len(section["parts"]) != len(bp.LEVELS):
            problems.append(f"{skill} must have {len(bp.LEVELS)} parts, one per level; it has {len(section['parts'])}.")
        if section.get("timeLimitSeconds") != clock:
            problems.append(f"{skill} clock is {section.get('timeLimitSeconds')} seconds; it must be {clock}.")
        if section.get("maxRawScore") != total * bp.POINT:
            problems.append(
                f"{skill} declares {section.get('maxRawScore')} points; its questions carry {total * bp.POINT}.")
        for q in questions:
            n = q.get("orderNo")
            options = q.get("options") or []
            contents = [o.get("content") for o in options]
            if q.get("questionType") != "SINGLE_CHOICE" or q.get("skillType") != skill:
                problems.append(f"question {n}: must be SINGLE_CHOICE with skillType {skill}.")
            if q.get("maxRawScore") != bp.POINT:
                problems.append(f"question {n}: must be worth {bp.POINT} point.")
            if len(options) != bp.OPTIONS or sum(1 for o in options if o.get("correct")) != 1:
                problems.append(f"question {n}: needs {bp.OPTIONS} options with exactly one correct.")
            if any(not _text(c) for c in contents) or len({history.normalise(c) for c in contents}) != len(contents):
                problems.append(f"question {n}: the options must be non-empty and different.")
            if not VIETNAMESE.search(_text(q.get("explanation"))):
                problems.append(f"question {n}: needs an explanation in Vietnamese.")
            if q.get("difficultyLevel") != bp.DIFFICULTY.get(bp.level_of(q.get("questionCategory")) or ""):
                problems.append(f"question {n}: difficultyLevel does not match its level.")

    tasks = [q.get("taskType") for q in _questions(speaking)]
    if tasks != list(bp.SPEAKING_TASKS) or any(
            q.get("questionType") != "SPOKEN_RESPONSE" for q in _questions(speaking)):
        problems.append(
            f"SPEAKING must be one SPOKEN_RESPONSE question each for {', '.join(bp.SPEAKING_TASKS)}; found {tasks}.")
    if any(q.get("maxRawScore") != bp.SPEAKING_POINTS for q in _questions(speaking)):
        problems.append(
            f"each SPEAKING question must be worth {bp.SPEAKING_POINTS} points (the band the grader gives).")
    if speaking.get("timeLimitSeconds") != bp.SPEAKING_SECONDS or speaking.get("maxRawScore") != bp.SPEAKING_MAX:
        problems.append(f"SPEAKING must run {bp.SPEAKING_SECONDS} seconds and carry {bp.SPEAKING_MAX} points.")

    clocks = sum(s.get("timeLimitSeconds") or 0 for s in sections)
    if meta.get("durationSeconds") != clocks or clocks != bp.DURATION_SECONDS:
        problems.append(f"durationSeconds must be the sum of the section clocks, {bp.DURATION_SECONDS}.")
    if (meta.get("maxRawScore") != sum(s.get("maxRawScore") or 0 for s in sections)
            or meta.get("maxRawScore") != bp.PAPER_MAX):
        problems.append(f"maxRawScore must be the sum of the sections, {bp.PAPER_MAX}.")
    if meta.get("submissionWindowSeconds") != bp.SUBMISSION_WINDOW_SECONDS:
        problems.append(
            f"submissionWindowSeconds must be {bp.SUBMISSION_WINDOW_SECONDS}: a Speaking section needs a window.")
    numbers = [q.get("orderNo") for s in sections for q in _questions(s)]
    if numbers != list(range(1, len(numbers) + 1)):
        problems.append("question orderNo must run 1, 2, 3 ... through the whole paper.")

    earlier = list(seen)
    for stem in (q["content"] for q in objective):
        hit = history.repeated(stem, earlier)
        if hit:
            problems.append(f"the stem {stem[:60]!r} repeats an earlier question ({hit[:60]!r}).")
        earlier.append(stem)

    if objective:
        positions = Counter(
            next((i for i, o in enumerate(q["options"]) if o.get("correct")), -1) for q in objective if q.get("options")
        )
        for position in range(bp.OPTIONS):
            share = positions[position] / len(objective)
            if not POSITION_SHARE[0] <= share <= POSITION_SHARE[1]:
                problems.append(
                    f"the correct answer is option {'ABCD'[position]} in {share:.0%} of the questions; "
                    f"it must be {POSITION_SHARE[0]:.0%}-{POSITION_SHARE[1]:.0%}."
                )
        longest = sum(
            1 for q in objective
            if q.get("options") and sum(1 for o in q["options"] if o.get("correct")) == 1
            and len(next(o["content"] for o in q["options"] if o.get("correct")))
            > max((len(o["content"]) for o in q["options"] if not o.get("correct")), default=0)
        )
        if longest > LONGEST_SHARE * len(objective):
            problems.append(f"the correct option is the longest in {longest} of {len(objective)} questions.")
    return problems
