"""The level-check generator end to end with a stand-in model: plan, write, check, send problems back, build, reject.

Nothing here reaches a model, a speech service, a backend or a database; the registries and output folders are
temporary, so the repository's own seeds and output are never read or written."""

from __future__ import annotations

import copy
import json
from datetime import UTC, datetime

import level_check_samples as sample
import pytest
from generators import generate_level_check_set as g
from ielts import topics as ielts_topics
from level_check import blueprint as bp
from level_check import history, rules

NOW = datetime(2026, 12, 3, 10, 0, tzinfo=UTC)
FILES = {"paper.json", "transcript.md", "voices.json", "rates.json", "components.json", "report.md"}
STEMS_PER_PAPER = 30 + 20 + 7  # reading, listening, and speaking Part 1 (3), the Part 2 cue, Part 3 (3)
TOPICS_PER_PAPER = 11  # five reading, five listening, one speaking theme


@pytest.fixture
def places(tmp_path):
    return {"out_root": tmp_path / "out", "rejects_root": tmp_path / "rej",
            "topics_registry": tmp_path / "topics.json", "stems_registry": tmp_path / "stems.json"}


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def asked(writer, component):
    """The conversations the writer was given for one component, in order."""
    return [m for m in writer.calls if sample.StandIn.component(m[1]["content"]) == component]


def wrong_option_count(level):
    reply = sample.valid_reading(level)
    reply["questions"][0]["options"] = reply["questions"][0]["options"][:3]
    return reply


# --- One paper -----------------------------------------------------------------------------------------


def test_one_paper_is_written_checked_and_its_topics_and_stems_recorded(places):
    writer = sample.StandIn()

    folder = g.generate(writer, now=NOW, **places)

    assert folder.parent == places["out_root"] and folder.name.startswith("lc-20261203-100000-paper-")
    assert {p.name for p in folder.iterdir()} == FILES  # recording is a separate step
    assert rules.check_paper(read(folder / "paper.json")) == []
    assert len(writer.calls) == 12  # a plan, five reading blocks, five recordings, the speaking tasks
    assert len(ielts_topics.load(places["topics_registry"])) == TOPICS_PER_PAPER
    assert len(history.load_stems(places["stems_registry"])) == STEMS_PER_PAPER
    assert not places["rejects_root"].exists()


def test_the_saved_files_are_what_the_loader_and_the_recorder_read(places):
    folder = g.generate(sample.StandIn(), now=NOW, **places)

    components = read(folder / "components.json")
    assert set(components) == {"plan", "reading", "listening", "speaking"}
    assert list(components["reading"]) == list(bp.LEVELS) and list(components["listening"]) == list(bp.LEVELS)
    assert sorted(read(folder / "voices.json")) == ["1", "2", "3", "4", "5"]
    assert read(folder / "rates.json") == {"1": "-25%", "2": "-15%", "3": "-5%", "4": "+0%", "5": "+5%"}
    transcript = (folder / "transcript.md").read_text(encoding="utf-8")
    assert all(f"## Part {n} " in transcript for n in range(1, 6))
    report = (folder / "report.md").read_text(encoding="utf-8")
    assert "## Correct option by position" in report and "paper: blueprint" in report


def test_the_prompts_carry_no_model_name_and_the_system_prompt_goes_with_every_component(places):
    writer = sample.StandIn()

    g.generate(writer, now=NOW, **places)

    assert {m[0]["role"] for m in writer.calls} == {"system"}
    assert len({m[0]["content"] for m in writer.calls}) == 1
    text = json.dumps(writer.calls).lower()
    assert not any(name in text for name in ("gpt", "claude", "gemini", "llama", "mistral"))


# --- Problems go back to the model ---------------------------------------------------------------------


def test_a_component_that_fails_once_is_sent_the_problems_and_the_paper_is_still_written(places):
    writer = sample.StandIn({"reading-B1": [wrong_option_count("B1")]})

    folder = g.generate(writer, now=NOW, **places)

    assert len(writer.calls) == 13
    first, second = asked(writer, "reading-B1")
    assert len(second) == len(first) + 2  # the bad reply, then the checker's problems
    assert second[-2]["role"] == "assistant" and second[-1]["role"] == "user"
    assert "give exactly 4 options, each a string" in second[-1]["content"]
    assert "Reading B1, question 1" in second[-1]["content"]
    report = (folder / "report.md").read_text(encoding="utf-8")
    assert "reading-B1: attempt 1, 1 problem(s)" in report and "reading-B1: attempt 2, 0 problem(s)" in report


def test_a_reply_the_model_could_not_produce_counts_as_an_attempt(places):
    class Flaky(sample.StandIn):
        failed = False

        def complete(self, messages):
            if not self.failed and self.component(messages[1]["content"]) == "speaking":
                self.failed = True
                self.calls.append(messages)
                raise ValueError("not JSON")
            return super().complete(messages)

    writer = Flaky()

    g.generate(writer, now=NOW, **places)

    first, second = asked(writer, "speaking")
    assert len(second) == len(first) + 1
    assert second[-1]["content"].startswith("The checker rejected your reply") and "not JSON" in second[-1]["content"]


def test_a_plan_that_reuses_an_earlier_topic_is_sent_back_and_the_next_one_is_used(places):
    ielts_topics.record("earlier", rules.topics_of(sample.valid_plan(0)), places["topics_registry"])
    writer = sample.StandIn()

    folder = g.generate(writer, now=NOW, **places)

    first, second = asked(writer, "plan")
    assert "repeats a topic already used" in second[-1]["content"]
    assert first[1]["content"].count("\n- ") > 0
    assert read(folder / "components.json")["plan"] == sample.valid_plan(1)


# --- Rejects -------------------------------------------------------------------------------------------


def test_a_component_that_never_passes_is_rejected_with_the_last_reply_and_nothing_is_kept(places):
    bad = wrong_option_count("C1")
    writer = sample.StandIn({"reading-C1": [copy.deepcopy(bad) for _ in range(3)]})

    with pytest.raises(g.PaperRejected) as rejected:
        g.generate(writer, now=NOW, **places)

    error = rejected.value
    assert error.component == "reading-C1" and error.folder.parent == places["rejects_root"]
    saved = read(error.folder / "reading-C1.json")
    assert saved["last_reply"] == bad
    assert any("give exactly 4 options" in p for p in saved["problems"]) and saved["problems"] == error.problems
    assert len(asked(writer, "reading-C1")) == 3
    assert asked(writer, "listening-A1") == [] and asked(writer, "speaking") == []  # it stopped there
    assert not places["out_root"].exists()
    assert not places["topics_registry"].exists() and not places["stems_registry"].exists()


def test_the_attempts_flag_limits_the_tries(places):
    writer = sample.StandIn({"listening-A1": [{"topic": "x"}, {"topic": "y"}]})

    with pytest.raises(g.PaperRejected):
        g.generate(writer, attempts=1, now=NOW, **places)

    assert len(asked(writer, "listening-A1")) == 1


def test_a_question_asked_in_an_earlier_paper_is_not_accepted_again(places):
    g.generate(sample.StandIn(), now=NOW, **places)
    stems_before = history.load_stems(places["stems_registry"])
    # a plan with new topics, but the model writes the same questions as before
    again = sample.StandIn({"plan": [sample.valid_plan(1)]})

    with pytest.raises(g.PaperRejected) as rejected:
        g.generate(again, now=NOW, **places)

    assert rejected.value.component == "reading-A1"
    assert any("repeats an earlier question" in p for p in rejected.value.problems)
    assert history.load_stems(places["stems_registry"]) == stems_before  # nothing new was recorded


def test_a_paper_set_aside_does_not_use_up_its_topics(places):
    writer = sample.StandIn({"speaking": [{"part1": []}] * 3})

    with pytest.raises(g.PaperRejected):
        g.generate(writer, now=NOW, **places)

    assert ielts_topics.load(places["topics_registry"]) == []


def test_a_set_id_never_reuses_a_folder():
    taken = {"lc-20261203-100000-a-title", "lc-20261203-100000-a-title-2"}

    assert g._set_id(NOW, "A title", lambda c: c in taken) == "lc-20261203-100000-a-title-3"
    assert g._set_id(NOW, "A title", lambda c: False) == "lc-20261203-100000-a-title"


# --- Several papers ------------------------------------------------------------------------------------


def test_each_paper_of_a_run_has_topics_and_questions_of_its_own(places):
    writer = sample.StandIn()

    written, rejected = g.run(writer, 3, **places)

    assert len(written) == 3 and rejected == [] and len({f.name for f in written}) == 3
    plans = [read(f / "components.json")["plan"] for f in written]
    topics = [set(plan["reading"] + plan["listening"] + [plan["speaking"]]) for plan in plans]
    assert not (topics[0] & topics[1]) and not (topics[1] & topics[2]) and not (topics[0] & topics[2])
    stems = [q["content"] for f in written for s in read(f / "paper.json")["content"]["sections"][:2]
             for p in s["parts"] for qs in p["questionSets"] for q in qs["questions"]]
    assert len(stems) == len(set(stems)) == 150  # nothing repeated across the run
    assert len(history.load_stems(places["stems_registry"])) == 3 * STEMS_PER_PAPER


def test_the_next_paper_is_told_which_topics_are_taken(places):
    writer = sample.StandIn()

    g.run(writer, 2, **places)

    first_ask, second_ask = (m[1]["content"] for m in asked(writer, "plan"))
    first_plan = sample.valid_plan(0)
    assert first_plan["reading"][0] not in first_ask
    assert all(topic in second_ask for topic in first_plan["reading"] + first_plan["listening"])


def test_a_paper_that_fails_does_not_stop_the_others(places):
    writer = sample.StandIn({"reading-A1": [wrong_option_count("A1")] * 3})

    written, rejected = g.run(writer, 2, **places)

    assert len(written) == 1 and len(rejected) == 1
    assert rejected[0].component == "reading-A1"
    assert len(list(places["out_root"].iterdir())) == 1 and len(list(places["rejects_root"].iterdir())) == 1


# --- Recording -----------------------------------------------------------------------------------------


def test_with_record_each_written_paper_is_recorded_and_without_it_none_is(places):
    recorded = []

    written, _ = g.run(sample.StandIn(), 2, record=True, recorder=recorded.append, **places)
    assert len(written) == 2 and recorded == written
    recorded.clear()

    g.run(sample.StandIn(), 1, record=False, recorder=recorded.append, **places)
    assert recorded == []


def test_a_recording_that_fails_keeps_the_paper_and_says_how_to_record_it_again(places, capsys):
    def broken(_folder):
        raise RuntimeError("no network")

    written, rejected = g.run(sample.StandIn(), 1, record=True, recorder=broken, **places)

    assert len(written) == 1 and rejected == []
    out = capsys.readouterr().out
    assert "recording failed (no network)" in out and f"synthesize_ielts_trial_audio.py --set-dir {written[0]}" in out


def test_the_recorder_gets_the_five_recordings_each_at_its_speech_rate(places, monkeypatch):
    import synthesize_ielts_trial_audio as recorder_module

    seen = {}

    def fake_record_all(transcript, out_dir, stem, table=None, dry_run=False, expected=(1, 2, 3, 4), rates=None):
        seen.update(transcript=transcript, out_dir=out_dir, stem=stem, table=table, expected=list(expected),
                    rates=rates)
        return []

    monkeypatch.setattr(recorder_module, "record_all", fake_record_all)
    folder = g.generate(sample.StandIn(), now=NOW, **places)

    g.record_listening(folder)

    assert seen["transcript"] == folder / "transcript.md" and seen["out_dir"] == folder / "audio"
    assert seen["stem"] == "part-{}.mp3" and seen["expected"] == [1, 2, 3, 4, 5]
    assert seen["rates"] == {1: "-25%", 2: "-15%", 3: "-5%", 4: "+0%", 5: "+5%"}
    assert sorted(seen["table"]) == [1, 2, 3, 4, 5]


# --- The command line ----------------------------------------------------------------------------------


def test_dry_run_calls_no_model_and_writes_nothing(monkeypatch, capsys):
    def forbidden(*_args, **_kwargs):
        raise AssertionError("a dry run must not reach the model or write papers")

    monkeypatch.setattr(g.OpenAiCompatible, "from_env", forbidden)
    monkeypatch.setattr(g, "run", forbidden)

    status = g.main(["--dry-run", "--count", "5", "--record"])

    out = capsys.readouterr().out
    assert status == 0
    assert "READING  30 questions x 1 point" in out and "SPEAKING 3 questions x 9 points" in out
    assert "5 paper(s)" in out and "record Listening: yes" in out
    assert "Plan one level check paper" in out
    assert "Write the Reading block for CEFR level A1" in out
    assert "Write the Listening recording for CEFR level A1" in out and "Write the Speaking tasks" in out
    assert "IELTS_LLM_BASE_URL" in out


def test_the_count_and_attempts_must_be_positive():
    for flags in (["--count", "0"], ["--attempts", "0"]):
        with pytest.raises(SystemExit) as stop:
            g.main(flags)
        assert stop.value.code == 2


def test_main_hands_the_flags_to_the_run_and_prints_the_load_command(monkeypatch, capsys):
    calls = {}
    folders = [g.OUTPUT / "lc-one", g.OUTPUT / "lc-two"]

    def fake_run(writer, count, record, **places):
        calls.update(writer=writer, count=count, record=record, places=places)
        return folders, []

    monkeypatch.setattr(g.OpenAiCompatible, "from_env", classmethod(lambda cls: "the-writer"))
    monkeypatch.setattr(g, "run", fake_run)

    status = g.main(["--count", "5", "--record", "--attempts", "4", "--brief", "travel"])

    out = capsys.readouterr().out
    assert status == 0
    assert calls == {"writer": "the-writer", "count": 5, "record": True,
                     "places": {"attempts": 4, "brief": "travel"}}
    assert "2 of 5 paper(s) written, 0 rejected." in out
    assert ("python scripts/load_level_check.py --base-url <backend> --set-dir "
            "data_pipeline/output/level_check/lc-one data_pipeline/output/level_check/lc-two") in out
    assert "No audio yet" not in out


def test_without_record_main_says_how_to_record_and_a_rejected_paper_makes_it_fail(monkeypatch, capsys):
    monkeypatch.setattr(g.OpenAiCompatible, "from_env", classmethod(lambda cls: None))
    rejected = g.PaperRejected(g.REJECTS / "x", "plan", [])
    monkeypatch.setattr(g, "run", lambda *a, **k: ([g.OUTPUT / "lc-one"], [rejected]))

    status = g.main([])

    out = capsys.readouterr().out
    assert status == 1 and "1 of 1 paper(s) written, 1 rejected." in out
    assert "No audio yet" in out and "--set-dir <set>" in out


def test_main_with_nothing_written_prints_no_load_command(monkeypatch, capsys):
    monkeypatch.setattr(g.OpenAiCompatible, "from_env", classmethod(lambda cls: None))
    monkeypatch.setattr(g, "run", lambda *a, **k: ([], [g.PaperRejected(g.REJECTS / "x", "plan", [])]))

    assert g.main(["--count", "1"]) == 1

    assert "load_level_check.py" not in capsys.readouterr().out
