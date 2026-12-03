"""Load AI-written LEVEL_CHECK papers, the roadmap's level test, into a running backend as drafts sent for review.

A paper is the folder data_pipeline/generators/generate_level_check_set.py wrote: paper.json (an exam of type
LEVEL_CHECK with no certificate: Reading, Listening and Speaking sections, a one-day submission window) and
audio/part-N.mp3, one recording for each Listening part. For each folder this script

    1. creates the draft from paper.json, exactly as the admin editor would save it;
    2. uploads the recordings and attaches each to its Listening part (the audio of part N goes on part N);
    3. saves the paper again with the audio attached, and sends it for review.

An administrator then reads and approves it on the admin screen, which is what publishes it: this script never
publishes. A level check goes to learners as soon as it is published (the roadmap hands each learner a
published paper they have not sat), so read every question and listen to every recording first.

Usage (standard library only):

    python scripts/load_level_check.py --base-url https://api.example.com \\
        --set-dir data_pipeline/output/level_check/<set> [<set> ...]

It asks for the email and password of a STAFF or ADMIN account and signs in itself (the password is typed hidden and
is never stored or printed; --email skips the email question). Put SUPABASE_PUBLISHABLE_KEY, and SUPABASE_URL unless
SUPABASE_ISSUER_URI is already there, in the repository's .env and those are not asked either (see
scripts/admin_login.py). The account's role is checked before anything is created, and the sign-in is renewed
during a long run.

--set-dir takes one or several folders; they are checked first (nothing is created if one is not a valid level
check or lacks audio), then loaded one after another. A folder that fails does not stop the others; the run
reports it at the end and exits with an error.

--exam-id carries on with a draft an earlier run created but did not finish (it stopped before the paper was sent
for review): the audio is attached to that draft instead of creating another copy. It takes exactly one --set-dir.
A paper sent for review cannot be edited, so audio added later means loading a new copy.

ENGLOW_TOKEN, the Supabase access token of a STAFF or ADMIN account, skips the sign-in when it is set. Run it once
per paper: a second run creates a second copy.

The shared admin API calls are in scripts/admin_api.py and the terminal sign-in in scripts/admin_login.py
(load_ielts_trial.py uses both).
"""

import argparse
import json
import sys
from pathlib import Path

HERE = str(Path(__file__).resolve().parent)
if HERE not in sys.path:
    sys.path.insert(0, HERE)
from admin_api import attach_audio, call, listening_parts, upload_audio  # noqa: E402
from admin_login import add_login_arguments, admin_token  # noqa: E402

SECTIONS = ["READING", "LISTENING", "SPEAKING"]
SPEAKING_TASKS = ["PART_1", "PART_2", "PART_3"]
AUDIO_STEM = "part-{}.mp3"


def require_level_check(paper):
    """Refuses a paper that is not a level check: wrong type, a certificate, other sections, no speaking tasks."""
    metadata = paper["metadata"]
    if metadata.get("examType") != "LEVEL_CHECK":
        raise ValueError(f"examType must be LEVEL_CHECK; it is {metadata.get('examType')!r}")
    if metadata.get("certificateType") is not None or metadata.get("certificateVariant") is not None:
        raise ValueError("a level check has no certificate type or variant")
    types = [section["sectionType"] for section in paper["content"]["sections"]]
    if types != SECTIONS:
        raise ValueError(f"the paper must hold the sections {SECTIONS} in that order; it holds {types}")
    speaking = paper["content"]["sections"][2]
    tasks = [q.get("taskType") for part in speaking["parts"] for qs in part["questionSets"] for q in qs["questions"]]
    if tasks != SPEAKING_TASKS:
        raise ValueError(f"the Speaking section needs one question each for {SPEAKING_TASKS}; it has {tasks}")
    if not listening_parts(paper):
        raise ValueError("the Listening section has no part")


def audio_files(set_dir, paper):
    """The recording of each Listening part, in part order: audio/part-1.mp3 for the first part, and so on."""
    count = len(listening_parts(paper))
    return [set_dir / "audio" / AUDIO_STEM.format(n) for n in range(1, count + 1)]


def read_set(set_dir):
    """paper.json and its audio files, checked; ValueError says what is wrong."""
    paper_file = set_dir / "paper.json"
    if not paper_file.is_file():
        raise ValueError(f"{paper_file} does not exist")
    paper = json.loads(paper_file.read_text(encoding="utf-8"))
    require_level_check(paper)
    audio = audio_files(set_dir, paper)
    missing = [path.name for path in audio if not path.is_file()]
    if missing:
        raise ValueError(
            f"no audio for {', '.join(missing)} in {set_dir / 'audio'}: record it with "
            f"generate_level_check_set.py --record or synthesize_ielts_trial_audio.py --set-dir {set_dir}")
    return paper, audio


def load_set(base, token, paper, audio, exam_id=None, direct=False, state=None):
    """One paper: draft (or the draft carried on with) -> audio uploaded and attached -> sent for review.
    token is the access token or a function returning it (see admin_api.call).
    state["exam_id"] is set as soon as there is a draft, so a caller that sees the run stop can resume it."""
    state = {} if state is None else state
    if exam_id:
        exam = call(base, token, "GET", f"/api/admin/exams/{exam_id}/authoring", retries=3)
        print(f"Carrying on with draft {exam['id']}", flush=True)
    else:
        exam = call(base, token, "POST", "/api/admin/exams/authoring", paper)
        print(f"Draft created: {exam['id']} (if this run stops, carry on with --exam-id {exam['id']})", flush=True)
    state["exam_id"] = exam["id"]
    keys = upload_audio(base, token, exam["id"], audio, direct=direct)
    attach_audio(paper, keys)
    print(f"Audio uploaded for {len(audio)} Listening parts.", flush=True)
    exam = call(base, token, "PUT", f"/api/admin/exams/{exam['id']}/authoring", {**paper, "version": exam["version"]})
    print("Audio attached to the paper.", flush=True)
    call(base, token, "POST", f"/api/admin/exams/{exam['id']}/submit-for-review")
    print(f"Paper sent for review: {paper['metadata']['title']} ({exam['id']})", flush=True)
    return exam


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--base-url", required=True, help="backend root, e.g. https://api.example.com")
    parser.add_argument("--set-dir", type=Path, nargs="+", action="extend", required=True,
                        help="a folder written by generate_level_check_set.py; one or several")
    parser.add_argument("--exam-id", help="finish this draft from an earlier, interrupted run (one --set-dir)")
    parser.add_argument("--direct-upload", action="store_true",
                        help="put the audio straight into the bucket (S3_* in .env) when the backend is too slow")
    add_login_arguments(parser)
    args = parser.parse_args(argv)
    if args.exam_id and len(args.set_dir) != 1:
        parser.error("--exam-id carries on with one draft, so it takes exactly one --set-dir")
    base = args.base_url.rstrip("/")

    papers = []
    for set_dir in args.set_dir:  # all of them are checked before anything is created
        try:
            papers.append((set_dir, *read_set(set_dir)))
        except ValueError as error:
            sys.exit(f"{set_dir}: {error}")
    token = admin_token(base, args)  # after the folders: no password is asked for papers that cannot be loaded

    sent, failed = [], []
    for set_dir, paper, audio in papers:
        print(f"\n== {set_dir}", flush=True)
        state = {}
        try:
            exam = load_set(base, token, paper, audio, args.exam_id, args.direct_upload, state)
        except SystemExit as stop:  # a failed call (admin_api.call exits with the reason)
            failed.append((set_dir, state.get("exam_id"), stop.code))
            continue
        sent.append((set_dir, exam["id"]))

    print(f"\n{len(sent)} of {len(papers)} paper(s) sent for review.")
    for set_dir, exam_id in sent:
        print(f"  {exam_id}  {set_dir}")
    for set_dir, exam_id, reason in failed:
        hint = f" Carry on with --exam-id {exam_id}." if exam_id else ""
        print(f"  FAILED {set_dir}: {reason}{hint}", file=sys.stderr)
    if sent:
        print("\nNext: read each paper and listen to its audio on the admin screen, then approve it; "
              "approving publishes it to learners.")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
