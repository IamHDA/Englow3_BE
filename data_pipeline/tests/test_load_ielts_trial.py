"""scripts/load_ielts_trial.py: the merge of tasks.json into the paper, offline.

The loader makes one four-section IELTS paper (Listening, Reading, Writing, Speaking) out of a paper file and a
tasks file. The merge is a pure function, so everything the backend's publish rules look at is checked here
without a network: the section clocks, the task types, the maxima and the metadata sums.
"""

from __future__ import annotations

import copy
import importlib.util
import json
from pathlib import Path

import pytest

REPO = Path(__file__).resolve().parents[2]
RESOURCES = REPO / "src" / "test" / "resources" / "ielts"

_spec = importlib.util.spec_from_file_location("load_ielts_trial", REPO / "scripts" / "load_ielts_trial.py")
loader = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(loader)


def read(path: Path):
    return json.loads(path.read_text(encoding="utf-8"))


@pytest.fixture
def paper():
    return read(RESOURCES / "academic-trial-paper-1.json")


@pytest.fixture
def tasks():
    return read(RESOURCES / "academic-trial-tasks.json")


def questions(section):
    return [q for part in section["parts"] for qs in part["questionSets"] for q in qs["questions"]]


def test_the_paper_has_four_sections_in_order(paper, tasks):
    sections = loader.merge_tasks(paper, tasks)["content"]["sections"]

    assert [s["sectionType"] for s in sections] == ["LISTENING", "READING", "WRITING", "SPEAKING"]
    assert [s["orderNo"] for s in sections] == [1, 2, 3, 4]


def test_writing_is_sixty_minutes_of_two_tasks_scored_by_criteria(paper, tasks):
    writing = loader.merge_tasks(paper, tasks)["content"]["sections"][2]

    assert writing["scoredByCriteria"] is True
    assert writing["timeLimitSeconds"] == 3600
    assert writing["maxRawScore"] == 30
    assert [p["title"] for p in writing["parts"]] == [t["title"] for t in tasks if t["skill"] == "WRITING"]
    assert [p["orderNo"] for p in writing["parts"]] == [1, 2]
    assert [[q["taskType"] for q in questions({"parts": [p]})] for p in writing["parts"]] == [["TASK_1"], ["TASK_2"]]
    task1, task2 = questions(writing)
    assert (task1["maxRawScore"], task2["maxRawScore"]) == (10, 20)
    assert all(q["questionType"] == "WRITTEN_RESPONSE" and q["skillType"] == "WRITING" for q in (task1, task2))
    for question, task in zip((task1, task2), (t for t in tasks if t["skill"] == "WRITING")):
        assert question["content"] == task["instructions"]
        assert question["rubricNotes"] == task["rubricNotes"]
        assert question["sampleAnswer"] == task["sampleAnswer"]
        assert question["options"] == [] and question["acceptedAnswers"] == []


def test_speaking_is_fourteen_minutes_of_three_parts_scored_by_criteria(paper, tasks):
    speaking = loader.merge_tasks(paper, tasks)["content"]["sections"][3]

    assert speaking["scoredByCriteria"] is True
    assert speaking["timeLimitSeconds"] == 840
    assert speaking["maxRawScore"] == 30
    assert [p["orderNo"] for p in speaking["parts"]] == [1, 2, 3]
    assert [q["taskType"] for q in questions(speaking)] == ["PART_1", "PART_2", "PART_3"]
    assert all(q["questionType"] == "SPOKEN_RESPONSE" and q["skillType"] == "SPEAKING" for q in questions(speaking))
    assert [q["maxRawScore"] for q in questions(speaking)] == [10, 10, 10]


def test_minimum_words_only_on_the_written_questions(paper, tasks):
    sections = loader.merge_tasks(paper, tasks)["content"]["sections"]

    assert [q["minimumWords"] for q in questions(sections[2])] == [150, 250]
    assert all("minimumWords" not in q for q in questions(sections[3]))
    assert all("minimumWords" not in q for s in sections[:2] for q in questions(s))


def test_duration_and_maximum_are_the_sums_of_the_four_sections(paper, tasks):
    payload = loader.merge_tasks(paper, tasks)
    sections = payload["content"]["sections"]
    metadata = payload["metadata"]

    assert metadata["durationSeconds"] == sum(s["timeLimitSeconds"] for s in sections) == 1920 + 3600 + 3600 + 840
    assert metadata["maxRawScore"] == sum(s["maxRawScore"] for s in sections) == 40 + 40 + 30 + 30
    assert metadata["submissionWindowSeconds"] == 7 * 24 * 3600
    for section in sections:
        assert section["maxRawScore"] == sum(q["maxRawScore"] for q in questions(section))


def test_questions_are_numbered_on_from_the_last_reading_question(paper, tasks):
    sections = loader.merge_tasks(paper, tasks)["content"]["sections"]
    numbers = [q["orderNo"] for s in sections for q in questions(s)]

    assert len(numbers) == len(set(numbers))
    last_reading = max(q["orderNo"] for q in questions(sections[1]))
    assert [q["orderNo"] for s in sections[2:] for q in questions(s)] == list(range(last_reading + 1, last_reading + 6))


def test_title_and_description_no_longer_say_listening_and_reading(paper, tasks):
    paper["metadata"]["title"] = "IELTS Academic AI Set: Cities - Listening and Reading"
    paper["metadata"]["description"] = "AI-written IELTS Academic Listening and Reading paper. Review every answer."

    metadata = loader.merge_tasks(paper, tasks)["metadata"]

    assert metadata["title"] == "IELTS Academic AI Set: Cities"
    assert "Listening and Reading" not in metadata["description"]
    assert metadata["description"].startswith("AI-written IELTS Academic four-skill mock test.")


def test_the_task_one_chart_is_attached_to_its_question_set_only(paper, tasks):
    assert loader.chart_file(tasks) == "academic-trial-writing-task-1-chart.png"

    payload = loader.merge_tasks(paper, tasks, {"academic-trial-writing-task-1-chart.png": "exam/images/chart.png"})
    writing = payload["content"]["sections"][2]
    task1_set, task2_set = (p["questionSets"][0] for p in writing["parts"])

    assert task1_set["imageObjectKey"] == "exam/images/chart.png"
    assert "imageObjectKey" not in task2_set
    assert all("imageObjectKey" not in p for s in payload["content"]["sections"] for p in s["parts"])
    assert sum("imageObjectKey" in qs for s in payload["content"]["sections"] for p in s["parts"]
               for qs in p["questionSets"]) == 1


def test_without_an_upload_there_is_no_image_key(paper, tasks):
    payload = loader.merge_tasks(paper, tasks)

    assert "imageObjectKey" not in json.dumps(payload["content"]["sections"][2:])


def test_an_ai_set_merges_the_same_way():
    folder = RESOURCES / "ai-sample-set"
    tasks = read(folder / "tasks.json")

    payload = loader.merge_tasks(read(folder / "paper.json"), tasks,
                                 {loader.chart_file(tasks): "exam/images/chart.png"})

    assert loader.chart_file(tasks) == "task1-chart.png"
    assert [s["sectionType"] for s in payload["content"]["sections"]] == ["LISTENING", "READING", "WRITING", "SPEAKING"]
    assert payload["content"]["sections"][2]["parts"][0]["questionSets"][0]["imageObjectKey"] == "exam/images/chart.png"
    assert "Listening and Reading" not in payload["metadata"]["title"] + payload["metadata"]["description"]


def test_the_fields_of_the_old_task_shape_are_dropped(paper, tasks):
    text = json.dumps(loader.merge_tasks(paper, tasks)["content"]["sections"][2:])

    for dropped in ("targetLevel", "purpose", "certificateType", '"skill"', '"chart"'):
        assert dropped not in text
    # the per-task time limits give way to the section clock
    assert "1200" not in text and "2400" not in text


def test_the_merge_changes_neither_argument(paper, tasks):
    before = copy.deepcopy((paper, tasks))

    loader.merge_tasks(paper, tasks, {"academic-trial-writing-task-1-chart.png": "k"})

    assert (paper, tasks) == before


def test_a_missing_or_doubled_task_is_refused(paper, tasks):
    without_part3 = [t for t in tasks if t["taskType"] != "PART_3"]
    with pytest.raises(ValueError, match="exactly one PART_3"):
        loader.merge_tasks(paper, without_part3)
    with pytest.raises(ValueError, match="exactly one TASK_1"):
        loader.merge_tasks(paper, tasks + [tasks[0]])


def test_a_paper_that_already_has_writing_is_refused(paper, tasks):
    merged = loader.merge_tasks(paper, tasks)

    with pytest.raises(ValueError, match="Listening and Reading"):
        loader.merge_tasks(merged, tasks)


def test_the_committed_mock_test_is_what_the_merge_makes_of_the_trial_files(paper, tasks):
    """The Java test (IeltsMockTestPublishRulesTest) runs the publish rules on this file; it must not go stale."""
    committed = read(RESOURCES / "academic-trial-mock-test-1.json")

    assert committed == loader.merge_tasks(paper, tasks)
