"""build.build_paper: one four-section IELTS paper, the shape the Java publish rules accept."""

import copy
import json
from pathlib import Path

import pytest

from app.generation.ielts import build
from tests.generation_fixtures import SPEAKING, TASK1, TASK2, listening, reading


@pytest.fixture
def paper():
    return build.build_paper(
        "IELTS Academic AI Set: Cities",
        {n: listening(n) for n in range(1, 5)},
        {n: reading(n) for n in range(1, 4)},
        TASK1,
        TASK2,
        SPEAKING,
    )


def sections(paper):
    return paper["content"]["sections"]


def questions(section):
    return [q for p in section["parts"] for qs in p["questionSets"] for q in qs["questions"]]


def test_the_paper_has_four_sections_in_order(paper):
    assert [s["sectionType"] for s in sections(paper)] == [
        "LISTENING",
        "READING",
        "WRITING",
        "SPEAKING",
    ]
    assert [s["orderNo"] for s in sections(paper)] == [1, 2, 3, 4]
    assert [s["scoredByCriteria"] for s in sections(paper)] == [False, False, True, True]


def test_writing_is_sixty_minutes_of_two_written_responses(paper):
    writing = sections(paper)[2]

    assert (writing["timeLimitSeconds"], writing["maxRawScore"]) == (3600, 30)
    assert [p["orderNo"] for p in writing["parts"]] == [1, 2]
    assert [len(p["questionSets"]) for p in writing["parts"]] == [1, 1]
    task1, task2 = questions(writing)
    assert (task1["taskType"], task1["maxRawScore"], task1["minimumWords"]) == ("TASK_1", 10, 150)
    assert (task2["taskType"], task2["maxRawScore"], task2["minimumWords"]) == ("TASK_2", 20, 250)
    for q in (task1, task2):
        assert q["questionType"] == "WRITTEN_RESPONSE" and q["skillType"] == "WRITING"
        assert q["sampleAnswer"] is None
        assert q["options"] == [] and q["acceptedAnswers"] == []
    assert "Write at least 150 words." in task1["content"]
    assert "2005 | 2025" in task1["rubricNotes"] and "Key features: " in task1["rubricNotes"]
    assert task2["rubricNotes"] == TASK2["notes"]
    assert TASK2["prompt"] in task2["content"]


def test_speaking_is_fourteen_minutes_of_three_spoken_responses(paper):
    speaking = sections(paper)[3]

    assert (speaking["timeLimitSeconds"], speaking["maxRawScore"]) == (840, 30)
    assert [p["orderNo"] for p in speaking["parts"]] == [1, 2, 3]
    qs = questions(speaking)
    assert [q["taskType"] for q in qs] == ["PART_1", "PART_2", "PART_3"]
    assert [q["maxRawScore"] for q in qs] == [10, 10, 10]
    assert all(q["questionType"] == "SPOKEN_RESPONSE" and q["skillType"] == "SPEAKING" for q in qs)
    assert all("minimumWords" not in q for q in qs)
    assert "- q1" in qs[0]["content"] and "Describe a journey." in qs[1]["content"]
    assert "- where" in qs[1]["content"] and "- d1" in qs[2]["content"]


def test_only_task_one_has_a_chart_slot_left_empty_for_the_caller(paper):
    carrying = [
        qs
        for s in sections(paper)
        for p in s["parts"]
        for qs in p["questionSets"]
        if "imageObjectKey" in qs
    ]

    assert len(carrying) == 1
    assert carrying[0]["imageObjectKey"] is None
    assert [q["taskType"] for q in carrying[0]["questions"]] == ["TASK_1"]


def test_questions_are_numbered_across_the_whole_paper(paper):
    numbers = [q["orderNo"] for s in sections(paper) for q in questions(s)]

    assert numbers == list(range(1, len(numbers) + 1))
    assert [q["orderNo"] for q in questions(sections(paper)[2])] == [
        numbers[-5],
        numbers[-4],
    ]


def test_metadata_sums_the_four_sections_and_opens_a_week_long_window(paper):
    metadata = paper["metadata"]

    assert metadata["durationSeconds"] == 1920 + 3600 + 3600 + 840
    assert metadata["maxRawScore"] == 40 + 40 + 30 + 30
    assert metadata["submissionWindowSeconds"] == 7 * 24 * 3600
    for section in sections(paper):
        assert section["maxRawScore"] == sum(q["maxRawScore"] for q in questions(section))


def test_title_and_description_describe_a_four_skill_mock_test(paper):
    metadata = paper["metadata"]

    assert metadata["title"] == "IELTS Academic AI Set: Cities"
    assert "Listening and Reading" not in metadata["title"] + metadata["description"]
    assert "four-skill mock test" in metadata["description"]
    assert metadata["examType"] == "MOCK" and metadata["certificateType"] == "IELTS"


def test_the_old_task_shape_is_gone(paper):
    text = json.dumps(sections(paper)[2:])

    for dropped in ("purpose", "certificateType", '"skill"', '"chart"', "1200", "2400"):
        assert dropped not in text
    assert not hasattr(build, "build_tasks")


def test_building_does_not_change_the_components():
    task1, task2, speaking = (copy.deepcopy(x) for x in (TASK1, TASK2, SPEAKING))

    build.build_paper("t", {n: listening(n) for n in range(1, 5)}, {}, task1, task2, speaking)

    assert (task1, task2, speaking) == (TASK1, TASK2, SPEAKING)


TRIAL = Path(__file__).resolve().parents[2] / "src/test/resources/ielts"
MEDIA_KEYS = ("audioObjectKey", "imageObjectKey")  # added by the loader after upload
CLOCK = ("sectionType", "scoredByCriteria", "timeLimitSeconds", "maxRawScore")


def shape(node):
    """The keys at every level of the first element, ignoring the media keys."""
    if isinstance(node, dict):
        return {k: shape(v) for k, v in node.items() if k not in MEDIA_KEYS}
    if isinstance(node, list):
        return [shape(node[0])] if node else []
    return None


def test_the_committed_trial_has_the_shape_the_builder_makes(paper):
    """The Java publish-rule tests run on the trial file; it must not drift from the builder."""
    text = (TRIAL / "academic-trial-mock-test-1.json").read_text(encoding="utf-8")
    trial = json.loads(text)

    assert shape(trial["metadata"]) == shape(paper["metadata"])
    for key in ("durationSeconds", "maxRawScore", "submissionWindowSeconds"):
        assert paper["metadata"][key] == trial["metadata"][key]
    for built, committed in zip(sections(paper)[2:], sections(trial)[2:], strict=True):
        assert shape(built) == shape(committed)
        assert [built[k] for k in CLOCK] == [committed[k] for k in CLOCK]
        pairs = zip(questions(built), questions(committed), strict=True)
        assert all(
            b["taskType"] == c["taskType"] and b["maxRawScore"] == c["maxRawScore"]
            for b, c in pairs
        )
