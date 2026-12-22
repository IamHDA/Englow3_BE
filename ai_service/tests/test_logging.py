import logging

import httpx
import pytest
from fastapi.testclient import TestClient

from app.main import create_app
from app.providers.llm import OpenAiCompatibleProvider
from tests.test_api import request_body, settings

HEADERS = {"X-Internal-Api-Key": "test-internal-key"}
REFUSAL = {
    "error": {
        "message": "Unsupported parameter near: learner essay, key sk-secret",
        "type": "invalid_request_error",
        "param": "max_tokens",
        "code": "unsupported_parameter",
    }
}


@pytest.mark.parametrize("path", ["/internal/v1/llm/generate", "/internal/v1/llm/stream"])
def test_a_provider_refusal_is_logged_without_its_message(path, caplog):
    configured = settings()
    transport = httpx.MockTransport(lambda _: httpx.Response(400, json=REFUSAL))
    app = create_app(configured)
    with TestClient(app) as client:
        app.state.llm_provider = OpenAiCompatibleProvider(
            httpx.AsyncClient(transport=transport), configured
        )
        client.post(path, json=request_body(), headers=HEADERS)

    assert "code=AI_PROVIDER_HTTP_400" in caplog.text
    assert "param=max_tokens" in caplog.text
    assert "learner essay" not in caplog.text
    assert "sk-secret" not in caplog.text


def test_the_configured_level_controls_the_service_logs():
    create_app(settings(log_level="ERROR"))
    assert not logging.getLogger("app.main").isEnabledFor(logging.INFO)
    create_app(settings())
    assert logging.getLogger("app.main").isEnabledFor(logging.INFO)
    assert not logging.getLogger("httpx").isEnabledFor(logging.INFO)
