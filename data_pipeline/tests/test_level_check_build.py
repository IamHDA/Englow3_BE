"""A level-check paper as the admin editor saves it, built from checked components, plus what is recorded from it."""

from __future__ import annotations

import copy
import random
from collections import Counter

import level_check_samples as sample
import pytest
from generators.synthesize_ielts_trial_audio import parse_transcript
from level_check import blueprint as bp
from level_check import build

LEVELS = bp.LEVELS


@pytest.fixture(scope="module")
def paper():
    return sample.valid_paper()


def questions(paper, section):
    return [q for part in paper["content"]["sections"][section]["parts"] for qs in part["questionSets"]
            for q in qs["questions"]]


def correct_letter(question):
    return "ABCD"[next(i for i, o in enumerate(question["options"]) if o["correct"])]


# --- Shape ---------------------------------------------------------------------------------------------


def test_the_paper_is_a_certificate_less_level_check_with_a_window_for_the_speaking_section(paper):
    meta = paper["metadata"]

    assert meta["examType"] == "LEVEL_CHECK"
    assert meta["certificateType"] is None and meta["certificateVariant"] is None and meta["targetLevel"] is None
    assert meta["title"].startswith("Bài kiểm tra trình độ - ") and len(meta["title"]) <= 100
    assert meta["description"]
    assert meta["durationSeconds"] == 3900 and meta["maxRawScore"] == 77 and meta["passScore"] is None
    assert meta["submissionWindowSeconds"] == 24 * 3600
    assert paper["version"] is None


def test_the_sections_run_reading_listening_speaking_with_their_clocks_and_points(paper):
    sections = paper["content"]["sections"]

    assert [s["sectionType"] for s in sections] == ["READING", "LISTENING", "SPEAKING"]
    assert [s["orderNo"] for s in sections] == [1, 2, 3]
    assert [s["timeLimitSeconds"] for s in sections] == [1800, 1500, 600]
    assert [s["maxRawScore"] for s in sections] == [30, 20, 27]
    assert [s["scoredByCriteria"] for s in sections] == [False, False, True]
    assert [len(s["parts"]) for s in sections] == [5, 5, 3]


def test_each_section_max_is_the_sum_of_its_questions(paper):
    for section in paper["content"]["sections"]:
        total = sum(q["maxRawScore"] for p in section["parts"] for qs in p["questionSets"] for q in qs["questions"])
        assert section["maxRawScore"] == total


def test_questions_are_numbered_across_the_whole_paper(paper):
    numbers = [q["orderNo"] for section in range(3) for q in questions(paper, section)]

    assert numbers == list(range(1, 54))


def test_reading_has_six_questions_a_level_in_the_order_of_the_levels(paper):
    parts = paper["content"]["sections"][0]["parts"]

    for part, level in zip(parts, LEVELS, strict=True):
        qs = [q for s in part["questionSets"] for q in s["questions"]]
        assert len(qs) == 6
        assert {q["questionCategory"].split("_")[0] for q in qs} == {level}
        assert {q["difficultyLevel"] for q in qs} == {bp.DIFFICULTY[level]}
        assert Counter(q["questionCategory"] for q in qs) == {
            f"{level}_GRAMMAR": 2, f"{level}_VOCABULARY": 2, f"{level}_READING": 2}
        assert all(q["questionType"] == "SINGLE_CHOICE" and q["skillType"] == "READING" and q["maxRawScore"] == 1
                   for q in qs)


def test_only_the_comprehension_set_carries_the_passage(paper):
    for part in paper["content"]["sections"][0]["parts"]:
        by_kind = {s["questions"][0]["questionCategory"].split("_")[1]: s for s in part["questionSets"]}
        assert by_kind["GRAMMAR"]["content"] is None and by_kind["VOCABULARY"]["content"] is None
        assert by_kind["READING"]["content"].count("\n\n") == 1  # the title, then the text
        assert [len(s["questions"]) for s in part["questionSets"]] == [2, 2, 2]
        assert [s["orderNo"] for s in part["questionSets"]] == [1, 2, 3]


def test_listening_has_one_recording_a_level_with_four_questions_each(paper):
    parts = paper["content"]["sections"][1]["parts"]

    for part, level in zip(parts, LEVELS, strict=True):
        assert [len(s["questions"]) for s in part["questionSets"]] == [4]
        qs = part["questionSets"][0]["questions"]
        assert {q["questionCategory"] for q in qs} == {f"{level}_LISTENING"}
        assert {q["skillType"] for q in qs} == {"LISTENING"}


def test_the_paper_has_no_audio_yet_the_loader_attaches_it(paper):
    parts = paper["content"]["sections"][1]["parts"]

    assert all(part.get("audioObjectKey") is None for part in parts)


def test_speaking_is_three_spoken_response_questions_of_nine_points(paper):
    qs = questions(paper, 2)

    assert [q["taskType"] for q in qs] == ["PART_1", "PART_2", "PART_3"]
    assert {q["questionType"] for q in qs} == {"SPOKEN_RESPONSE"}
    assert {q["maxRawScore"] for q in qs} == {9}
    assert [q["questionCategory"] for q in qs] == ["SPEAKING_PART_1", "SPEAKING_PART_2", "SPEAKING_PART_3"]
    assert all(q["options"] == [] and q["rubricNotes"] for q in qs)


def test_the_cue_card_lists_the_points_and_the_preparation_time(paper):
    card = questions(paper, 2)[1]["content"]

    assert card.startswith("Describe ") and "You should say:" in card
    assert card.count("\n- ") == 3 and "one minute to prepare" in card


def test_a_question_has_four_options_with_the_one_correct_and_a_vietnamese_explanation(paper):
    for q in questions(paper, 0) + questions(paper, 1):
        assert [o["orderNo"] for o in q["options"]] == [1, 2, 3, 4]
        assert sum(o["correct"] for o in q["options"]) == 1
        assert len({o["content"] for o in q["options"]}) == 4
        assert "Đáp án đúng" in q["explanation"]


# --- Where the correct option goes ---------------------------------------------------------------------


@pytest.mark.parametrize("count", [20, 30, 7, 4])
def test_correct_positions_are_spread_evenly_and_never_run_three_in_a_row(count):
    positions = build.balanced_positions(count, random.Random(1))

    counts = Counter(positions)
    assert len(positions) == count and set(positions) == {0, 1, 2, 3}
    assert max(counts.values()) - min(counts.values()) <= 1
    if count >= 8:
        assert all(len({*positions[i:i + 3]}) > 1 for i in range(count - 2))


def test_each_letter_is_the_answer_in_a_fifth_to_a_third_of_the_objective_questions(paper):
    spread = Counter(correct_letter(q) for q in questions(paper, 0) + questions(paper, 1))

    assert sum(spread.values()) == 50
    assert all(0.2 <= n / 50 <= 0.3 for n in spread.values()), spread
    reading = Counter(correct_letter(q) for q in questions(paper, 0))
    assert max(reading.values()) - min(reading.values()) <= 1  # six per level need not be even; the whole is


def test_moving_the_answer_leaves_the_distractors_as_they_were(paper):
    sample_parts = sample.valid_components()
    made = questions(paper, 0)[0]
    original = sample_parts["reading-A1"]["questions"][0]
    kept = [o for i, o in enumerate(original["options"]) if i != original["answer"]]
    options = [o["content"] for o in made["options"]]

    assert [o["content"] for o in made["options"] if o["correct"]] == [original["options"][original["answer"]]]
    assert [o for o in options if o != original["options"][original["answer"]]] == kept


def test_the_same_seed_builds_the_same_paper_and_another_seed_places_the_answers_differently():
    again = sample.valid_paper()
    other = sample.valid_paper(seed="another-seed")

    assert again == sample.valid_paper()
    letters = lambda p: [correct_letter(q) for q in questions(p, 0)]  # noqa: E731
    assert letters(again) != letters(other)
    assert [q["content"] for q in questions(again, 0)] == [q["content"] for q in questions(other, 0)]


def test_the_builder_does_not_change_the_components_it_is_given():
    parts = sample.valid_components()
    before = copy.deepcopy(parts)

    build.build_paper(parts["plan"]["title"], {lv: parts[f"reading-{lv}"] for lv in LEVELS},
                      {lv: parts[f"listening-{lv}"] for lv in LEVELS}, parts["speaking"], "seed")

    assert parts == before


# --- Explanations --------------------------------------------------------------------------------------


def test_a_reading_explanation_ends_with_the_words_of_the_passage_that_settle_it():
    q = {"explanation_vi": "Vì câu này nói rõ.", "evidence": "the sun is up"}

    assert build.explanation(q, "READING") == "Vì câu này nói rõ.\n\nBài đọc viết: “the sun is up”"
    assert build.explanation(q, "LISTENING") == "Vì câu này nói rõ.\n\nBạn nghe: “the sun is up”"


def test_a_grammar_explanation_has_no_quote():
    assert build.explanation({"explanation_vi": " Vì thì hiện tại. "}, "READING") == "Vì thì hiện tại."
    assert build.explanation({"explanation_vi": "Vì.", "evidence": None}, "READING") == "Vì."


# --- What is recorded ----------------------------------------------------------------------------------


def test_each_recording_goes_at_its_levels_speech_rate_slowest_first():
    rates = build.rates()

    assert list(rates) == [1, 2, 3, 4, 5]
    assert [rates[n] for n in range(1, 6)] == [bp.LISTENING[lv].rate for lv in LEVELS]
    values = [int(r.rstrip("%")) for r in rates.values()]
    assert values == sorted(values) and all(r.endswith("%") and r[0] in "+-" for r in rates.values())


def test_the_transcript_is_read_back_part_by_part_by_the_audio_recorder():
    listening = {lv: sample.valid_listening(lv) for lv in LEVELS}

    parts = parse_transcript(build.transcript_markdown("A paper", listening))

    assert sorted(parts) == [1, 2, 3, 4, 5]
    for n, level in enumerate(LEVELS, 1):
        said = [(s.speaker, s.text) for s in parts[n]]
        assert said == [(line["speaker"], line["text"]) for line in listening[level]["transcript"]]


def test_every_speaker_has_a_voice_and_no_voice_is_used_twice_in_one_recording():
    listening = {lv: sample.valid_listening(lv) for lv in LEVELS}

    voices = build.voices(listening)

    assert sorted(voices) == ["1", "2", "3", "4", "5"]
    for n, level in enumerate(LEVELS, 1):
        names = [s["name"] for s in listening[level]["speakers"]]
        assert sorted(voices[str(n)]) == sorted(names)
        assert len(set(voices[str(n)].values())) == len(names)
        assert all(v.endswith("Neural") for v in voices[str(n)].values())


def test_the_report_gives_the_reviewer_the_blueprint_topics_spread_and_checks():
    plan = sample.valid_plan()
    reading = {lv: sample.valid_reading(lv) for lv in LEVELS}
    listening = {lv: sample.valid_listening(lv) for lv in LEVELS}

    report = build.report_markdown("A paper", "lc-1", "2026-12-03 10:00", plan, reading, listening,
                                   sample.valid_paper(), ["reading-A1: passed on attempt 1"])

    assert report.startswith("# A paper\n\nSet `lc-1`, written 2026-12-03 10:00 UTC.")
    assert "reading-A1:" in report and f"speaking: {plan['speaking']}" in report
    assert all(f"| {lv} |" in report for lv in LEVELS)
    assert "A: " in report and "(of 50;" in report
    assert "- reading-A1: passed on attempt 1" in report
    assert "listen to every recording" in report
