"""Accepted components -> the JSON the admin editor saves, plus the transcript and voices to record.

One level-check paper is READING, LISTENING and SPEAKING sections of an exam with `examType = LEVEL_CHECK` and
no certificate, in the shape of the IELTS builder's paper (ai_service/app/generation/ielts/build.py) that
`POST /api/admin/exams/authoring` takes. The Listening audio is recorded afterwards and attached to the parts by
the loader (scripts/load_level_check.py), so a Listening part carries no `audioObjectKey` yet.

Where the schema keeps what:

* a question's exact CEFR level: `questionCategory` ("B1_GRAMMAR", "C1_LISTENING"); `difficultyLevel` holds
  only EASY / MEDIUM / HARD, folded as the placement test folds it, and the paper's `targetLevel` is one
  value, so it stays null (a level check spans A1-C1);
* Reading: one part per level; each part has a set of grammar items, a set of vocabulary items and a set
  that holds the passage as its `content` with its questions;
* Listening: one part per recording, a single set of four questions; the transcript is never in the paper;
* Speaking: one SPOKEN_RESPONSE question per part, worth the band the grader gives (see `blueprint`).
"""

from __future__ import annotations

import random
from collections import Counter

from ielts import build as ielts_build  # VOICE_POOL and the voice picker are the IELTS builder's

from level_check import blueprint as bp
from level_check import rules

SET_INSTRUCTIONS = {
    "grammar": "Choose the word or phrase that correctly completes each sentence.",
    "vocabulary": "Choose the word or phrase that best fits each sentence.",
    "comprehension": "Read the text and answer the questions.",
}
CATEGORY_KIND = {"grammar": "grammar", "vocabulary": "vocabulary", "comprehension": "reading"}
SPEAKING_DIFFICULTY = {"PART_1": "EASY", "PART_2": "MEDIUM", "PART_3": "HARD"}
DESCRIPTION = (
    "Bài kiểm tra trình độ gồm 30 câu từ vựng và ngữ pháp (30 phút), 20 câu nghe (25 phút) và phần nói "
    "(10 phút, có thể bỏ qua). Kết quả cho biết trình độ của bạn từ A1 đến C2."
)


def balanced_positions(count: int, rng: random.Random, options: int = bp.OPTIONS) -> list[int]:
    """Where the correct option goes in each of `count` questions: every position about equally often (the
    first `count % options` positions once more), shuffled so that none runs more than twice in a row.

    The model is not asked to balance them: a model puts the answer in B or C too often (exam-quality-bar
    B-1), and the options of a four-option item can be reordered without changing it.
    """
    positions = [i % options for i in range(count)]
    for _ in range(1000):
        rng.shuffle(positions)
        if all(len({*positions[i : i + 3]}) > 1 for i in range(count - 2)):
            break
    return positions


def explanation(q: dict, skill: str) -> str:
    """The Vietnamese explanation, then (for a question about a text) the words that settle it."""
    text = q["explanation_vi"].strip()
    quote = str(q.get("evidence") or "").strip()
    if quote:
        text += f"\n\n{'Bạn nghe' if skill == 'LISTENING' else 'Bài đọc viết'}: “{quote}”"
    return text


def _choice(q: dict, level: str, kind: str, skill: str, position: int) -> dict:
    """A SINGLE_CHOICE question whose correct option (the model's `answer`) is moved to `position`."""
    options = [o.strip() for o in q["options"]]
    correct = options.pop(q["answer"])
    options.insert(position, correct)
    return {
        "questionType": "SINGLE_CHOICE",
        "content": q["stem"].strip(),
        "difficultyLevel": bp.DIFFICULTY[level],
        "skillType": skill,
        "questionCategory": bp.category(level, kind),
        "maxRawScore": bp.POINT,
        "explanation": explanation(q, skill),
        "options": [
            {"content": text, "orderNo": i + 1, "correct": i == position, "explanation": None}
            for i, text in enumerate(options)
        ],
        "acceptedAnswers": [],
        "matchingLabels": [],
    }


def _set(order: int, instruction: str | None, content: str | None, questions: list[dict]) -> dict:
    return {
        "orderNo": order,
        "title": None,
        "instruction": instruction,
        "content": content,
        "questions": questions,
        "setOptions": [],
    }


def passage_text(passage: dict) -> str:
    return passage["title"].strip() + "\n\n" + passage["text"].strip()


def _reading_parts(reading: dict[str, dict], positions: list[int]) -> list[dict]:
    parts, taken = [], iter(positions)
    for n, level in enumerate(bp.LEVELS, 1):
        spec = reading[level]
        sets = []
        for kind in bp.READING_KINDS:
            questions = [q for q in spec["questions"] if q["kind"] == kind]
            built = [_choice(q, level, CATEGORY_KIND[kind], "READING", next(taken)) for q in questions]
            content = passage_text(spec["passage"]) if kind == "comprehension" else None
            sets.append(_set(len(sets) + 1, SET_INSTRUCTIONS[kind], content, built))
        parts.append({"orderNo": n, "title": f"Part {n}", "instruction": None, "content": None, "questionSets": sets})
    return parts


def _listening_parts(listening: dict[str, dict], positions: list[int]) -> list[dict]:
    taken = iter(positions)
    return [
        {
            "orderNo": n,
            "title": f"Recording {n}",
            "instruction": "Listen to the recording, then answer the questions.",
            "content": None,
            "questionSets": [
                _set(1, None, None, [_choice(q, level, "listening", "LISTENING", next(taken))
                                     for q in listening[level]["questions"]])
            ],
        }
        for n, level in enumerate(bp.LEVELS, 1)
    ]


def _speaking_parts(speaking: dict) -> list[dict]:
    card = speaking["part2"]
    contents = {
        "PART_1": "Answer these questions about yourself.\n\n" + "\n".join(f"- {q.strip()}" for q in speaking["part1"]),
        "PART_2": (
            f"{card['cue'].strip()}\n\nYou should say:\n"
            + "\n".join(f"- {p.strip()}" for p in card["points"])
            + f"\n{card['explain'].strip()}\n\nYou have one minute to prepare. Then speak for one to two minutes."
        ),
        "PART_3": "Answer these questions.\n\n" + "\n".join(f"- {q.strip()}" for q in speaking["part3"]),
    }
    return [
        {
            "orderNo": n,
            "title": f"Speaking Part {n}",
            "instruction": None,
            "content": None,
            "questionSets": [
                _set(1, None, None, [{
                    "questionType": "SPOKEN_RESPONSE",
                    "content": content,
                    "difficultyLevel": SPEAKING_DIFFICULTY[task],
                    "skillType": "SPEAKING",
                    "questionCategory": f"SPEAKING_{task}",
                    "maxRawScore": bp.SPEAKING_POINTS,
                    "explanation": None,
                    "options": [],
                    "acceptedAnswers": [],
                    "matchingLabels": [],
                    "rubricNotes": bp.SPEAKING_NOTES[task],
                    "sampleAnswer": None,
                    "taskType": task,
                }])
            ],
        }
        for n, (task, content) in enumerate(contents.items(), 1)
    ]


def build_paper(title: str, reading: dict[str, dict], listening: dict[str, dict], speaking: dict, seed: str) -> dict:
    """Reading and Listening by level, and the Speaking tasks, as one authoring payload.

    `seed` (the set id) fixes where the correct options go, so building the same components twice gives the
    same paper.
    """
    rng = random.Random(seed)
    sections = []
    for section_type, seconds, parts in (
        ("READING", bp.READING_SECONDS,
         _reading_parts(reading, balanced_positions(bp.READING_TOTAL, rng))),
        ("LISTENING", bp.LISTENING_SECONDS,
         _listening_parts(listening, balanced_positions(bp.LISTENING_TOTAL, rng))),
        ("SPEAKING", bp.SPEAKING_SECONDS, _speaking_parts(speaking)),
    ):
        sections.append({
            "sectionType": section_type,
            "scoredByCriteria": section_type == "SPEAKING",  # marked after hand-in, by criteria
            "timeLimitSeconds": seconds,
            "parts": parts,
        })
    order = 1
    for si, section in enumerate(sections, 1):
        section["orderNo"] = si
        section["maxRawScore"] = sum(
            q["maxRawScore"] for p in section["parts"] for qs in p["questionSets"] for q in qs["questions"]
        )
        for part in section["parts"]:
            for qs in part["questionSets"]:
                for q in qs["questions"]:
                    q["orderNo"] = order  # numbered across the paper, the way the editor saves it
                    order += 1
    return {
        "version": None,
        "metadata": {
            "title": f"Bài kiểm tra trình độ - {title}"[:100],
            "examType": "LEVEL_CHECK",
            "certificateType": None,
            "certificateVariant": None,
            "targetLevel": None,
            "description": DESCRIPTION,
            "durationSeconds": sum(s["timeLimitSeconds"] for s in sections),
            "maxRawScore": sum(s["maxRawScore"] for s in sections),
            "passScore": None,
            "submissionWindowSeconds": bp.SUBMISSION_WINDOW_SECONDS,
        },
        "content": {"sections": sections},
    }


# --- What is recorded ----------------------------------------------------------------------------------


def listening_by_part(listening: dict[str, dict]) -> dict[int, dict]:
    """The recordings by part number (1 = A1 ... 5 = C1), which is how the transcript and voices are keyed."""
    return {n: listening[level] for n, level in enumerate(bp.LEVELS, 1)}


def rates() -> dict[int, str]:
    """The edge-tts speech rate of each part: slower for the lower levels."""
    return {n: bp.LISTENING[level].rate for n, level in enumerate(bp.LEVELS, 1)}


def transcript_markdown(title: str, listening: dict[str, dict]) -> str:
    """In the format generators/synthesize_ielts_trial_audio.parse_transcript reads: `## Part N`, `**Name:** text`."""
    lines = [f"# {title} — Listening transcript", "", "AI-written; check every answer against it before approving.", ""]
    for n, spec in listening_by_part(listening).items():
        lines += [f"## Part {n} — {spec.get('topic', '').strip()} ({bp.LEVELS[n - 1]})", ""]
        lines += [f"**{line['speaker']}:** {line['text'].strip()}" for line in spec["transcript"]]
        lines.append("")
    return "\n".join(lines)


def voices(listening: dict[str, dict]) -> dict[str, dict[str, str]]:
    """A neural voice per speaker, never the same voice twice within a part: {"1": {"Name": "en-GB-SoniaNeural"}}."""
    return ielts_build.voices(listening_by_part(listening))


def report_markdown(title: str, set_id: str, written: str, plan: dict, reading: dict[str, dict],
                    listening: dict[str, dict], paper: dict, log: list[str]) -> str:
    """What a reviewer wants beside the paper: topics, how each level measured up, answer spread, the checks."""
    rows = ["| level | passage words | words/sentence | recording words | words/sentence | speakers |",
            "|---|---:|---:|---:|---:|---:|"]
    for level in bp.LEVELS:
        passage = reading[level]["passage"]["text"]
        spoken = "\n".join(line["text"] for line in listening[level]["transcript"])
        rows.append(
            f"| {level} | {rules.words(passage)} | {rules.mean_sentence_words(passage):.1f} | "
            f"{rules.words(spoken)} | {rules.mean_sentence_words(spoken):.1f} | {len(listening[level]['speakers'])} |"
        )
    objective = [q for s in paper["content"]["sections"][:2] for p in s["parts"]
                 for qs in p["questionSets"] for q in qs["questions"]]
    spread = Counter("ABCD"[next(i for i, o in enumerate(q["options"]) if o["correct"])] for q in objective)
    topics = rules.topics_of(plan)
    return (
        f"# {title}\n\nSet `{set_id}`, written {written} UTC.\n\n"
        "## Blueprint\n\n```\n" + bp.describe() + "\n```\n\n"
        "## Topics\n\n" + "\n".join(f"- {slot}: {topic}" for slot, topic in topics.items()) + "\n\n"
        "## How each level measured up\n\n" + "\n".join(rows) + "\n\n"
        "## Correct option by position\n\n"
        + ", ".join(f"{letter}: {spread[letter]}" for letter in "ABCD")
        + f" (of {len(objective)}; placed by the builder, not by the model)\n\n"
        "## Checks\n\n" + "\n".join(f"- {line}" for line in log) + "\n\n"
        "## Before approving\n\n"
        "The rules check counts, lengths, grounding and wording; they cannot tell whether an item really sits at its "
        "CEFR level, whether a wrong option is defensible, or whether a recording sounds natural. In the admin, "
        "read every question (each carries its level in its category), listen to every recording, and read the "
        "three speaking prompts, before approving.\n"
    )
