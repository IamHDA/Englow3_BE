"""The admin API calls the paper loaders share (load_ielts_trial.py, load_level_check.py). Standard library only.

Everything goes in through the admin API exactly as the admin editor would save it: a draft is created from a
paper file, media is uploaded for it, the paper is saved again with the media keys attached, and it is sent for
review. Nothing here publishes.

The token is the Supabase access token of a STAFF or ADMIN account: ENGLOW_TOKEN, or the one admin_login.py signs in
for from the terminal. call() takes the token itself or a function returning the current one, so that a long run keeps
sending a valid token after an hour.
"""

import json
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

TIMEOUT = 300  # seconds; uploading a part's audio to a small instance can take a while


def call(base, token, method, path, body=None, content_type="application/json", retries=0):
    """One request. Requests that are safe to repeat (reading, uploading a file) pass retries: a busy
    instance can time out, or answer 401 when it cannot fetch the keys to check the token in time.

    token is the access token, or a function returning it (AdminSession.token), asked for before every attempt so
    a signed-in session can renew it in the middle of a run."""
    data = None
    if body is not None:
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
    for attempt in range(retries + 1):
        request = urllib.request.Request(base + path, data=data, method=method)
        request.add_header("Authorization", "Bearer " + (token() if callable(token) else token))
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


def listening_parts(paper):
    """The parts of the paper's LISTENING section, whichever position it holds."""
    sections = [s for s in paper["content"]["sections"] if s["sectionType"] == "LISTENING"]
    if len(sections) != 1:
        raise ValueError(f"the paper needs exactly one LISTENING section, found {len(sections)}")
    return sections[0]["parts"]


def attach_audio(paper, object_keys):
    """Sets each Listening part's audio key; object_keys is in part order."""
    parts = listening_parts(paper)
    if len(object_keys) != len(parts):
        raise ValueError(f"{len(object_keys)} audio keys for {len(parts)} Listening parts")
    for part, object_key in zip(parts, object_keys, strict=True):
        part["audioObjectKey"] = object_key


def upload_audio(base, token, exam_id, paths, direct=False):
    """Uploads each MP3 for the draft and returns their object keys, in order. direct puts the files straight
    into the bucket (S3_* in .env) instead of through the backend, for an instance too slow to take them."""
    keys = []
    for path in paths:
        if direct:
            keys.append(upload_direct(exam_id, path))
            continue
        body, content_type = multipart("file", path.name, "audio/mpeg", path.read_bytes())
        uploaded = call(base, token, "POST", f"/api/admin/exams/{exam_id}/media", body, content_type, retries=3)
        keys.append(uploaded["objectKey"])
    return keys
