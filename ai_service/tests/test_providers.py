import asyncio
import base64
import io
import json
import wave

import httpx
import pytest
from pydantic import SecretStr

from app.config import Settings
from app.errors import ProviderError
from app.providers.embeddings import OpenAiCompatibleEmbeddingProvider
from app.providers.llm import OpenAiCompatibleProvider
from app.providers.speech import AzureSpeechProvider
from app.schemas import EmbeddingRequest, LlmGenerateRequest


def wav_audio() -> bytes:
    output = io.BytesIO()
    with wave.open(output, "wb") as audio:
        audio.setnchannels(1)
        audio.setsampwidth(2)
        audio.setframerate(16000)
        audio.writeframes(bytes(32000))
    return output.getvalue()


def configured(**overrides) -> Settings:
    values = {
        "llm_enabled": True,
        "llm_base_url": "https://llm.example/v1",
        "llm_api_key": SecretStr("llm-secret"),
        "embedding_enabled": True,
        "embedding_base_url": "https://embedding.example/v1",
        "embedding_api_key": SecretStr("embedding-secret"),
        "speech_enabled": True,
        "azure_speech_base_url": "https://speech.example",
        "azure_speech_api_key": SecretStr("speech-secret"),
    }
    values.update(overrides)
    return Settings(_env_file=None, **values)


def llm_request() -> LlmGenerateRequest:
    return LlmGenerateRequest(
        model="test-model",
        system_prompt="system",
        user_prompt="user",
        temperature=0.2,
        max_output_tokens=100,
        json_output=True,
    )


def test_llm_provider_normalizes_openai_compatible_response():
    async def run():
        def handler(request: httpx.Request) -> httpx.Response:
            assert request.url == "https://llm.example/v1/chat/completions"
            assert request.headers["Authorization"] == "Bearer llm-secret"
            payload = json.loads(request.content)
            assert payload["response_format"] == {"type": "json_object"}
            assert payload["max_tokens"] == 100
            return httpx.Response(
                200,
                json={
                    "model": "resolved-model",
                    "choices": [{"message": {"content": "answer"}}],
                    "usage": {"prompt_tokens": 12, "completion_tokens": 4},
                },
            )

        async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
            return await OpenAiCompatibleProvider(client, configured()).generate(llm_request())

    result = asyncio.run(run())
    assert result.content == "answer"
    assert result.model == "resolved-model"
    assert result.input_tokens == 12
    assert result.output_tokens == 4


def sent_body(base_url: str, model: str, streaming: bool = False, **changes) -> dict:
    sent = []

    def handler(request: httpx.Request) -> httpx.Response:
        sent.append(json.loads(request.content))
        if streaming:
            frame = {"choices": [{"delta": {"content": "answer"}}]}
            return httpx.Response(200, text=f"data: {json.dumps(frame)}\n\ndata: [DONE]\n\n")
        return httpx.Response(200, json={"choices": [{"message": {"content": "answer"}}]})

    async def run():
        request = llm_request().model_copy(update={"model": model, **changes})
        async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
            provider = OpenAiCompatibleProvider(client, configured(llm_base_url=base_url))
            if streaming:
                async for _ in provider.stream(request):
                    pass
            else:
                await provider.generate(request)

    asyncio.run(run())
    return sent[0]


OPENAI = "https://api.openai.com/v1"
GROQ = "https://api.groq.com/openai/v1"


@pytest.mark.parametrize("streaming", [False, True])
@pytest.mark.parametrize(
    "model", ["gpt-5", "gpt-5-mini", "gpt-5.4", "gpt-6.1-sol", "o3", "o4-mini"]
)
def test_openai_reasoning_models_default_to_low_effort_without_a_temperature(model, streaming):
    body = sent_body(OPENAI, model, streaming)

    assert body["reasoning_effort"] == "low"
    assert body["max_completion_tokens"] == 100
    assert "max_tokens" not in body
    assert "temperature" not in body


@pytest.mark.parametrize("model", ["openai/gpt-oss-20b", "openai/gpt-oss-120b"])
def test_groq_reasoning_models_default_to_low_effort_and_keep_the_temperature(model):
    body = sent_body(GROQ, model)

    assert body["reasoning_effort"] == "low"
    assert body["max_completion_tokens"] == 100
    assert body["temperature"] == 0.2


def test_a_requested_effort_overrides_the_default():
    assert sent_body(OPENAI, "gpt-5", reasoning_effort="high")["reasoning_effort"] == "high"


@pytest.mark.parametrize(
    ("base_url", "model"),
    [
        (OPENAI, "gpt-4.1"),
        (OPENAI, "gpt-4o"),
        (OPENAI, "gpt-5-chat-latest"),
        (OPENAI, "o1-mini"),
        (GROQ, "llama-3.3-70b-versatile"),
        ("https://llm.example/v1", "gpt-5"),
    ],
)
def test_other_models_keep_the_plain_request_shape(base_url, model):
    body = sent_body(base_url, model)

    assert "reasoning_effort" not in body
    assert "max_completion_tokens" not in body
    assert body["max_tokens"] == 100
    assert body["temperature"] == 0.2


def test_a_full_length_essay_fits_the_grading_request():
    # Writing answers are capped at 30000 characters on web, mobile and the backend. Grading
    # sends the essay inside user_prompt; the 20000 cap on ChatTurn.content is for tutor
    # messages and must not end up guarding essays.
    essay = "word " * 6_000
    evidence = json.dumps({"task": {"prompt": "Describe the chart."}, "response": essay})

    request = LlmGenerateRequest(
        model="m", system_prompt="grade", user_prompt=evidence, json_output=True
    )

    assert len(essay) == 30_000
    assert json.loads(request.user_prompt)["response"] == essay


def test_embedding_provider_enforces_configured_dimensions():
    async def run():
        def handler(request: httpx.Request) -> httpx.Response:
            assert request.url == "https://embedding.example/v1/embeddings"
            assert request.headers["Authorization"] == "Bearer embedding-secret"
            body = json.loads(request.content)
            assert body["dimensions"] == 1024
            return httpx.Response(
                200,
                json={
                    "model": "resolved-embedding-model",
                    "data": [{"embedding": [0.125] * 1024}],
                    "usage": {"prompt_tokens": 3},
                },
            )

        async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
            provider = OpenAiCompatibleEmbeddingProvider(client, configured())
            return await provider.embed(EmbeddingRequest(text="present perfect"))

    result = asyncio.run(run())
    assert len(result.embedding) == 1024
    assert result.model == "resolved-embedding-model"
    assert result.input_tokens == 3


def test_embedding_provider_rejects_dimension_mismatch():
    async def run():
        transport = httpx.MockTransport(
            lambda _: httpx.Response(200, json={"data": [{"embedding": [0.1, 0.2]}]})
        )
        async with httpx.AsyncClient(transport=transport) as client:
            provider = OpenAiCompatibleEmbeddingProvider(client, configured())
            await provider.embed(EmbeddingRequest(text="present perfect"))

    with pytest.raises(ProviderError) as captured:
        asyncio.run(run())
    assert captured.value.code == "EMBEDDING_PROVIDER_INVALID_RESPONSE"


def test_llm_rate_limit_is_reported_as_retryable_without_leaking_body():
    async def run():
        transport = httpx.MockTransport(
            lambda _: httpx.Response(429, json={"secret_provider_detail": "quota-account"})
        )
        async with httpx.AsyncClient(transport=transport) as client:
            await OpenAiCompatibleProvider(client, configured()).generate(llm_request())

    with pytest.raises(ProviderError) as captured:
        asyncio.run(run())
    assert captured.value.code == "AI_PROVIDER_HTTP_429"
    assert captured.value.retryable is True
    assert "quota-account" not in captured.value.message


def test_llm_json_check_refusal_is_retryable():
    async def run():
        transport = httpx.MockTransport(
            lambda _: httpx.Response(
                400,
                json={"error": {"code": "json_validate_failed", "message": "Bad JSON"}},
            )
        )
        async with httpx.AsyncClient(transport=transport) as client:
            await OpenAiCompatibleProvider(client, configured()).generate(llm_request())

    with pytest.raises(ProviderError) as captured:
        asyncio.run(run())
    assert captured.value.code == "AI_INVALID_JSON"
    assert captured.value.retryable is True


def test_llm_other_bad_request_stays_permanent():
    async def run():
        transport = httpx.MockTransport(
            lambda _: httpx.Response(400, json={"error": {"code": "invalid_request_error"}})
        )
        async with httpx.AsyncClient(transport=transport) as client:
            await OpenAiCompatibleProvider(client, configured()).generate(llm_request())

    with pytest.raises(ProviderError) as captured:
        asyncio.run(run())
    assert captured.value.code == "AI_PROVIDER_HTTP_400"
    assert captured.value.retryable is False


@pytest.mark.parametrize(
    ("status", "retryable"),
    [(400, False), (408, True), (425, True), (500, True)],
)
def test_llm_provider_classifies_http_failures(status, retryable):
    async def run():
        transport = httpx.MockTransport(lambda _: httpx.Response(status))
        async with httpx.AsyncClient(transport=transport) as client:
            await OpenAiCompatibleProvider(client, configured()).generate(llm_request())

    with pytest.raises(ProviderError) as captured:
        asyncio.run(run())
    assert captured.value.code == f"AI_PROVIDER_HTTP_{status}"
    assert captured.value.retryable is retryable


def test_llm_transport_failure_is_retryable():
    async def run():
        def handler(request: httpx.Request):
            raise httpx.ReadTimeout("provider timeout", request=request)

        async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
            await OpenAiCompatibleProvider(client, configured()).generate(llm_request())

    with pytest.raises(ProviderError) as captured:
        asyncio.run(run())
    assert captured.value.code == "AI_PROVIDER_UNAVAILABLE"
    assert captured.value.retryable is True
    assert "provider timeout" not in captured.value.message


@pytest.mark.parametrize(
    "payload",
    [
        [],
        {"choices": []},
        {"choices": [{"message": "not-an-object"}]},
        {
            "choices": [{"message": {"content": "answer"}}],
            "usage": {"prompt_tokens": -1},
        },
    ],
)
def test_llm_malformed_responses_use_a_stable_error(payload):
    async def run():
        transport = httpx.MockTransport(lambda _: httpx.Response(200, json=payload))
        async with httpx.AsyncClient(transport=transport) as client:
            await OpenAiCompatibleProvider(client, configured()).generate(llm_request())

    with pytest.raises(ProviderError) as captured:
        asyncio.run(run())
    assert captured.value.code == "AI_PROVIDER_INVALID_RESPONSE"
    assert captured.value.retryable is True


def test_speech_provider_builds_assessment_and_normalizes_scores():
    async def run():
        def handler(request: httpx.Request) -> httpx.Response:
            assert request.url.params["language"] == "en-US"
            assert request.headers["Ocp-Apim-Subscription-Key"] == "speech-secret"
            assessment = json.loads(base64.b64decode(request.headers["Pronunciation-Assessment"]))
            assert assessment["ReferenceText"] == "Hello"
            assert request.content == wav_audio()
            return httpx.Response(
                200,
                headers={"X-RequestId": "speech-request"},
                json={
                    "RecognitionStatus": "Success",
                    "NBest": [
                        {
                            "Display": "Hello",
                            "PronunciationAssessment": {
                                "AccuracyScore": 90,
                                "FluencyScore": 80,
                                "CompletenessScore": 100,
                                "PronScore": 88,
                            },
                            "Words": [
                                {
                                    "Word": "Hello",
                                    "Offset": 10_000,
                                    "Duration": 20_000,
                                    "PronunciationAssessment": {
                                        "AccuracyScore": 90,
                                        "ErrorType": "None",
                                    },
                                    "Phonemes": [
                                        {
                                            "Phoneme": "h",
                                            "PronunciationAssessment": {"AccuracyScore": 85},
                                        }
                                    ],
                                }
                            ],
                        }
                    ],
                },
            )

        async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
            return await AzureSpeechProvider(client, configured()).assess(
                wav_audio(), "audio/wav", "en-US", "Hello"
            )

    result = asyncio.run(run())
    assert result.recognized_text == "Hello"
    assert result.provider == "azure-speech"
    assert result.pronunciation == 88
    assert result.request_id == "speech-request"
    assert result.words[0].offset_ms == 1
    assert result.words[0].phonemes[0].phoneme == "h"


def test_speech_recognition_failure_is_not_retryable():
    async def run():
        transport = httpx.MockTransport(
            lambda _: httpx.Response(200, json={"RecognitionStatus": "NoMatch"})
        )
        async with httpx.AsyncClient(transport=transport) as client:
            await AzureSpeechProvider(client, configured()).assess(
                wav_audio(), "audio/wav", "en-US", None
            )

    with pytest.raises(ProviderError) as captured:
        asyncio.run(run())
    assert captured.value.code == "SPEECH_RECOGNITION_FAILED"
    assert captured.value.retryable is False


@pytest.mark.parametrize(
    "payload",
    [
        [],
        {"RecognitionStatus": "Success", "NBest": []},
        {"RecognitionStatus": "Success", "NBest": ["not-an-object"]},
        {
            "RecognitionStatus": "Success",
            "NBest": [{"Display": "Hello", "Words": ["not-an-object"]}],
        },
        {
            "RecognitionStatus": "Success",
            "NBest": [
                {
                    "Display": "Hello",
                    "PronunciationAssessment": {"AccuracyScore": 101},
                }
            ],
        },
    ],
)
def test_speech_malformed_responses_use_a_stable_error(payload):
    async def run():
        transport = httpx.MockTransport(lambda _: httpx.Response(200, json=payload))
        async with httpx.AsyncClient(transport=transport) as client:
            await AzureSpeechProvider(client, configured()).assess(
                wav_audio(), "audio/wav", "en-US", None
            )

    with pytest.raises(ProviderError) as captured:
        asyncio.run(run())
    assert captured.value.code == "SPEECH_PROVIDER_INVALID_RESPONSE"
    assert captured.value.retryable is True


def test_invalid_runtime_limits_are_rejected_at_startup():
    with pytest.raises(ValueError):
        configured(connect_timeout_seconds=0)
    with pytest.raises(ValueError):
        configured(max_audio_bytes=0)
