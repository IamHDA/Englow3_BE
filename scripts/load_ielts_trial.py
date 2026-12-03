"""Load an IELTS Academic mock test, one paper with all four skills, into a running backend.

The paper file is already the whole mock test: Listening, Reading, Writing (Task 1 and Task 2, 60 minutes) and
Speaking (Part 1-3, 14 minutes) sections, a seven-day submission window, and a duration that is the sum of the four
section clocks. The sets written by data_pipeline/generators/generate_ielts_set.py are built in that shape by
ai_service/app/generation/ielts/build.py (the server's "generate with AI" uses the same builder), and the trial paper
src/test/resources/ielts/academic-trial-mock-test-1.json has it too. This script loads the paper as it is and attaches
the media. Everything goes in through the admin API, exactly as the editor would save it, and is sent for review: an
administrator then approves the paper on the admin screen. Nothing is published by this script.

Usage (standard library only):

    python scripts/load_ielts_trial.py --base-url https://api.example.com

It asks for the email and password of a STAFF or ADMIN account and signs in itself (the password is typed hidden and
is never stored or printed; --email skips the email question). Put SUPABASE_PUBLISHABLE_KEY, and SUPABASE_URL unless
SUPABASE_ISSUER_URI is already there, in the repository's .env and those are not asked either (see
scripts/admin_login.py). The account's role is checked before anything is created, and the sign-in is renewed
during a long run.

Listening audio: record it first with data_pipeline/generators/synthesize_ielts_trial_audio.py. When
the four part files are there, the paper is created as a draft, the files are uploaded and attached to
Parts 1-4, and only then is it sent for review. Without them the paper goes in silent.

The Writing Task 1 chart is uploaded through the same media route and attached as the image of the question set
that holds the TASK_1 question, which is where the learner's paper shows it.

--set-dir loads an AI-written set from data_pipeline/generators/generate_ielts_set.py instead of the trial paper:
its folder holds paper.json, task1-chart.png and audio/part-N.mp3.

--exam-id carries on with a paper an earlier run created but did not finish (it stopped before the
paper was sent for review): the media is attached to that draft instead of creating another copy.
A published paper cannot be edited, so adding audio to one already loaded means loading a new copy.

ENGLOW_TOKEN, the Supabase access token of a STAFF or ADMIN account, skips the sign-in when it is set. Run it once:
a second run creates a second copy.
"""

import argparse
import json
import sys
from pathlib import Path

# The admin API helpers the loaders share live beside this script (scripts/admin_api.py); the folder is put
# on the path so the module also loads when this file is imported from elsewhere, as the tests do.
HERE = str(Path(__file__).resolve().parent)
if HERE not in sys.path:
    sys.path.insert(0, HERE)
from admin_api import TIMEOUT, attach_audio, call, multipart, upload_audio, upload_direct  # noqa: E402,F401
from admin_login import add_login_arguments, admin_token  # noqa: E402

RESOURCES = Path(__file__).resolve().parent.parent / "src" / "test" / "resources" / "ielts"
PAPER = RESOURCES / "academic-trial-mock-test-1.json"
CHART = RESOURCES / "academic-trial-writing-task-1-chart.png"
AUDIO = Path(__file__).resolve().parent.parent / "data_pipeline" / "output" / "audio" / "ielts"
AUDIO_STEM = "academic-trial-paper-1-part-{}.mp3"

SECTIONS = ["LISTENING", "READING", "WRITING", "SPEAKING"]


def require_four_sections(paper):
    """Refuses a paper that is not the four-section mock test (an old Listening and Reading paper, say)."""
    types = [section["sectionType"] for section in paper["content"]["sections"]]
    if types != SECTIONS:
        raise ValueError(f"the paper must hold the sections {SECTIONS} in that order; it holds {types}")


def task1_question_set(paper):
    """The question set holding Writing Task 1's question: where the chart goes."""
    found = [question_set
             for section in paper["content"]["sections"] if section["sectionType"] == "WRITING"
             for part in section["parts"] for question_set in part["questionSets"]
             if any(question.get("taskType") == "TASK_1" for question in question_set["questions"])]
    if len(found) != 1:
        raise ValueError(f"the Writing section needs exactly one Task 1 question set, found {len(found)}")
    return found[0]


def attach_chart(paper, object_key):
    task1_question_set(paper)["imageObjectKey"] = object_key


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--base-url", required=True, help="backend root, e.g. https://api.example.com")
    parser.add_argument("--audio-dir", type=Path, default=AUDIO, help="where the part MP3s are")
    parser.add_argument("--set-dir", type=Path, help="an AI-written set folder to load instead of the trial")
    parser.add_argument("--exam-id", help="finish this draft from an earlier, interrupted run instead of creating one")
    parser.add_argument("--direct-upload", action="store_true",
                        help="put the audio straight into the bucket (S3_* in .env) when the backend is too slow")
    add_login_arguments(parser)
    args = parser.parse_args(argv)
    paper_file, chart_path, audio_dir, audio_stem = PAPER, CHART, args.audio_dir, AUDIO_STEM
    if args.set_dir:
        paper_file, chart_path = args.set_dir / "paper.json", args.set_dir / "task1-chart.png"
        audio_dir, audio_stem = args.set_dir / "audio", "part-{}.mp3"
    base = args.base_url.rstrip("/")

    paper = json.loads(paper_file.read_text(encoding="utf-8"))
    try:
        require_four_sections(paper)
        task1_question_set(paper)
    except ValueError as error:
        sys.exit(f"{paper_file}: {error}")
    if not chart_path.is_file():
        sys.exit(f"The Writing Task 1 chart {chart_path} does not exist.")
    listening = paper["content"]["sections"][0]
    audio = [audio_dir / audio_stem.format(n) for n in range(1, len(listening["parts"]) + 1)]
    missing = [path.name for path in audio if not path.is_file()]
    if missing:
        print(f"No audio for {', '.join(missing)}: the Listening section goes in silent.")

    token = admin_token(base, args)  # after the paper is checked: no password is asked for one that cannot be loaded
    if args.exam_id:
        exam = call(base, token, "GET", f"/api/admin/exams/{args.exam_id}/authoring", retries=3)
        print(f"Carrying on with draft {exam['id']}")
    else:
        exam = call(base, token, "POST", "/api/admin/exams/authoring", paper)
        print(f"Draft created: {exam['id']} (if this run stops, carry on with --exam-id {exam['id']})", flush=True)
    if not missing:
        keys = upload_audio(base, token, exam["id"], audio, direct=args.direct_upload)
        attach_audio(paper, keys)
        print(f"Audio uploaded for {len(audio)} Listening parts.")
    body, content_type = multipart("file", chart_path.name, "image/png", chart_path.read_bytes())
    uploaded = call(base, token, "POST", f"/api/admin/exams/{exam['id']}/media", body, content_type, retries=3)
    attach_chart(paper, uploaded["objectKey"])
    print("Task 1 chart uploaded.")
    exam = call(base, token, "PUT", f"/api/admin/exams/{exam['id']}/authoring", {**paper, "version": exam["version"]})
    print("Media attached to the paper.")
    call(base, token, "POST", f"/api/admin/exams/{exam['id']}/submit-for-review")
    print(f"Paper sent for review: {paper['metadata']['title']} ({exam['id']})")
    print("\nNext: approve the paper on the admin screen; it is then in the learner library.")
    if missing:
        print("Listening has no audio: record it with data_pipeline/generators/synthesize_ielts_trial_audio.py.")


if __name__ == "__main__":
    main()
