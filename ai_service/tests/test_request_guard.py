import asyncio

from fastapi.testclient import TestClient
from pydantic import SecretStr

from app.config import Settings
from app.main import create_app
from app.request_guard import InternalRequestGuard


def test_missing_key_is_rejected_before_malformed_json_and_multipart_are_parsed():
    app = create_app(Settings(_env_file=None, internal_api_key=SecretStr("key")))
    with TestClient(app) as client:
        for path, content_type in [
            ("/internal/v1/llm/generate", "application/json"),
            ("/internal/v1/speech/assess", "multipart/form-data; boundary=broken"),
        ]:
            response = client.post(
                path, content=b"malformed", headers={"content-type": content_type}
            )
            assert response.status_code == 401
            assert response.json()["code"] == "UNAUTHORIZED_SERVICE"


def run_guard(chunks, headers, expected_status):
    called = False
    read = 0
    replies = []

    async def downstream(scope, receive, send):
        nonlocal called
        called = True

    async def receive():
        nonlocal read
        read += 1
        return {"type": "http.request", "body": chunks.pop(0), "more_body": bool(chunks)}

    async def send(message):
        replies.append(message)

    guard = InternalRequestGuard(
        downstream, Settings(_env_file=None, internal_api_key=SecretStr("key"))
    )
    asyncio.run(
        guard(
            {"type": "http", "path": "/internal/v1/llm/generate", "headers": headers}, receive, send
        )
    )
    assert not called
    assert replies[0]["status"] == expected_status
    return read


def test_unauthenticated_upload_is_never_read():
    assert run_guard([b"body"], [], 401) == 0


def test_oversized_content_length_is_rejected_without_reading():
    assert (
        run_guard(
            [b"body"], [(b"x-internal-api-key", b"key"), (b"content-length", b"9000000")], 413
        )
        == 0
    )


def test_chunked_body_is_bounded_without_content_length():
    assert (
        run_guard(
            [b"a" * 1_100_000, b"b" * 1_100_000, b"unread"], [(b"x-internal-api-key", b"key")], 413
        )
        == 2
    )
