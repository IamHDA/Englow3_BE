"""scripts/load_ielts_trial.py: what the loader does to a four-section paper, offline.

The paper is loaded as it is; the loader only attaches media. These tests cover the rules it keeps: it refuses a
paper that is not the four-section mock test, puts the chart on Writing Task 1's question set and the audio on the
Listening parts, and changes nothing else. No network is used.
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
    return read(RESOURCES / "academic-trial-mock-test-1.json")


def question_sets(paper):
    return [qs for s in paper["content"]["sections"] for p in s["parts"] for qs in p["questionSets"]]


def test_the_default_paper_and_chart_are_the_committed_trial_files():
    assert loader.PAPER == RESOURCES / "academic-trial-mock-test-1.json" and loader.PAPER.is_file()
    assert loader.CHART == RESOURCES / "academic-trial-writing-task-1-chart.png" and loader.CHART.is_file()


def test_the_trial_mock_test_is_accepted_as_it_is(paper):
    loader.require_four_sections(paper)

    task1 = loader.task1_question_set(paper)
    assert [q["taskType"] for q in task1["questions"]] == ["TASK_1"]


def test_a_pipeline_built_set_is_accepted_as_it_is():
    paper = read(RESOURCES / "ai-sample-mock-test" / "paper.json")

    loader.require_four_sections(paper)

    assert loader.task1_question_set(paper)["imageObjectKey"] is None
    assert (RESOURCES / "ai-sample-mock-test" / "task1-chart.png").is_file()


def test_the_chart_goes_on_the_task_one_question_set_only(paper):
    loader.attach_chart(paper, "exam/images/chart.png")

    assert loader.task1_question_set(paper)["imageObjectKey"] == "exam/images/chart.png"
    assert [qs["imageObjectKey"] for qs in question_sets(paper) if "imageObjectKey" in qs] == ["exam/images/chart.png"]
    writing = next(s for s in paper["content"]["sections"] if s["sectionType"] == "WRITING")
    assert "imageObjectKey" not in writing["parts"][1]["questionSets"][0]
    assert all("imageObjectKey" not in p for s in paper["content"]["sections"] for p in s["parts"])


def test_the_audio_goes_on_the_listening_parts_in_order(paper):
    loader.attach_audio(paper, ["a1", "a2", "a3", "a4"])

    sections = paper["content"]["sections"]
    assert [p["audioObjectKey"] for p in sections[0]["parts"]] == ["a1", "a2", "a3", "a4"]
    assert all("audioObjectKey" not in p for s in sections[1:] for p in s["parts"])


def test_audio_for_the_wrong_number_of_parts_is_refused(paper):
    with pytest.raises(ValueError, match="3 audio keys for 4 Listening parts"):
        loader.attach_audio(paper, ["a1", "a2", "a3"])


def test_attaching_media_changes_nothing_else(paper):
    before = copy.deepcopy(paper)

    loader.attach_audio(paper, ["a1", "a2", "a3", "a4"])
    loader.attach_chart(paper, "k")
    for p in paper["content"]["sections"][0]["parts"]:
        del p["audioObjectKey"]
    del loader.task1_question_set(paper)["imageObjectKey"]

    assert paper == before


def test_a_listening_and_reading_paper_is_refused():
    old = read(RESOURCES / "academic-trial-paper-1.json")

    with pytest.raises(ValueError, match="LISTENING.*READING.*WRITING.*SPEAKING.*it holds"):
        loader.require_four_sections(old)


def test_sections_out_of_order_or_missing_are_refused(paper):
    sections = paper["content"]["sections"]
    swapped = copy.deepcopy(paper)
    swapped["content"]["sections"] = [sections[1], sections[0], *sections[2:]]
    without_speaking = copy.deepcopy(paper)
    without_speaking["content"]["sections"] = sections[:3]

    for refused in (swapped, without_speaking):
        with pytest.raises(ValueError, match="it holds"):
            loader.require_four_sections(refused)


def test_a_paper_without_exactly_one_task_one_is_refused(paper):
    none = copy.deepcopy(paper)
    for qs in question_sets(none):
        for q in qs["questions"]:
            if q.get("taskType") == "TASK_1":
                q["taskType"] = "TASK_2"
    two = copy.deepcopy(paper)
    writing = next(s for s in two["content"]["sections"] if s["sectionType"] == "WRITING")
    writing["parts"][1]["questionSets"][0]["questions"][0]["taskType"] = "TASK_1"

    for refused in (none, two):
        with pytest.raises(ValueError, match="exactly one Task 1 question set"):
            loader.task1_question_set(refused)
