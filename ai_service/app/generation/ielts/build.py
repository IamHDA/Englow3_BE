"""Accepted components -> the JSON the admin editor saves, plus the transcript and voices to record.

The one place an IELTS paper is built, for the offline pipeline and the server's "generate with AI":
a four-section mock test (Listening, Reading, Writing, Speaking) in the shape of
src/test/resources/ielts/academic-trial-mock-test-1.json, which the Java publish-rule tests take
through review. The Writing Task 1 chart is drawn separately and uploaded after the paper exists, so
its question set (the one holding the TASK_1 question) carries `imageObjectKey: null` for the caller
to fill in.
"""

from __future__ import annotations

from app.generation.ielts.rules import TFNG, YNNG, set_marks

LISTENING_SECONDS = 1920  # 30 minutes plus 2 to check answers (D-IELTS-7)
READING_SECONDS = 3600
WRITING_SECONDS = 3600  # one clock for both tasks (IELTS blueprint)
SPEAKING_SECONDS = 840
# Writing and Speaking are marked after hand-in, so the paper is handed in within a week.
SUBMISSION_WINDOW_SECONDS = 7 * 24 * 3600
TASK_MARKS = {"TASK_1": 10, "TASK_2": 20, "PART_1": 10, "PART_2": 10, "PART_3": 10}
WORD_LIMITS = {1: "ONE WORD", 2: "NO MORE THAN TWO WORDS", 3: "NO MORE THAN THREE WORDS"}
# What each part is written to be (prompts.LISTENING_BRIEF, READING_BRIEF). A prior, not a
# measurement: only candidates' answers can say how hard a question really is.
DIFFICULTY = {
    "LISTENING": {1: "EASY", 2: "MEDIUM", 3: "HARD", 4: "HARD"},
    "READING": {1: "EASY", 2: "MEDIUM", 3: "HARD"},
}

VOICE_POOL = {
    ("UK", "female"): ["en-GB-SoniaNeural", "en-GB-LibbyNeural", "en-GB-MaisieNeural"],
    ("UK", "male"): ["en-GB-RyanNeural", "en-GB-ThomasNeural"],
    ("US", "female"): ["en-US-JennyNeural", "en-US-AriaNeural"],
    ("US", "male"): ["en-US-GuyNeural", "en-US-DavisNeural"],
    ("AU", "female"): ["en-AU-NatashaNeural"],
    ("AU", "male"): ["en-AU-WilliamNeural"],
    ("CA", "female"): ["en-CA-ClaraNeural"],
    ("CA", "male"): ["en-CA-LiamNeural"],
}


def _question(
    qtype: str,
    content: str,
    skill: str,
    marks: int,
    difficulty: str = "MEDIUM",
    options=None,
    accepted=None,
    labels=None,
    explanation: str | None = None,
) -> dict:
    return {
        "questionType": qtype,
        "content": content,
        "difficultyLevel": difficulty,
        "skillType": skill,
        "maxRawScore": marks,
        "explanation": explanation,
        "options": options or [],
        "acceptedAnswers": [
            {"text": a.strip(), "caseSensitive": False, "orderNo": i + 1}
            for i, a in enumerate(dict.fromkeys(a.strip() for a in (accepted or []) if a.strip()))
        ],
        "matchingLabels": labels or [],
    }


def _options(texts: list[str], correct: set[int]) -> list[dict]:
    return [
        {"content": t, "orderNo": i + 1, "correct": i in correct, "explanation": None}
        for i, t in enumerate(texts)
    ]


def explanation(q: dict, skill: str) -> str | None:
    """Where the answer is, for the reviewer and for the candidate once the paper is marked."""
    evidence = q.get("evidence")
    quotes = [
        v.strip()
        for v in (evidence if isinstance(evidence, list) else [evidence])
        if isinstance(v, str) and v.strip()
    ]
    if not quotes:
        return None
    heard = skill == "LISTENING"
    lead = "You hear" if heard else "The passage says"
    if q.get("answer") == "NOT GIVEN":
        lead = "The passage comes closest with"
    text = f"{lead}: " + " / ".join(f"\u201c{quote}\u201d" for quote in quotes)
    if q.get("answer") == "NOT GIVEN":
        text += " - it does not say this either way."
    trap = str(q.get("trap") or "").strip()
    if heard and trap:
        text += f" The trap: \u201c{trap}\u201d."
    return text


def build_set(qset: dict, skill: str, title: str, difficulty: str = "MEDIUM") -> dict:
    kind = qset["kind"]
    questions: list[dict] = []
    content = None
    set_options: list[dict] = []
    instruction = qset["instruction"].strip()
    if kind == "gap":
        content = qset["content"]
        limit = WORD_LIMITS[qset["word_limit"]]
        if limit not in instruction.upper():
            instruction = f"{instruction} Write {limit} for each answer."
        questions = [
            _question(
                "TEXT_ENTRY",
                q["prompt"],
                skill,
                1,
                difficulty,
                accepted=q["answers"],
                explanation=explanation(q, skill),
            )
            for q in qset["questions"]
        ]
    elif kind == "single":
        questions = [
            _question(
                "SINGLE_CHOICE",
                q["prompt"],
                skill,
                1,
                difficulty,
                options=_options(q["options"], {q["answer"]}),
                explanation=explanation(q, skill),
            )
            for q in qset["questions"]
        ]
    elif kind == "multi":
        questions = [
            _question(
                "MULTIPLE_CHOICE",
                q["prompt"],
                skill,
                len(q["answers"]),
                difficulty,
                options=_options(q["options"], set(q["answers"])),
                explanation=explanation(q, skill),
            )
            for q in qset["questions"]
        ]
    elif kind == "matching":
        set_options = [
            {"label": e["label"].strip(), "content": e["text"], "orderNo": i + 1}
            for i, e in enumerate(qset["list"])
        ]
        questions = [
            _question(
                "MATCHING",
                q["prompt"],
                skill,
                1,
                difficulty,
                labels=[q["answer"]],
                explanation=explanation(q, skill),
            )
            for q in qset["questions"]
        ]
    elif kind in ("tfng", "ynng"):
        labels = list(TFNG if kind == "tfng" else YNNG)
        questions = [
            _question(
                "SINGLE_CHOICE",
                q["statement"],
                skill,
                1,
                difficulty,
                options=_options(labels, {labels.index(q["answer"])}),
                explanation=explanation(q, skill),
            )
            for q in qset["questions"]
        ]
    return {
        "title": title,
        "instruction": instruction,
        "content": content,
        "questions": questions,
        "setOptions": set_options,
    }


def _sets(sets: list[dict], skill: str, first_number: int, difficulty: str) -> list[dict]:
    built, number = [], first_number
    for qset in sets:
        marks = set_marks(qset)
        last = number + marks - 1
        built.append(
            build_set(
                qset,
                skill,
                f"Questions {number}-{last}" if last > number else f"Question {number}",
                difficulty,
            )
        )
        number = last + 1
    return built


def passage_text(spec: dict) -> str:
    paragraphs = [p.strip() for p in spec["paragraphs"] if p.strip()]
    if spec.get("label_paragraphs"):
        paragraphs = [f"{chr(65 + i)}. {p}" for i, p in enumerate(paragraphs)]
    return spec["title"].strip().upper() + "\n\n" + "\n\n".join(paragraphs)


def _response_part(
    order: int,
    title: str,
    task_type: str,
    question_type: str,
    skill: str,
    content: str,
    rubric_notes: str | None,
    minimum_words: int | None = None,
) -> dict:
    """One Writing task or Speaking part: a part with one question set holding one question."""
    question = {
        "questionType": question_type,
        "content": content,
        "difficultyLevel": "MEDIUM",
        "skillType": skill,
        "maxRawScore": TASK_MARKS[task_type],
        "explanation": None,
        "options": [],
        "acceptedAnswers": [],
        "matchingLabels": [],
        "rubricNotes": rubric_notes,
        "sampleAnswer": None,
        "taskType": task_type,
    }
    if minimum_words:
        question["minimumWords"] = minimum_words
    return {
        "orderNo": order,
        "title": title[:200],
        "instruction": None,
        "content": None,
        "questionSets": [
            {
                "title": None,
                "instruction": None,
                "content": None,
                "questions": [question],
                "setOptions": [],
            }
        ],
    }


def _writing_parts(task1: dict, task2: dict) -> list[dict]:
    chart = task1["chart"]
    table = "\n".join(
        f"{category} | " + " | ".join(f"{s['values'][i]}" for s in chart["series"])
        for i, category in enumerate(chart["categories"])
    )
    header = "Category | " + " | ".join(s["name"] for s in chart["series"])
    part1 = _response_part(
        1,
        f"Task 1 - {task1['title']}",
        "TASK_1",
        "WRITTEN_RESPONSE",
        "WRITING",
        "You should spend about 20 minutes on this task.\n\n"
        f"{task1['description'].strip()}\n\n"
        "Summarise the information by selecting and reporting the main features, and make "
        "comparisons where relevant.\n\nWrite at least 150 words.",
        f"Chart data ({chart['type']} chart, {chart['unit']}):\n{header}\n{table}\n\n"
        "Key features: " + "; ".join(task1["key_features"]),
        150,
    )
    part1["questionSets"][0]["imageObjectKey"] = None  # the chart, once uploaded
    part2 = _response_part(
        2,
        f"Task 2 - {task2['title']}",
        "TASK_2",
        "WRITTEN_RESPONSE",
        "WRITING",
        "You should spend about 40 minutes on this task.\n\n"
        f"{task2['prompt'].strip()}\n\n"
        "Give reasons for your answer and include any relevant examples from your own knowledge "
        "or experience.\n\nWrite at least 250 words.",
        task2.get("notes") or None,
        250,
    )
    return [part1, part2]


def _speaking_parts(speaking: dict) -> list[dict]:
    card = speaking["part2"]
    contents = {
        "PART_1": "The examiner asks you about yourself.\n\n"
        + "\n".join(f"- {q}" for q in speaking["part1"]),
        "PART_2": (
            f"{card['cue'].strip()}\n\nYou should say:\n"
            + "\n".join(f"- {p}" for p in card["points"])
            + f"\n{card['explain'].strip()}\n\nYou have one minute to prepare. "
            "Then speak for one to two minutes."
        ),
        "PART_3": "Discussion questions:\n\n" + "\n".join(f"- {q}" for q in speaking["part3"]),
    }
    return [
        _response_part(
            n, f"Speaking Part {n}", task_type, "SPOKEN_RESPONSE", "SPEAKING", content, None
        )
        for n, (task_type, content) in enumerate(contents.items(), 1)
    ]


def build_paper(
    title: str,
    listening: dict[int, dict],
    reading: dict[int, dict],
    task1: dict,
    task2: dict,
    speaking: dict,
) -> dict:
    """Listening, Reading, Writing (Task 1, 2) and Speaking (Part 1-3) as one authoring payload."""
    sections = []
    for section_type, skill, seconds, specs in (
        ("LISTENING", "LISTENING", LISTENING_SECONDS, listening),
        ("READING", "READING", READING_SECONDS, reading),
    ):
        parts, number = [], 1
        for n in sorted(specs):
            spec = specs[n]
            marks = sum(set_marks(s) for s in spec["sets"])
            label = f"Part {n}" if section_type == "LISTENING" else f"Reading Passage {n}"
            parts.append(
                {
                    "orderNo": n,
                    "title": label,
                    "instruction": f"Questions {number}-{number + marks - 1}",
                    "content": None if section_type == "LISTENING" else passage_text(spec),
                    "questionSets": _sets(spec["sets"], skill, number, DIFFICULTY[skill][n]),
                }
            )
            number += marks
        sections.append(
            {
                "sectionType": section_type,
                "scoredByCriteria": False,
                "timeLimitSeconds": seconds,
                "parts": parts,
            }
        )
    for section_type, seconds, parts in (
        ("WRITING", WRITING_SECONDS, _writing_parts(task1, task2)),
        ("SPEAKING", SPEAKING_SECONDS, _speaking_parts(speaking)),
    ):
        sections.append(
            {
                "sectionType": section_type,
                "scoredByCriteria": True,
                "timeLimitSeconds": seconds,
                "parts": parts,
            }
        )
    order = 1
    for si, section in enumerate(sections, 1):
        section["orderNo"] = si
        section["maxRawScore"] = sum(
            q["maxRawScore"]
            for p in section["parts"]
            for qs in p["questionSets"]
            for q in qs["questions"]
        )
        for part in section["parts"]:
            for qi, qs in enumerate(part["questionSets"], 1):
                qs["orderNo"] = qi
                for q in qs["questions"]:
                    q["orderNo"] = order  # numbered across the paper, the way the editor saves it
                    order += 1
    return {
        "version": None,
        "metadata": {
            "title": title[:100],
            "examType": "MOCK",
            "certificateType": "IELTS",
            "certificateVariant": "ACADEMIC",
            "targetLevel": "B2",
            "description": (
                "AI-written IELTS Academic four-skill mock test. "
                "Review every answer and task before approving."
            ),
            "durationSeconds": sum(s["timeLimitSeconds"] for s in sections),
            "maxRawScore": sum(s["maxRawScore"] for s in sections),
            "passScore": None,
            "submissionWindowSeconds": SUBMISSION_WINDOW_SECONDS,
        },
        "content": {"sections": sections},
    }


def transcript_markdown(title: str, listening: dict[int, dict]) -> str:
    lines = [
        f"# {title} — Listening transcript",
        "",
        "AI-written; check every answer against it before approving.",
        "",
    ]
    for n in sorted(listening):
        spec = listening[n]
        lines += [f"## Part {n} — {spec.get('topic', '').strip()}", ""]
        lines += [f"**{line['speaker']}:** {line['text'].strip()}" for line in spec["transcript"]]
        lines.append("")
    return "\n".join(lines)


def voices(listening: dict[int, dict]) -> dict[str, dict[str, str]]:
    """A neural voice per speaker, never the same voice twice within a part."""
    chosen: dict[str, dict[str, str]] = {}
    for n, spec in listening.items():
        used: set[str] = set()
        part: dict[str, str] = {}
        for speaker in spec["speakers"]:
            pool = VOICE_POOL[(speaker["accent"], speaker["gender"])]
            fallback = [
                v for (_, g), vs in VOICE_POOL.items() if g == speaker["gender"] for v in vs
            ]
            voice = next((v for v in pool + fallback if v not in used), pool[0])
            used.add(voice)
            part[speaker["name"]] = voice
        chosen[str(n)] = part
    return chosen
