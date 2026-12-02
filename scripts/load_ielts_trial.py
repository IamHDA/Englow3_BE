"""Load an IELTS Academic mock test, one paper with all four skills, into a running backend.

The paper is the Listening and Reading sections of the trial paper (or of an AI-written set) with the
Writing and Speaking tasks of tasks.json merged in as two more sections: Writing Task 1 and Task 2 (60
minutes), Speaking Part 1-3 (14 minutes), each task one question the learner answers in writing or by
recording. The paper gets a seven-day submission window, and its duration is the sum of the four section
clocks. Everything goes in through the admin API, exactly as the editor would save it, and is sent for
review: an administrator then approves the paper on the admin screen. Nothing is published by this script.

Usage (standard library only):

    ENGLOW_TOKEN=<a staff or admin access token> python scripts/load_ielts_trial.py --base-url https://api.example.com

Listening audio: record it first with data_pipeline/generators/synthesize_ielts_trial_audio.py. When
the four part files are there, the paper is created as a draft, the files are uploaded and attached to
Parts 1-4, and only then is it sent for review. Without them the paper goes in silent.

The Writing Task 1 chart (the task's "chart" file) is uploaded through the same media route and attached as
the image of Task 1's question set, which is where the learner's paper shows it.

--set-dir loads an AI-written set from data_pipeline/generators/generate_ielts_set.py instead of the
trial paper: its folder holds paper.json, tasks.json, task1-chart.png and audio/part-N.mp3.

--exam-id carries on with a paper an earlier run created but did not finish (it stopped before the
paper was sent for review): the media is attached to that draft instead of creating another copy.
A published paper cannot be edited, so adding audio to one already loaded means loading a new copy.

The token is the Supabase access token of a STAFF or ADMIN account (for example copied from the
browser's network tab while signed in to the admin site). Run it once: a second run creates a second
copy.
"""

import argparse
import copy
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

RESOURCES = Path(__file__).resolve().parent.parent / "src" / "test" / "resources" / "ielts"
PAPER = RESOURCES / "academic-trial-paper-1.json"
TASKS = RESOURCES / "academic-trial-tasks.json"
AUDIO = Path(__file__).resolve().parent.parent / "data_pipeline" / "output" / "audio" / "ielts"
AUDIO_STEM = "academic-trial-paper-1-part-{}.mp3"
TIMEOUT = 300  # seconds; uploading a part's audio to a small instance can take a while

SUBMISSION_WINDOW_SECONDS = 7 * 24 * 3600
# The productive sections in paper order after Listening (1) and Reading (2): the blueprint wants Writing to run
# exactly 3600 s with one TASK_1 and one TASK_2, and Speaking 660-840 s with every part at least once.
# Each task is (task type, marks); a task's own time limit is replaced by the section clock.
PRODUCTIVE_SECTIONS = (
    {"sectionType": "WRITING", "questionType": "WRITTEN_RESPONSE", "timeLimitSeconds": 3600,
     "tasks": (("TASK_1", 10), ("TASK_2", 20))},
    {"sectionType": "SPEAKING", "questionType": "SPOKEN_RESPONSE", "timeLimitSeconds": 840,
     "tasks": (("PART_1", 10), ("PART_2", 10), ("PART_3", 10))},
)


def call(base, token, method, path, body=None, content_type="application/json", retries=0):
    """One request. Requests that are safe to repeat (reading, uploading a file) pass retries: a busy
    instance can time out, or answer 401 when it cannot fetch the keys to check the token in time."""
    data = None
    if body is not None:
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
    for attempt in range(retries + 1):
        request = urllib.request.Request(base + path, data=data, method=method)
        request.add_header("Authorization", "Bearer " + token)
        if data is not None:
            request.add_header("Content-Type", content_type)
        try:
            with urllib.request.urlopen(request, timeout=TIMEOUT) as response:
                text = response.read().decode()
                return json.loads(text) if text else None
        except urllib.error.HTTPError as error:
            detail = error.read().decode()[:500]
            if error.code in (401, 502, 503, 504) and attempt < retries:
                print(f"{method} {path} answered {error.code}; trying again", flush=True)
                time.sleep(20)
                continue
            sys.exit(f"{method} {path} failed with {error.code}: {detail}")
        except (TimeoutError, urllib.error.URLError) as error:
            if attempt < retries:
                print(f"{method} {path} did not answer ({error}); trying again", flush=True)
                time.sleep(20)
                continue
            sys.exit(f"{method} {path} did not answer: {error}")


def upload_direct(exam_id, path, bucket="exams"):
    """What POST /media does (it only stores the file), straight to the bucket: the same key layout."""
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "data_pipeline" / "generators"))
    from record_toeic_listening import s3_client

    key = f"{exam_id}/audios/{uuid.uuid4()}.mp3"
    s3_client().upload_file(str(path), bucket, key, ExtraArgs={"ContentType": "audio/mpeg"})
    return key


def multipart(field, filename, content_type, payload):
    boundary = uuid.uuid4().hex
    head = (f"--{boundary}\r\nContent-Disposition: form-data; name=\"{field}\"; filename=\"{filename}\"\r\n"
            f"Content-Type: {content_type}\r\n\r\n").encode()
    return head + payload + f"\r\n--{boundary}--\r\n".encode(), f"multipart/form-data; boundary={boundary}"


def chart_file(tasks):
    """The file name of the Writing Task 1 chart, or None when the set has no chart."""
    return next((task.get("chart") for task in tasks if task.get("taskType") == "TASK_1"), None)


def _response_section(spec, tasks, order_no, first_question_no, image_keys):
    by_type = {}
    for task in tasks:
        by_type.setdefault(task.get("taskType"), []).append(task)
    parts = []
    question_no = first_question_no
    for part_no, (task_type, marks) in enumerate(spec["tasks"], 1):
        found = by_type.get(task_type, [])
        if len(found) != 1:
            raise ValueError(f"tasks.json needs exactly one {task_type} task, found {len(found)}")
        task = found[0]
        question = {
            "questionType": spec["questionType"],
            "content": task["instructions"],
            "difficultyLevel": "MEDIUM",
            "skillType": spec["sectionType"],
            "maxRawScore": marks,
            "explanation": None,
            "options": [],
            "acceptedAnswers": [],
            "matchingLabels": [],
            "rubricNotes": task.get("rubricNotes"),
            "sampleAnswer": task.get("sampleAnswer"),
            "taskType": task_type,
            "orderNo": question_no,
        }
        if spec["sectionType"] == "WRITING" and task.get("minimumWords"):
            question["minimumWords"] = task["minimumWords"]
        question_set = {"title": None, "instruction": None, "content": None, "orderNo": 1,
                        "questions": [question], "setOptions": []}
        chart = task.get("chart")
        if chart and image_keys and chart in image_keys:
            question_set["imageObjectKey"] = image_keys[chart]
        parts.append({"orderNo": part_no, "title": task["title"][:200], "instruction": None, "content": None,
                      "questionSets": [question_set]})
        question_no += 1
    return {"sectionType": spec["sectionType"], "scoredByCriteria": True,
            "timeLimitSeconds": spec["timeLimitSeconds"], "orderNo": order_no,
            "maxRawScore": sum(marks for _, marks in spec["tasks"]), "parts": parts}


def merge_tasks(paper, tasks, image_keys=None):
    """The authoring payload of the four-skill mock test: the paper's Listening and Reading sections plus a
    Writing and a Speaking section built from tasks.json. Pure: neither argument is changed.

    image_keys maps a task's chart file name to the object key its upload returned; the Task 1 question set
    carries it as imageObjectKey. The metadata is made to match: the duration is the sum of the four section
    clocks, the maximum score the sum of the section maxima, the paper has a seven-day submission window, and
    the title and description stop calling it a Listening and Reading paper.
    """
    payload = copy.deepcopy(paper)
    sections = payload["content"]["sections"]
    types = [section["sectionType"] for section in sections]
    if types != ["LISTENING", "READING"]:
        raise ValueError(f"the paper must hold exactly Listening and Reading, in that order; it holds {types}")
    for order_no, section in enumerate(sections, 1):
        section["orderNo"] = order_no
    next_question = 1 + max(question["orderNo"] for section in sections for part in section["parts"]
                            for question_set in part["questionSets"] for question in question_set["questions"])
    for spec in PRODUCTIVE_SECTIONS:
        section = _response_section(spec, tasks, len(sections) + 1, next_question, image_keys)
        next_question += sum(len(part["questionSets"][0]["questions"]) for part in section["parts"])
        sections.append(section)
    metadata = payload["metadata"]
    metadata["durationSeconds"] = sum(section["timeLimitSeconds"] for section in sections)
    metadata["maxRawScore"] = sum(section["maxRawScore"] for section in sections)
    metadata["submissionWindowSeconds"] = SUBMISSION_WINDOW_SECONDS
    metadata["title"] = re.sub(r"\s*-\s*Listening and Reading\s*$", "", metadata["title"], flags=re.I)
    metadata["description"] = re.sub(r"Listening and Reading (practice )?paper", "four-skill mock test",
                                     metadata["description"], flags=re.I)
    return payload


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--base-url", required=True, help="backend root, e.g. https://api.example.com")
    parser.add_argument("--audio-dir", type=Path, default=AUDIO, help="where the part MP3s are")
    parser.add_argument("--set-dir", type=Path, help="an AI-written set folder to load instead of the trial")
    parser.add_argument("--exam-id", help="finish this draft from an earlier, interrupted run instead of creating one")
    parser.add_argument("--direct-upload", action="store_true",
                        help="put the audio straight into the bucket (S3_* in .env) when the backend is too slow")
    args = parser.parse_args()
    paper_file, tasks_file, assets, audio_dir, audio_stem = PAPER, TASKS, RESOURCES, args.audio_dir, AUDIO_STEM
    if args.set_dir:
        paper_file, tasks_file, assets = args.set_dir / "paper.json", args.set_dir / "tasks.json", args.set_dir
        audio_dir, audio_stem = args.set_dir / "audio", "part-{}.mp3"
    token = os.environ.get("ENGLOW_TOKEN")
    if not token:
        sys.exit("Set ENGLOW_TOKEN to a STAFF or ADMIN access token.")
    base = args.base_url.rstrip("/")

    paper = json.loads(paper_file.read_text(encoding="utf-8"))
    tasks = json.loads(tasks_file.read_text(encoding="utf-8"))
    try:
        payload = merge_tasks(paper, tasks)
    except ValueError as error:
        sys.exit(f"{paper_file.parent.name}: {error}")
    chart = chart_file(tasks)
    if chart and not (assets / chart).is_file():
        sys.exit(f"Writing Task 1 names the chart {chart}, which is not in {assets}.")
    listening = paper["content"]["sections"][0]
    audio = [audio_dir / audio_stem.format(n) for n in range(1, len(listening["parts"]) + 1)]
    missing = [path.name for path in audio if not path.is_file()]
    if missing:
        print(f"No audio for {', '.join(missing)}: the Listening section goes in silent.")

    if args.exam_id:
        exam = call(base, token, "GET", f"/api/admin/exams/{args.exam_id}/authoring", retries=3)
        print(f"Carrying on with draft {exam['id']}")
    else:
        exam = call(base, token, "POST", "/api/admin/exams/authoring", payload)
        print(f"Draft created: {exam['id']} (if this run stops, carry on with --exam-id {exam['id']})", flush=True)
    if not missing:
        for part, path in zip(listening["parts"], audio):
            body, content_type = multipart("file", path.name, "audio/mpeg", path.read_bytes())
            if args.direct_upload:
                part["audioObjectKey"] = upload_direct(exam["id"], path)
                continue
            uploaded = call(base, token, "POST", f"/api/admin/exams/{exam['id']}/media", body, content_type,
                            retries=3)
            part["audioObjectKey"] = uploaded["objectKey"]
        print(f"Audio uploaded for {len(audio)} Listening parts.")
    image_keys = {}
    if chart:
        body, content_type = multipart("file", chart, "image/png", (assets / chart).read_bytes())
        uploaded = call(base, token, "POST", f"/api/admin/exams/{exam['id']}/media", body, content_type, retries=3)
        image_keys[chart] = uploaded["objectKey"]
        print("Task 1 chart uploaded.")
    if not missing or image_keys:
        # paper now carries the audio keys, so the merge puts the chart key on the same tree
        exam = call(base, token, "PUT", f"/api/admin/exams/{exam['id']}/authoring",
                    {**merge_tasks(paper, tasks, image_keys), "version": exam["version"]})
        print("Media attached to the paper.")
    call(base, token, "POST", f"/api/admin/exams/{exam['id']}/submit-for-review")
    print(f"Paper sent for review: {payload['metadata']['title']} ({exam['id']})")
    print("\nNext: approve the paper on the admin screen; it is then in the learner library.")
    if missing:
        print("Listening has no audio: record it with data_pipeline/generators/synthesize_ielts_trial_audio.py.")


if __name__ == "__main__":
    main()
