"""scripts/load_level_check.py against a pretend backend: what it calls, in what order, and what it never does.

`urllib.request.urlopen` is replaced, so the real request code (headers, JSON, multipart) runs but nothing leaves
the machine. The pretend backend keeps drafts the way the admin API does: a draft has a version, the paper is saved
again with that version, and a paper sent for review cannot be saved again."""

from __future__ import annotations

import importlib.util
import io
import json
import sys
import urllib.error
import urllib.request
from pathlib import Path

import level_check_samples as sample
import pytest

REPO = Path(__file__).resolve().parents[2]


def load_script(name):
    spec = importlib.util.spec_from_file_location(name, REPO / "scripts" / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


loader = load_script("load_level_check")
admin_api = sys.modules["admin_api"]  # the module both loaders import their calls from

BASE = "https://api.test"
TOKEN = "staff-token"


class Backend:
    """The admin authoring API, as far as the loader uses it. Every request is kept in `log`."""

    def __init__(self):
        self.log: list[dict] = []
        self.drafts: dict[str, dict] = {}
        self.submitted: list[str] = []
        self.failures: dict[tuple[str, str], list] = {}  # (method, path-ending) -> errors to raise, first to last

    def __call__(self, request, timeout=None):
        method, path = request.get_method(), request.full_url.removeprefix(BASE)
        body = request.data or b""
        entry = {"method": method, "path": path, "auth": request.get_header("Authorization"),
                 "type": request.get_header("Content-type"), "body": body}
        self.log.append(entry)
        for (m, ending), errors in self.failures.items():
            if m == method and path.endswith(ending) and errors:
                raise errors.pop(0)
        payload = self.answer(method, path, body, entry)
        return io.BytesIO(b"" if payload is None else json.dumps(payload).encode())

    def answer(self, method, path, body, entry):
        if (method, path) == ("POST", "/api/admin/exams/authoring"):
            paper = json.loads(body)
            exam_id = f"exam-{len(self.drafts) + 1}"
            self.drafts[exam_id] = {"id": exam_id, "version": 1, "paper": paper, "status": "DRAFT"}
            return {"id": exam_id, "version": 1}
        parts = path.strip("/").split("/")  # api admin exams <id> <what>
        exam = self.drafts.get(parts[3]) if len(parts) > 3 else None
        if exam is None:
            raise AssertionError(f"unexpected request {method} {path}")
        if method == "GET" and parts[4:] == ["authoring"]:
            return {"id": exam["id"], "version": exam["version"]}
        if method == "POST" and parts[4:] == ["media"]:
            head, _, rest = body.partition(b"\r\n\r\n")
            name = head.split(b'filename="')[1].split(b'"')[0].decode()
            entry["file"], entry["content"] = name, rest.rsplit(b"\r\n--", 1)[0]
            return {"objectKey": f"{exam['id']}/audios/{name}"}
        if method == "PUT" and parts[4:] == ["authoring"]:
            saved = json.loads(body)
            assert exam["status"] == "DRAFT", "a paper sent for review cannot be saved again"
            assert saved["version"] == exam["version"], "saved with a stale version"
            exam["version"] += 1
            exam["paper"] = saved
            return {"id": exam["id"], "version": exam["version"]}
        if method == "POST" and parts[4:] == ["submit-for-review"]:
            exam["status"] = "IN_REVIEW"
            self.submitted.append(exam["id"])
            return None
        raise AssertionError(f"unexpected request {method} {path}")

    def steps(self):
        return [(e["method"], e["path"]) for e in self.log]


@pytest.fixture
def backend(monkeypatch):
    fake = Backend()
    monkeypatch.setattr(urllib.request, "urlopen", fake)
    monkeypatch.setattr(admin_api.time, "sleep", lambda _seconds: None)
    monkeypatch.setenv("ENGLOW_TOKEN", TOKEN)
    return fake


def make_set(root: Path, name="lc-one", paper=0, parts=5) -> Path:
    """A folder as the generator leaves it: paper.json and audio/part-N.mp3, each recording with bytes of its own."""
    folder = root / name
    (folder / "audio").mkdir(parents=True)
    (folder / "paper.json").write_text(json.dumps(sample.valid_paper(paper)), encoding="utf-8")
    for n in range(1, parts + 1):
        (folder / "audio" / f"part-{n}.mp3").write_bytes(f"{name} recording {n}".encode())
    return folder


def run(*args):
    return loader.main(["--base-url", BASE + "/", *args])


def listening_keys(paper):
    section = next(s for s in paper["content"]["sections"] if s["sectionType"] == "LISTENING")
    return [part.get("audioObjectKey") for part in section["parts"]]


def other_keys(paper):
    return [part.get("audioObjectKey") for s in paper["content"]["sections"] if s["sectionType"] != "LISTENING"
            for part in s["parts"]]


# --- A paper is created, given its audio, and sent for review ------------------------------------------


def test_a_paper_is_created_then_gets_its_audio_then_is_sent_for_review_and_nothing_more(backend, tmp_path, capsys):
    folder = make_set(tmp_path)

    status = run("--set-dir", str(folder))

    assert status == 0
    assert backend.steps() == [
        ("POST", "/api/admin/exams/authoring"),
        *[("POST", "/api/admin/exams/exam-1/media")] * 5,
        ("PUT", "/api/admin/exams/exam-1/authoring"),
        ("POST", "/api/admin/exams/exam-1/submit-for-review"),
    ]
    assert backend.submitted == ["exam-1"]
    assert not any("publish" in path.replace("submit-for-review", "") or "approve" in path
                   for _method, path in backend.steps())
    out = capsys.readouterr().out
    assert "Draft created: exam-1" in out and "Paper sent for review" in out and "1 of 1 paper(s) sent" in out
    assert "approving publishes it to learners" in out


def test_every_request_carries_the_staff_token(backend, tmp_path):
    run("--set-dir", str(make_set(tmp_path)))

    assert {entry["auth"] for entry in backend.log} == {f"Bearer {TOKEN}"}
    assert backend.log[0]["type"] == "application/json"
    assert backend.log[1]["type"].startswith("multipart/form-data; boundary=")


def test_the_draft_is_the_paper_as_generated_with_no_audio_yet(backend, tmp_path):
    folder = make_set(tmp_path)

    run("--set-dir", str(folder))

    created = json.loads(backend.log[0]["body"])
    assert created == json.loads((folder / "paper.json").read_text(encoding="utf-8"))
    assert created["metadata"]["examType"] == "LEVEL_CHECK" and created["version"] is None
    assert listening_keys(created) == [None] * 5


def test_each_recording_goes_on_the_listening_part_of_the_same_number(backend, tmp_path):
    folder = make_set(tmp_path)

    run("--set-dir", str(folder))

    uploads = [e for e in backend.log if e["path"].endswith("/media")]
    assert [e["file"] for e in uploads] == [f"part-{n}.mp3" for n in range(1, 6)]
    assert [e["content"] for e in uploads] == [f"lc-one recording {n}".encode() for n in range(1, 6)]
    saved = backend.drafts["exam-1"]["paper"]
    assert listening_keys(saved) == [f"exam-1/audios/part-{n}.mp3" for n in range(1, 6)]
    assert all(key.startswith("exam-1/") for key in listening_keys(saved))  # the backend only accepts its own prefix


def test_only_the_listening_parts_get_audio_and_the_rest_of_the_paper_is_unchanged(backend, tmp_path):
    folder = make_set(tmp_path)
    original = json.loads((folder / "paper.json").read_text(encoding="utf-8"))

    run("--set-dir", str(folder))

    saved = backend.drafts["exam-1"]["paper"]
    assert other_keys(saved) == [None] * 8  # five Reading parts and three Speaking parts
    assert all(part.get("audioObjectKey") is None for part in other_parts(original))
    for section in saved["content"]["sections"]:
        for part in section["parts"]:
            part.pop("audioObjectKey", None)
    assert saved == {**original, "version": 1}  # saved with the version the draft came back with


def other_parts(paper):
    return [p for s in paper["content"]["sections"] for p in s["parts"]]


def test_the_paper_is_saved_with_the_version_the_draft_came_back_with(backend, tmp_path):
    run("--set-dir", str(make_set(tmp_path)))

    assert json.loads(backend.log[-2]["body"])["version"] == 1


def test_a_gateway_error_on_an_upload_is_tried_again(backend, tmp_path, capsys):
    backend.failures[("POST", "/media")] = [urllib.error.HTTPError(BASE, 502, "Bad Gateway", {}, io.BytesIO(b"busy"))]

    status = run("--set-dir", str(make_set(tmp_path)))

    assert status == 0
    assert "answered 502; trying again" in capsys.readouterr().out
    assert [e["path"] for e in backend.log].count("/api/admin/exams/exam-1/media") == 6  # five files, one repeated


def test_direct_upload_puts_the_files_in_the_bucket_instead_of_posting_them(backend, tmp_path, monkeypatch):
    sent = []

    def direct(exam_id, path, bucket="exams"):
        sent.append((exam_id, path.name))
        return f"{exam_id}/audios/{path.name}"

    monkeypatch.setattr(admin_api, "upload_direct", direct)

    run("--set-dir", str(make_set(tmp_path)), "--direct-upload")

    assert sent == [("exam-1", f"part-{n}.mp3") for n in range(1, 6)]
    assert not any(path.endswith("/media") for _method, path in backend.steps())
    assert listening_keys(backend.drafts["exam-1"]["paper"])[0] == "exam-1/audios/part-1.mp3"


# --- Several papers ------------------------------------------------------------------------------------


def test_several_set_dirs_are_loaded_one_after_another_each_in_full(backend, tmp_path, capsys):
    one, two = make_set(tmp_path, "lc-one", 0), make_set(tmp_path, "lc-two", 1)

    status = run("--set-dir", str(one), str(two))

    assert status == 0 and backend.submitted == ["exam-1", "exam-2"]
    paths = [path for _method, path in backend.steps()]
    assert paths.index("/api/admin/exams/exam-1/submit-for-review") < paths.index("/api/admin/exams/authoring", 1)
    assert backend.drafts["exam-1"]["paper"] != backend.drafts["exam-2"]["paper"]
    assert listening_keys(backend.drafts["exam-2"]["paper"]) == [f"exam-2/audios/part-{n}.mp3" for n in range(1, 6)]
    assert "2 of 2 paper(s) sent for review." in capsys.readouterr().out


def test_set_dir_may_be_repeated(backend, tmp_path):
    one, two = make_set(tmp_path, "lc-one", 0), make_set(tmp_path, "lc-two", 1)

    assert run("--set-dir", str(one), "--set-dir", str(two)) == 0

    assert backend.submitted == ["exam-1", "exam-2"]


def test_nothing_is_created_when_any_of_the_sets_is_not_ready(backend, tmp_path):
    ready, short = make_set(tmp_path, "lc-ready", 0), make_set(tmp_path, "lc-short", 1)
    (short / "audio" / "part-4.mp3").unlink()

    with pytest.raises(SystemExit) as stop:
        run("--set-dir", str(ready), str(short))

    assert "lc-short" in str(stop.value) and "no audio for part-4.mp3" in str(stop.value)
    assert "generate_level_check_set.py --record" in str(stop.value)
    assert backend.log == []


def test_a_set_that_fails_does_not_stop_the_others_and_says_how_to_carry_on(backend, tmp_path, capsys):
    backend.failures[("POST", "/exam-1/media")] = [
        urllib.error.HTTPError(BASE, 500, "Server Error", {}, io.BytesIO(b"storage is down"))]
    one, two = make_set(tmp_path, "lc-one", 0), make_set(tmp_path, "lc-two", 1)

    status = run("--set-dir", str(one), str(two))

    captured = capsys.readouterr()
    assert status == 1
    assert backend.submitted == ["exam-2"]  # the first never reached review; the second went all the way
    assert "1 of 2 paper(s) sent for review." in captured.out
    assert "FAILED" in captured.err and "lc-one" in captured.err and "storage is down" in captured.err
    assert "Carry on with --exam-id exam-1." in captured.err


# --- Carrying on with a draft --------------------------------------------------------------------------


def test_exam_id_carries_on_with_the_draft_and_creates_no_second_copy(backend, tmp_path, capsys):
    backend.failures[("POST", "/exam-1/media")] = [
        urllib.error.HTTPError(BASE, 500, "Server Error", {}, io.BytesIO(b"storage is down"))]
    folder = make_set(tmp_path)
    assert run("--set-dir", str(folder)) == 1
    backend.log.clear()

    status = run("--set-dir", str(folder), "--exam-id", "exam-1")

    assert status == 0 and backend.submitted == ["exam-1"] and len(backend.drafts) == 1
    assert backend.steps() == [
        ("GET", "/api/admin/exams/exam-1/authoring"),
        *[("POST", "/api/admin/exams/exam-1/media")] * 5,
        ("PUT", "/api/admin/exams/exam-1/authoring"),
        ("POST", "/api/admin/exams/exam-1/submit-for-review"),
    ]
    assert "Carrying on with draft exam-1" in capsys.readouterr().out


def test_exam_id_takes_exactly_one_set_dir(backend, tmp_path):
    one, two = make_set(tmp_path, "lc-one", 0), make_set(tmp_path, "lc-two", 1)

    with pytest.raises(SystemExit) as stop:
        run("--set-dir", str(one), str(two), "--exam-id", "exam-1")

    assert stop.value.code == 2 and backend.log == []


# --- What it refuses -----------------------------------------------------------------------------------


def test_a_token_is_required(backend, tmp_path, monkeypatch):
    monkeypatch.delenv("ENGLOW_TOKEN")

    with pytest.raises(SystemExit, match="Set ENGLOW_TOKEN"):
        run("--set-dir", str(make_set(tmp_path)))

    assert backend.log == []


def test_a_folder_without_a_paper_is_refused(backend, tmp_path):
    with pytest.raises(SystemExit, match="paper.json does not exist"):
        run("--set-dir", str(tmp_path))

    assert backend.log == []


def changed(**metadata):
    def change(paper):
        paper["metadata"].update(metadata)

    return change


def reordered(paper):
    sections = paper["content"]["sections"]
    sections[0], sections[1] = sections[1], sections[0]


def missing_a_speaking_task(paper):
    paper["content"]["sections"][2]["parts"].pop()


NOT_A_LEVEL_CHECK = [
    (changed(examType="MOCK"), "examType must be LEVEL_CHECK; it is 'MOCK'"),
    (changed(certificateType="IELTS"), "a level check has no certificate type or variant"),
    (changed(certificateVariant="ACADEMIC"), "a level check has no certificate type or variant"),
    (reordered, "the paper must hold the sections ['READING', 'LISTENING', 'SPEAKING'] in that order"),
    (lambda p: p["content"]["sections"].pop(), "the paper must hold the sections"),
    (missing_a_speaking_task, "the Speaking section needs one question each for ['PART_1', 'PART_2', 'PART_3']"),
]


@pytest.mark.parametrize("change, message", NOT_A_LEVEL_CHECK, ids=[m[:50] for _, m in NOT_A_LEVEL_CHECK])
def test_a_paper_that_is_not_a_level_check_is_refused_before_anything_is_created(backend, tmp_path, change, message):
    folder = make_set(tmp_path)
    paper = json.loads((folder / "paper.json").read_text(encoding="utf-8"))
    change(paper)
    (folder / "paper.json").write_text(json.dumps(paper), encoding="utf-8")

    with pytest.raises(SystemExit) as stop:
        run("--set-dir", str(folder))

    assert message in str(stop.value) and backend.log == []


def test_a_listening_part_without_a_recording_is_named(backend, tmp_path):
    folder = make_set(tmp_path, parts=3)

    with pytest.raises(SystemExit) as stop:
        run("--set-dir", str(folder))

    assert "no audio for part-4.mp3, part-5.mp3" in str(stop.value) and backend.log == []


# --- Shared with the IELTS loader ----------------------------------------------------------------------


def test_the_two_loaders_share_the_admin_api_calls_rather_than_copying_them():
    ielts = load_script("load_ielts_trial")

    for name in ("call", "upload_audio", "attach_audio", "multipart", "upload_direct", "TIMEOUT"):
        assert getattr(ielts, name) is getattr(admin_api, name), name
    assert loader.call is admin_api.call and loader.upload_audio is admin_api.upload_audio
    assert loader.attach_audio is admin_api.attach_audio and loader.listening_parts is admin_api.listening_parts


def test_the_loader_is_standard_library_only():
    source = (REPO / "scripts" / "load_level_check.py").read_text(encoding="utf-8")
    imports = {line.split()[1].split(".")[0] for line in source.splitlines() if line.startswith(("import ", "from "))}

    assert imports <= set(sys.stdlib_module_names) | {"admin_api"}
