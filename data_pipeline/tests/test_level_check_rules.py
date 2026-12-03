"""The level-check blueprint, and the rules a component and a built paper must satisfy: a valid one passes, and
each violation is reported in words the model can act on."""

from __future__ import annotations

import copy

import level_check_samples as sample
import pytest
from level_check import blueprint as bp
from level_check import history, rules

LEVELS = bp.LEVELS


# --- The blueprint -------------------------------------------------------------------------------------


def test_the_blueprint_is_the_one_that_was_asked_for():
    assert LEVELS == ("A1", "A2", "B1", "B2", "C1")
    assert bp.READING_TOTAL == 30 and bp.READING_PER_LEVEL == 6 and sum(bp.READING_KINDS.values()) == 6
    assert bp.LISTENING_TOTAL == 20 and bp.LISTENING_PER_LEVEL == 4
    assert bp.SPEAKING_TASKS == ("PART_1", "PART_2", "PART_3")
    assert bp.OPTIONS == 4 and bp.POINT == 1
    assert set(bp.READING) == set(bp.LISTENING) == set(bp.DIFFICULTY) == set(LEVELS)


def test_the_paper_clock_is_the_sum_of_the_section_clocks_and_the_points_add_up():
    assert bp.DURATION_SECONDS == bp.READING_SECONDS + bp.LISTENING_SECONDS + bp.SPEAKING_SECONDS == 65 * 60
    assert bp.PAPER_MAX == bp.READING_MAX + bp.LISTENING_MAX + bp.SPEAKING_MAX == 30 + 20 + 27
    # a spoken answer is awarded band * max / 9, so at 9 points the points are the band itself
    assert bp.SPEAKING_POINTS == 9


def test_the_levels_climb_in_length_and_speed():
    reading = [bp.READING[lv].passage_words for lv in LEVELS]
    listening = [bp.LISTENING[lv].words for lv in LEVELS]
    rates = [int(bp.LISTENING[lv].rate.rstrip("%")) for lv in LEVELS]
    assert reading == sorted(reading) and listening == sorted(listening) and rates == sorted(rates)
    assert rates[0] < 0 < rates[-1]
    assert all(lo < hi for lo, hi in reading + listening)


def test_a_question_keeps_its_exact_level_in_its_category():
    assert bp.category("B1", "grammar") == "B1_GRAMMAR"
    assert [bp.level_of(bp.category(lv, "listening")) for lv in LEVELS] == list(LEVELS)
    assert bp.level_of("SPEAKING_PART_1") is None and bp.level_of(None) is None
    assert all(len(bp.category(lv, "vocabulary")) <= 40 for lv in LEVELS)


# --- Valid components pass -----------------------------------------------------------------------------


@pytest.mark.parametrize("level", LEVELS)
def test_a_valid_reading_block_and_listening_recording_pass(level):
    assert rules.check_reading(level, sample.valid_reading(level)) == []
    assert rules.check_listening(level, sample.valid_listening(level)) == []


def test_a_valid_plan_and_speaking_pass():
    assert rules.check_plan(sample.valid_plan(), []) == []
    assert rules.check_speaking(sample.valid_speaking()) == []


# --- Reading -------------------------------------------------------------------------------------------


def with_question(index, **changes):
    def change(spec):
        spec["questions"][index].update(changes)

    return change


def short_passage(spec):
    spec["passage"]["text"] = "Far too short."


def long_passage(spec):
    spec["passage"]["text"] = " ".join(["word."] * 400)


def one_long_sentence(spec):
    spec["passage"]["text"] = " ".join(["word"] * 45) + "."


def drop_a_question(spec):
    spec["questions"].pop()


def comprehension_for_grammar(spec):
    spec["questions"][0]["kind"] = "comprehension"
    spec["questions"][0]["evidence"] = spec["passage"]["text"].split(".")[0]


READING_PROBLEMS = [
    ("A1", short_passage, "the passage is 3 words; it must be 30-60 for A1"),
    ("A1", long_passage, "the passage is 400 words; it must be 30-60 for A1"),
    ("A1", one_long_sentence, "sentences average 45.0 words; for A1 keep them under 9"),
    ("A1", drop_a_question, "give exactly 2 grammar, 2 vocabulary, 2 comprehension questions (6 in all)"),
    ("A1", comprehension_for_grammar, "found 3 comprehension, 1 grammar, 2 vocabulary"),
    ("A1", lambda s: s.pop("passage"), 'give "passage" as'),
    ("A1", lambda s: s.update(topic=""), "give the topic"),
    ("A1", lambda s: s.update(questions="none"), "give questions as a list of objects"),
    ("A1", with_question(0, options=["a", "b", "c"]), "give exactly 4 options"),
    ("A1", with_question(0, options=["a", "b", "c", 4]), "give exactly 4 options"),
    ("A1", with_question(0, options=["yes", "no", "Yes.", "maybe"]), "two options say the same thing"),
    ("A1", with_question(0, options=["yes", "", "no", "maybe"]), "an option is empty"),
    ("A1", with_question(0, options=["yes", "no", "all of the above", "maybe"]), "may refer to the other options"),
    ("A1", with_question(0, answer=4), "answer must be the index, 0 to 3"),
    ("A1", with_question(0, answer=True), "answer must be the index, 0 to 3"),
    ("A1", with_question(0, answer="B"), "answer must be the index, 0 to 3"),
    ("A1", with_question(0, stem="No gap in this sentence."), "exactly one gap written ___"),
    ("A1", with_question(0, stem="Two ___ gaps ___ here."), "exactly one gap written ___"),
    ("A1", with_question(0, stem=""), "give the stem"),
    ("A1", with_question(0, explanation_vi="This is English, not Vietnamese at all."),
     "explanation_vi must explain in Vietnamese"),
    ("A1", with_question(0, explanation_vi="Vì"), "explanation_vi must explain in Vietnamese"),
    ("A1", with_question(0, explanation_vi="Đáp án B đúng vì cấu trúc của câu cần dạng này."), "not name a letter"),
    ("A1", with_question(4, evidence=""), 'give "evidence"'),
    ("A1", with_question(4, evidence="words that are nowhere in the passage"), "is not in the passage word for word"),
]


def reading_cases():
    return [pytest.param(level, change, problem, id=problem[:60]) for level, change, problem in READING_PROBLEMS]


@pytest.mark.parametrize("level, change, problem", reading_cases())
def test_reading_rules_say_what_to_change(level, change, problem):
    spec = sample.valid_reading(level)
    change(spec)
    assert any(problem in p for p in rules.check_reading(level, spec)), rules.check_reading(level, spec)


def test_a_higher_level_passage_that_is_too_simple_is_sent_back():
    spec = sample.valid_reading("C1")
    spec["passage"]["text"] = " ".join(sample.sentences(40, 5, "simple"))  # 200 words, 5 per sentence
    assert any("at least 15" in p for p in rules.check_reading("C1", spec))


def test_the_correct_option_may_not_be_the_longest_more_than_chance_allows():
    spec = sample.valid_reading("A1")
    for q in spec["questions"]:
        q["options"][q["answer"]] = "a much much longer correct option than any wrong one could ever be"
    assert any("is the longest in 6 of 6 questions (at most 2)" in p for p in rules.check_reading("A1", spec))


def test_from_b1_the_correct_option_must_reword_the_passage():
    spec = sample.valid_reading("B1")
    quote = spec["passage"]["text"].split(".")[0].split()[:6]
    q = spec["questions"][4]
    q["options"][q["answer"]] = " ".join(quote)  # lifted from the passage word for word

    problems = rules.check_reading("B1", spec)

    assert any("repeats the passage word for word" in p for p in problems)
    # an A1 reader is meant to be able to match words, so the same lift is allowed there
    spec = sample.valid_reading("A1")
    q = spec["questions"][4]
    q["options"][q["answer"]] = " ".join(spec["passage"]["text"].split(".")[0].split()[:6])
    assert rules.check_reading("A1", spec) == []


def test_a_stem_repeated_inside_a_component_or_from_the_record_is_sent_back():
    spec = sample.valid_reading("A2")
    spec["questions"][1]["stem"] = spec["questions"][0]["stem"]
    assert any("question 2: the stem repeats an earlier question" in p for p in rules.check_reading("A2", spec))

    spec = sample.valid_reading("A2")
    earlier = [spec["questions"][3]["stem"].replace("___", "   ").upper()]  # case and the gap do not hide it
    assert any("question 4: the stem repeats" in p for p in rules.check_reading("A2", spec, earlier))


def test_a_reply_that_is_not_an_object_is_told_so_not_crashed_on():
    assert rules.check_reading("A1", ["not", "an", "object"]) == ["Reading A1: reply with one JSON object."]
    assert rules.check_listening("A1", "text") == ["Listening A1: reply with one JSON object."]
    assert rules.check_speaking(None) == ["Speaking: reply with one JSON object."]
    assert rules.check_plan("x", []) == ["plan: reply with one JSON object."]


# --- Listening -----------------------------------------------------------------------------------------


def listening_with(index, **changes):
    def change(spec):
        spec["questions"][index].update(changes)

    return change


def swap_evidence(spec):
    qs = spec["questions"]
    qs[0]["evidence"], qs[3]["evidence"] = qs[3]["evidence"], qs[0]["evidence"]


def short_recording(spec):
    spec["transcript"] = spec["transcript"][:1]


def stage_direction(spec):
    spec["transcript"][0]["text"] += " (laughs)"


def stranger(spec):
    spec["transcript"][0]["speaker"] = "Nobody"


def silent_speaker(spec):
    spec["speakers"].append({"name": "Zed", "accent": "UK", "gender": "male"})


def long_line(spec):
    spec["transcript"][0]["text"] = " ".join(["word"] * 200) + "."


def very_long_sentences(spec):
    spec["transcript"] = [{"speaker": spec["speakers"][0]["name"], "text": " ".join(["word"] * 300) + "."}]


LISTENING_PROBLEMS = [
    ("A1", short_recording, "the recording is"),
    ("A1", stage_direction, "remove stage directions, brackets and markdown"),
    ("A1", stranger, "who is not in speakers"),
    ("A1", silent_speaker, "give 2 speaker(s) for A1"),
    ("A1", lambda s: s["speakers"][0].update(accent="CA"), "needs accent in ('UK', 'US')"),
    ("A1", lambda s: s["speakers"][0].update(gender="other"), "gender in ('female', 'male')"),
    ("A1", lambda s: s["speakers"][1].update(name=s["speakers"][0]["name"]), "speaker names must be different"),
    ("A1", lambda s: s["speakers"][0].update(name="Ann: the first"), "plain name"),
    ("A1", lambda s: s.update(transcript="text"), "give transcript as a list"),
    ("A1", lambda s: s.update(speakers="Anna"), "give speakers as a list of objects"),
    ("A1", long_line, "a transcript line is longer than 150 words"),
    ("C1", very_long_sentences, "for C1 keep them under 26"),  # 300 words is in C1's range; one sentence is not
    ("A1", lambda s: s["questions"].pop(), "give exactly 4 questions; found 3"),
    ("A1", swap_evidence, "answered earlier in the recording than the question before it"),
    ("A1", listening_with(1, evidence="not said anywhere in this recording"), "is not in the recording word for word"),
    ("A1", listening_with(2, evidence=None), 'give "evidence"'),
    ("A1", listening_with(0, options=["a", "a", "b", "c"]), "two options say the same thing"),
    ("A1", listening_with(0, options=["a", "b", "c"]), "give exactly 4 options"),
    ("A1", listening_with(0, answer=-1), "answer must be the index"),
    ("A1", listening_with(0, explanation_vi="No Vietnamese here, only English words."), "explanation_vi"),
    ("A1", lambda s: s.update(topic=""), "give the topic"),
]


def listening_cases():
    return [pytest.param(level, change, problem, id=f"{level}-{problem[:50]}")
            for level, change, problem in LISTENING_PROBLEMS]


@pytest.mark.parametrize("level, change, problem", listening_cases())
def test_listening_rules_say_what_to_change(level, change, problem):
    spec = sample.valid_listening(level)
    change(spec)
    problems = rules.check_listening(level, spec)
    assert any(problem in p for p in problems), problems


def test_a_recording_too_long_for_its_level_is_sent_back():
    spec = sample.valid_listening("A1")
    spec["transcript"] = [{"speaker": s["name"], "text": " ".join(sample.sentences(25, 6, "x", s["name"]))}
                          for s in spec["speakers"]]
    assert any("it must be 70-110 for A1" in p for p in rules.check_listening("A1", spec))


def test_long_sentences_are_too_hard_for_the_lower_levels_only():
    spec = sample.valid_listening("A2")
    text = " ".join(["word"] * 130) + "."
    spec["transcript"] = [{"speaker": spec["speakers"][0]["name"], "text": text}]
    assert any("keep them under 12" in p for p in rules.check_listening("A2", spec))


def test_a_listening_question_is_checked_against_the_recording_not_a_passage():
    spec = sample.valid_listening("B2")
    q = spec["questions"][1]
    q["options"][q["answer"]] = " ".join(spec["transcript"][0]["text"].split()[:5])  # said word for word

    assert any("repeats the recording word for word" in p for p in rules.check_listening("B2", spec))


# --- Speaking and the plan -----------------------------------------------------------------------------

SPEAKING_PROBLEMS = [
    (lambda s: s["part1"].pop(), "give exactly 3 Part 1 questions"),
    (lambda s: s["part1"].__setitem__(0, "word " * 20), "at most 15 words"),
    (lambda s: s["part2"].update(cue="Tell me about a person."), "starts with 'Describe"),
    (lambda s: s["part2"].update(explain="because it matters."), "starts with 'and explain"),
    (lambda s: s["part2"]["points"].pop(), "give exactly 3 Part 2 points"),
    (lambda s: s["part3"].__setitem__(1, "Why?"), "at least 8 words"),
    (lambda s: s["part3"].pop(), "give exactly 3 Part 3 questions"),
    (lambda s: s.update(part2="a card"), '"part2" as'),
    (lambda s: s.update(part1=[""] * 3), "each a non-empty string"),
]


@pytest.mark.parametrize("change, problem", SPEAKING_PROBLEMS, ids=[p for _, p in SPEAKING_PROBLEMS])
def test_speaking_rules_say_what_to_change(change, problem):
    spec = sample.valid_speaking()
    change(spec)
    assert any(problem in p for p in rules.check_speaking(spec))


def test_a_speaking_prompt_used_before_is_sent_back():
    spec = sample.valid_speaking()
    seen = [spec["part1"][2], spec["part2"]["cue"], spec["part3"][0]]

    problems = rules.check_speaking(spec, seen)

    assert [p.split(": it repeats")[0] for p in problems] == [
        "Speaking, Part 1 question 3", "Speaking, Part 2 cue", "Speaking, Part 3 question 1"]
    assert all("write a different one" in p for p in problems)


def test_a_plan_with_the_wrong_number_of_topics_or_a_repeated_one_is_sent_back():
    plan = sample.valid_plan()
    plan["reading"].pop()
    assert any("exactly 5 reading topics" in p for p in rules.check_plan(plan, []))

    plan = sample.valid_plan()
    plan["title"] = " "
    assert any("give a short title" in p for p in rules.check_plan(plan, []))

    plan = sample.valid_plan()
    plan["speaking"] = ""
    assert any("give the speaking theme" in p for p in rules.check_plan(plan, []))

    plan = sample.valid_plan()
    used = [{"set": "old", "slot": "reading-B1", "topic": plan["reading"][2]}]
    assert any("repeats a topic already used" in p for p in rules.check_plan(plan, used))

    plan = sample.valid_plan()
    plan["listening"][4] = plan["reading"][0]  # one topic for two slots
    assert any("repeats a topic already used" in p for p in rules.check_plan(plan, []))


def test_the_topics_a_paper_used_up_are_recorded_by_slot():
    topics = rules.topics_of(sample.valid_plan())
    assert list(topics) == [f"reading-{lv}" for lv in LEVELS] + [f"listening-{lv}" for lv in LEVELS] + ["speaking"]


# --- Stems seen before ---------------------------------------------------------------------------------


def test_a_stem_counts_as_repeated_when_only_case_punctuation_or_the_gap_differ():
    assert history.repeated("She ___ a teacher.", ["she is a teacher"]) is None  # the gap is a word missing
    assert history.repeated("She ___ a nurse.", ["She ___ a nurse!"]) == "She ___ a nurse!"
    assert history.repeated("She ___ a nurse.", ["He ___ a nurse."]) == "He ___ a nurse."
    assert history.repeated("They ___ to school every day.", ["I ___ coffee in the morning."]) is None
    assert history.repeated("", ["anything"]) is None


def test_the_stem_record_survives_a_round_trip_and_hands_back_the_newest_of_a_level(tmp_path):
    path = tmp_path / "seeds" / "stems.json"
    history.record_stems("one", [{"level": "A1", "kind": "grammar", "stem": "a"},
                                 {"level": "B1", "kind": "grammar", "stem": "b"}], path)
    history.record_stems("two", [{"level": "A1", "kind": "grammar", "stem": "c"}], path)

    stems = history.load_stems(path)

    assert [e["set"] for e in stems] == ["one", "one", "two"]
    assert history.recent(stems, "A1") == ["a", "c"] and history.recent(stems, "A1", limit=1) == ["c"]
    assert history.load_stems(tmp_path / "missing.json") == []


# --- The built paper -----------------------------------------------------------------------------------


def first_question(paper, section=0, part=0, qset=0):
    return paper["content"]["sections"][section]["parts"][part]["questionSets"][qset]["questions"][0]


def all_questions(paper, section):
    return [q for p in paper["content"]["sections"][section]["parts"] for qs in p["questionSets"]
            for q in qs["questions"]]


def drop_reading_question(paper):
    paper["content"]["sections"][0]["parts"][0]["questionSets"][0]["questions"].pop()


def relevel(paper):
    all_questions(paper, 0)[0]["questionCategory"] = "C1_GRAMMAR"


def unsorted_levels(paper):
    parts = paper["content"]["sections"][1]["parts"]
    parts[0], parts[4] = parts[4], parts[0]


def two_correct(paper):
    for option in first_question(paper)["options"]:
        option["correct"] = True


def no_correct(paper):
    for option in first_question(paper)["options"]:
        option["correct"] = False


def duplicate_options(paper):
    options = first_question(paper)["options"]
    options[1]["content"] = options[0]["content"]


def english_explanation(paper):
    first_question(paper)["explanation"] = "This explanation is in English."


def swap_sections(paper):
    sections = paper["content"]["sections"]
    sections[0], sections[1] = sections[1], sections[0]


def duplicate_stem(paper):
    all_questions(paper, 0)[1]["content"] = all_questions(paper, 0)[0]["content"]


def every_answer_in_a(paper):
    for q in all_questions(paper, 0) + all_questions(paper, 1):
        q["options"].sort(key=lambda o: not o["correct"])


def correct_option_is_the_longest(paper):
    for q in all_questions(paper, 0)[:20]:
        for o in q["options"]:
            if o["correct"]:
                o["content"] += " and a good deal more words than the rest"


PAPER_PROBLEMS = [
    (lambda p: p["metadata"].update(examType="MOCK"), "examType must be LEVEL_CHECK"),
    (lambda p: p["metadata"].update(certificateType="IELTS", certificateVariant="ACADEMIC"), "no certificate type"),
    (swap_sections, "READING, LISTENING, SPEAKING in that order"),
    (lambda p: p["content"]["sections"].pop(), "READING, LISTENING, SPEAKING in that order"),
    (drop_reading_question, "READING has 29 questions; it must have 30"),
    (relevel, "READING has 5 A1 questions; it must have 6"),
    (relevel, "READING has 7 C1 questions; it must have 6"),
    (unsorted_levels, "from the easiest level to the hardest"),
    (two_correct, "exactly one correct"),
    (no_correct, "exactly one correct"),
    (duplicate_options, "non-empty and different"),
    (english_explanation, "needs an explanation in Vietnamese"),
    (lambda p: first_question(p).update(maxRawScore=2), "must be worth 1 point"),
    (lambda p: first_question(p).update(questionType="MULTIPLE_CHOICE"), "must be SINGLE_CHOICE"),
    (lambda p: first_question(p).update(difficultyLevel="HARD"), "difficultyLevel does not match its level"),
    (lambda p: p["content"]["sections"][0].update(timeLimitSeconds=60), "READING clock is 60 seconds"),
    (lambda p: p["content"]["sections"][1].update(maxRawScore=19), "LISTENING declares 19 points"),
    (lambda p: p["content"]["sections"][1]["parts"].pop(), "LISTENING must have 5 parts"),
    (lambda p: p["metadata"].update(durationSeconds=3600),
     "durationSeconds must be the sum of the section clocks, 3900"),
    (lambda p: p["metadata"].update(maxRawScore=100), "maxRawScore must be the sum of the sections, 77"),
    (lambda p: p["metadata"].update(submissionWindowSeconds=None), "a Speaking section needs a window"),
    (lambda p: first_question(p).update(orderNo=99), "orderNo must run 1, 2, 3"),
    (lambda p: first_question(p, 2).update(taskType="PART_2"), "one SPOKEN_RESPONSE question each for PART_1"),
    (lambda p: first_question(p, 2).update(questionType="WRITTEN_RESPONSE"), "SPOKEN_RESPONSE question each"),
    (lambda p: first_question(p, 2).update(maxRawScore=10), "each SPEAKING question must be worth 9 points"),
    (lambda p: p["content"]["sections"][2].update(timeLimitSeconds=900), "SPEAKING must run 600 seconds"),
    (duplicate_stem, "repeats an earlier question"),
    (every_answer_in_a, "the correct answer is option A in 100% of the questions"),
    (correct_option_is_the_longest, "the correct option is the longest in"),
]


@pytest.mark.parametrize("change, problem", PAPER_PROBLEMS, ids=[p for _, p in PAPER_PROBLEMS])
def test_the_built_paper_is_checked_against_the_blueprint(change, problem):
    paper = copy.deepcopy(sample.valid_paper())
    change(paper)
    problems = rules.check_paper(paper)
    assert any(problem in p for p in problems), problems


def test_a_valid_built_paper_passes():
    assert rules.check_paper(sample.valid_paper()) == []


def test_a_question_of_an_earlier_paper_is_found_in_the_built_paper():
    paper = sample.valid_paper(0)
    earlier = [all_questions(paper, 1)[3]["content"]]
    assert any("repeats an earlier question" in p for p in rules.check_paper(paper, earlier))
