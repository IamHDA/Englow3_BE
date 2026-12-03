"""scripts/load_ielts_trial.py: what the loader does to a four-section paper, offline.

The paper is loaded as it is; the loader only attaches media. These tests cover the rules it keeps: it refuses a
paper that is not the four-section mock test, puts the chart on Writing Task 1's question set and the audio on the
Listening parts, and changes nothing else. No network is used: the last tests run main() against a pretend backend and a
pretend Supabase (supabase_fake.py) to check how it signs in.
"""

from __future__ import annotations

import copy
import importlib.util
import io
import json
import shutil
import sys
import urllib.request
from pathlib import Path

import pytest
from supabase_fake import EMAIL, KEY, PASSWORD, SUPABASE, FakeSupabase, Router, Terminal

REPO = Path(__file__).resolve().parents[2]
RESOURCES = REPO / "src" / "test" / "resources" / "ielts"

_spec = importlib.util.spec_from_file_location("load_ielts_trial", REPO / "scripts" / "load_ielts_trial.py")
loader = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(loader)
admin_login = sys.modules["admin_login"]  # the module the loader signs in with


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


# --- How main() gets its token -------------------------------------------------------------------------

BASE = "https://api.test"
TOKEN = "staff-token"


class Api:
    """The admin API as far as this loader uses it, for one draft. `log` holds (method, path, Authorization)."""

    def __init__(self):
        self.log = []
        self.role = "ADMIN"

    def __call__(self, request, timeout=None):
        method, path = request.get_method(), request.full_url.removeprefix(BASE)
        self.log.append((method, path, request.get_header("Authorization")))
        answers = {
            ("GET", "/api/user/me"): {"id": "user-1", "email": EMAIL, "role": self.role},
            ("POST", "/api/admin/exams/authoring"): {"id": "exam-1", "version": 1},
            ("POST", "/api/admin/exams/exam-1/media"): {"objectKey": "exam-1/images/chart.png"},
            ("PUT", "/api/admin/exams/exam-1/authoring"): {"id": "exam-1", "version": 2},
            ("POST", "/api/admin/exams/exam-1/submit-for-review"): None,
        }
        if (method, path) not in answers:
            raise AssertionError(f"unexpected request {method} {path}")
        answer = answers[(method, path)]
        return io.BytesIO(b"" if answer is None else json.dumps(answer).encode())

    def steps(self):
        return [(method, path) for method, path, _auth in self.log]


@pytest.fixture
def api(monkeypatch, tmp_path):
    """A pretend backend and Supabase; no Supabase setting from this machine, and none of the real audio."""
    for name in ("ENGLOW_TOKEN", "SUPABASE_URL", "SUPABASE_ISSUER_URI", "SUPABASE_PUBLISHABLE_KEY", "SUPABASE_ANON_KEY",
                 "NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY"):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setattr(admin_login, "ENV_FILE", tmp_path / "no-such.env")
    fake = Api()
    fake.supabase = FakeSupabase()
    monkeypatch.setattr(urllib.request, "urlopen", Router(fake.supabase, fake))
    return fake


def run(*args, tmp_path):
    return loader.main(["--base-url", BASE + "/", "--audio-dir", str(tmp_path / "no-audio"), *args])


def sign_in_settings(monkeypatch):
    monkeypatch.setenv("SUPABASE_ISSUER_URI", SUPABASE + "/auth/v1")
    monkeypatch.setenv("SUPABASE_PUBLISHABLE_KEY", KEY)


LOADED = [("POST", "/api/admin/exams/authoring"), ("POST", "/api/admin/exams/exam-1/media"),
          ("PUT", "/api/admin/exams/exam-1/authoring"), ("POST", "/api/admin/exams/exam-1/submit-for-review")]


def test_the_token_in_the_environment_is_used_as_it_is_and_nothing_is_asked(api, tmp_path, monkeypatch):
    monkeypatch.setenv("ENGLOW_TOKEN", TOKEN)
    terminal = Terminal(monkeypatch)  # any prompt fails the test

    run(tmp_path=tmp_path)

    assert api.steps() == LOADED and {auth for *_, auth in api.log} == {f"Bearer {TOKEN}"}
    assert terminal.prompts == [] and api.supabase.log == []


def test_without_a_token_it_signs_in_from_the_terminal_and_checks_the_role_first(api, tmp_path, monkeypatch, capsys):
    sign_in_settings(monkeypatch)
    terminal = Terminal(monkeypatch, typed=[EMAIL], passwords=[PASSWORD])

    run(tmp_path=tmp_path)

    assert api.steps() == [("GET", "/api/user/me"), *LOADED]
    assert terminal.prompts == ["Email: ", "Password: "]
    assert f"Signed in as {EMAIL} (ADMIN)." in capsys.readouterr().out


def test_each_request_carries_the_token_renewed_just_before_it(api, tmp_path, monkeypatch, capsys):
    sign_in_settings(monkeypatch)
    Terminal(monkeypatch, passwords=[PASSWORD])
    api.supabase.expires_in = 100  # under the five minutes: renewed before every request

    run("--email", EMAIL, tmp_path=tmp_path)

    assert [auth for *_, auth in api.log] == [f"Bearer access-{n}" for n in range(2, len(api.log) + 2)]
    assert api.supabase.grants() == ["password"] + ["refresh_token"] * len(api.log)
    captured = capsys.readouterr()
    assert PASSWORD not in captured.out + captured.err and "access-" not in captured.out + captured.err


def test_an_account_that_is_not_staff_or_admin_is_stopped_before_anything_is_created(api, tmp_path, monkeypatch):
    sign_in_settings(monkeypatch)
    Terminal(monkeypatch, passwords=[PASSWORD])
    api.role = "LEARNER"

    with pytest.raises(SystemExit, match="role is LEARNER.*Nothing was created"):
        run("--email", EMAIL, tmp_path=tmp_path)

    assert api.steps() == [("GET", "/api/user/me")]


def test_a_paper_that_cannot_be_loaded_is_refused_before_any_password_is_asked(api, tmp_path, monkeypatch):
    sign_in_settings(monkeypatch)
    terminal = Terminal(monkeypatch)  # any prompt fails the test
    folder = tmp_path / "set"
    folder.mkdir()
    shutil.copy(RESOURCES / "academic-trial-mock-test-1.json", folder / "paper.json")  # and no task1-chart.png

    with pytest.raises(SystemExit, match="task1-chart.png does not exist"):
        run("--set-dir", str(folder), tmp_path=tmp_path)

    assert terminal.prompts == [] and api.log == [] and api.supabase.log == []
