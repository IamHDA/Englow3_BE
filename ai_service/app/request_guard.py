"""Authenticate and bound bodies before FastAPI parses JSON or multipart uploads."""

import asyncio
from collections import deque

from starlette.datastructures import Headers
from starlette.responses import JSONResponse
from starlette.types import ASGIApp, Message, Receive, Scope, Send

from app.config import Settings
from app.errors import ServiceError
from app.security import check_internal_api_key


class InternalRequestGuard:
    def __init__(self, app: ASGIApp, settings: Settings):
        self.app = app
        self.settings = settings

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http" or not scope["path"].startswith("/internal/"):
            await self.app(scope, receive, send)
            return
        headers = Headers(scope=scope)
        try:
            check_internal_api_key(self.settings, headers.get("x-internal-api-key"))
        except ServiceError as exc:
            await JSONResponse(
                {"code": exc.code, "message": exc.message, "retryable": exc.retryable},
                status_code=exc.status_code,
            )(scope, receive, send)
            return

        audio = scope["path"] == "/internal/v1/speech/assess"
        # Multipart overhead includes the reference text (up to 20k Unicode characters).
        limit = self.settings.max_audio_bytes + 131_072 if audio else 2_097_152
        failure = {
            "code": "REQUEST_TOO_LARGE",
            "message": "Request exceeds the size limit",
            "retryable": False,
        }
        declared = headers.get("content-length")
        if declared is not None and (not declared.isascii() or not declared.isdecimal()):
            await JSONResponse(
                {
                    "code": "REQUEST_VALIDATION_FAILED",
                    "message": "Invalid content length",
                    "retryable": False,
                },
                status_code=400,
            )(scope, receive, send)
            return
        # Avoid converting arbitrarily long decimal strings into Python integers.
        if declared is not None and (len(declared) > 16 or int(declared) > limit):
            await JSONResponse(failure, status_code=413)(scope, receive, send)
            return
        messages: deque[Message] = deque()
        size = 0
        try:
            async with asyncio.timeout(30):
                while True:
                    message = await receive()
                    if message["type"] == "http.disconnect":
                        return
                    size += len(message.get("body", b""))
                    if size > limit:
                        await JSONResponse(failure, status_code=413)(scope, receive, send)
                        return
                    messages.append(message)
                    if not message.get("more_body", False):
                        break
        except TimeoutError:
            await JSONResponse(
                {"code": "REQUEST_TIMEOUT", "message": "Request body timed out", "retryable": True},
                status_code=408,
            )(scope, receive, send)
            return

        async def replay() -> Message:
            if messages:
                return messages.popleft()
            return await receive()

        await self.app(scope, replay, send)
