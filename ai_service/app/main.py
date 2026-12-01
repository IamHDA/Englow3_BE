import asyncio
import json
import logging
import time
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from typing import Annotated

import httpx
from fastapi import Depends, FastAPI, File, Form, Request, UploadFile
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, StreamingResponse

from app.config import Settings, get_settings
from app.errors import ServiceError
from app.generation.routes import router as generation_router
from app.providers.embeddings import OpenAiCompatibleEmbeddingProvider
from app.providers.generation import EdgeSpeechSynthesizer, GenerationProvider
from app.providers.llm import OpenAiCompatibleProvider
from app.providers.speech import AzureSpeechProvider
from app.providers.whisper import WhisperSpeechProvider
from app.request_guard import InternalRequestGuard
from app.schemas import (
    EmbeddingRequest,
    EmbeddingResponse,
    ErrorResponse,
    LlmGenerateRequest,
    LlmGenerateResponse,
    SpeechAssessmentResponse,
)
from app.security import require_internal_api_key

logger = logging.getLogger(__name__)


def create_app(settings: Settings | None = None) -> FastAPI:
    configured = settings or get_settings()

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        timeout = httpx.Timeout(
            configured.read_timeout_seconds,
            connect=configured.connect_timeout_seconds,
        )
        speech_timeout = httpx.Timeout(
            configured.speech_timeout_seconds, connect=configured.connect_timeout_seconds
        )
        generation_timeout = httpx.Timeout(
            configured.generation_timeout_seconds, connect=configured.connect_timeout_seconds
        )
        async with (
            httpx.AsyncClient(timeout=timeout) as client,
            httpx.AsyncClient(timeout=speech_timeout) as speech_client,
            httpx.AsyncClient(timeout=generation_timeout) as generation_client,
        ):
            app.state.generation_provider = GenerationProvider(generation_client, configured)
            app.state.speech_synthesizer = EdgeSpeechSynthesizer()
            app.state.llm_provider = OpenAiCompatibleProvider(client, configured)
            app.state.embedding_provider = OpenAiCompatibleEmbeddingProvider(client, configured)
            app.state.speech_provider = (
                WhisperSpeechProvider(speech_client, configured)
                if configured.speech_provider == "whisper"
                else AzureSpeechProvider(speech_client, configured)
            )
            yield

    app = FastAPI(
        title="Englow AI Service",
        version="1.0.0",
        docs_url=None if configured.environment == "production" else "/docs",
        # The schema behind /docs: hidden with it, or production still lists every internal route.
        openapi_url=None if configured.environment == "production" else "/openapi.json",
        redoc_url=None,
        lifespan=lifespan,
    )
    app.dependency_overrides[get_settings] = lambda: configured
    app.add_middleware(InternalRequestGuard, settings=configured)

    @app.middleware("http")
    async def request_timing(request: Request, call_next):
        start = time.monotonic()
        response = await call_next(request)
        duration = (time.monotonic() - start) * 1000
        response.headers["Server-Timing"] = f"ai;dur={duration:.1f}"
        logger.info(
            "AI request path=%s status=%s duration_ms=%.1f",
            request.url.path,
            response.status_code,
            duration,
        )
        return response

    @app.exception_handler(ServiceError)
    async def service_error_handler(_: Request, exc: ServiceError) -> JSONResponse:
        return JSONResponse(
            status_code=exc.status_code,
            headers={"Retry-After": str(exc.retry_after_seconds)}
            if exc.retry_after_seconds
            else None,
            content={
                "code": exc.code,
                "message": exc.message,
                "retryable": exc.retryable,
            },
        )

    @app.exception_handler(RequestValidationError)
    async def validation_error_handler(_: Request, __: RequestValidationError) -> JSONResponse:
        return JSONResponse(
            status_code=422,
            content={
                "code": "REQUEST_VALIDATION_FAILED",
                "message": "Request validation failed",
                "retryable": False,
            },
        )

    @app.exception_handler(Exception)
    async def unexpected_error_handler(_: Request, exc: Exception) -> JSONResponse:
        logger.exception("Unhandled AI service error", exc_info=exc)
        return JSONResponse(
            status_code=500,
            content={
                "code": "AI_SERVICE_INTERNAL_ERROR",
                "message": "The AI service could not complete the request",
                "retryable": True,
            },
        )

    @app.get("/health/live", include_in_schema=False)
    async def live() -> dict[str, str]:
        return {"status": "up"}

    @app.get("/version", include_in_schema=False)
    async def version() -> dict[str, str]:
        return {"release": configured.release_sha}

    @app.get("/health/ready", include_in_schema=False)
    async def ready() -> JSONResponse:
        checks = _readiness(configured)
        is_ready = all(checks.values())
        return JSONResponse(
            status_code=200 if is_ready else 503,
            content={"status": "up" if is_ready else "down", "checks": checks},
        )

    internal = [Depends(require_internal_api_key)]
    app.include_router(generation_router, dependencies=internal)

    @app.post(
        "/internal/v1/llm/generate",
        response_model=LlmGenerateResponse,
        responses={401: {"model": ErrorResponse}, 502: {"model": ErrorResponse}},
        dependencies=internal,
    )
    async def generate(request: Request, body: LlmGenerateRequest) -> LlmGenerateResponse:
        try:
            async with asyncio.timeout(configured.read_timeout_seconds):
                return await request.app.state.llm_provider.generate(body)
        except TimeoutError as exc:
            raise ServiceError("AI_PROVIDER_TIMEOUT", "Generation timed out", 504, True) from exc

    @app.post("/internal/v1/llm/stream", dependencies=internal)
    async def stream_generation(request: Request, body: LlmGenerateRequest) -> StreamingResponse:
        async def events():
            try:
                async with asyncio.timeout(configured.read_timeout_seconds):
                    async for event in request.app.state.llm_provider.stream(body):
                        yield "data: " + json.dumps(event, ensure_ascii=False) + "\n\n"
            except TimeoutError:
                yield 'data: {"error":{"code":"AI_PROVIDER_TIMEOUT","retryable":true}}\n\n'
            except ServiceError as exc:
                yield (
                    "data: "
                    + json.dumps(
                        {
                            "error": {
                                "code": exc.code,
                                "retryable": exc.retryable,
                                "retry_after_seconds": exc.retry_after_seconds,
                            }
                        }
                    )
                    + "\n\n"
                )

        return StreamingResponse(
            events(),
            media_type="text/event-stream",
            headers={"Cache-Control": "no-cache, no-transform", "X-Accel-Buffering": "no"},
        )

    @app.post(
        "/internal/v1/embeddings",
        response_model=EmbeddingResponse,
        responses={401: {"model": ErrorResponse}, 502: {"model": ErrorResponse}},
        dependencies=internal,
    )
    async def embed(request: Request, body: EmbeddingRequest) -> EmbeddingResponse:
        try:
            async with asyncio.timeout(configured.read_timeout_seconds):
                return await request.app.state.embedding_provider.embed(body)
        except TimeoutError as exc:
            raise ServiceError("AI_PROVIDER_TIMEOUT", "Embedding timed out", 504, True) from exc

    @app.post(
        "/internal/v1/speech/assess",
        response_model=SpeechAssessmentResponse,
        responses={401: {"model": ErrorResponse}, 502: {"model": ErrorResponse}},
        dependencies=internal,
    )
    async def assess_speech(
        request: Request,
        audio: Annotated[UploadFile, File()],
        locale: Annotated[
            str,
            Form(min_length=2, max_length=20, pattern=r"^[A-Za-z]{2,3}-[A-Za-z]{2,4}$"),
        ] = "en-US",
        reference_text: Annotated[str | None, Form(max_length=20_000)] = None,
    ) -> SpeechAssessmentResponse:
        content_type = audio.content_type or "application/octet-stream"
        if content_type not in {"audio/wav", "audio/x-wav", "audio/ogg"}:
            raise ServiceError(
                code="UNSUPPORTED_AUDIO_TYPE",
                message="Only WAV PCM and OGG Opus audio are accepted",
                status_code=415,
            )
        payload = await audio.read(configured.max_audio_bytes + 1)
        if not payload:
            raise ServiceError("EMPTY_AUDIO", "Audio is empty", 422)
        if len(payload) > configured.max_audio_bytes:
            raise ServiceError("AUDIO_TOO_LARGE", "Audio exceeds the configured size limit", 413)
        try:
            async with asyncio.timeout(configured.speech_timeout_seconds):
                return await request.app.state.speech_provider.assess(
                    payload, content_type, locale, reference_text
                )
        except TimeoutError as exc:
            raise ServiceError("SPEECH_TIMEOUT", "Speech assessment timed out", 504, True) from exc

    return app


def _readiness(settings: Settings) -> dict[str, bool]:
    internal_auth = bool(settings.internal_api_key.get_secret_value())
    llm = not settings.llm_enabled or bool(settings.llm_api_key.get_secret_value())
    speech_key = (
        settings.whisper_api_key.get_secret_value() or settings.llm_api_key.get_secret_value()
        if settings.speech_provider == "whisper"
        else settings.azure_speech_api_key.get_secret_value()
    )
    speech = not settings.speech_enabled or bool(speech_key)
    embedding = not settings.embedding_enabled or bool(
        settings.embedding_api_key.get_secret_value()
    )
    generation = not settings.generation_enabled or bool(
        settings.generation_api_key.get_secret_value() and settings.generation_model
    )
    return {
        "internal_auth": internal_auth,
        "llm": llm,
        "embedding": embedding,
        "speech": speech,
        "generation": generation,
    }


app = create_app()
