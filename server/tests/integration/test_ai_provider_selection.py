"""Provider selection is account-scoped, endpoint-specific and secret-free."""

import base64
import json

import httpx
import pytest

from quinio_server.core.ai.client import AIClient
from quinio_server.core.ai.health_state import AiHealthState

pytestmark = pytest.mark.requires_ai


def auth(user):
    return {"Authorization": "Basic " + base64.b64encode(f"{user}:p".encode()).decode()}


async def test_provider_selection(client_factory, app, configure_ai, monkeypatch, session):
    monkeypatch.setenv("TEST_OPENAI_KEY", "synthetic-provider-key")
    profiles = json.dumps(
        [
            {
                "id": "openai",
                "label": "GPT-6.1 Terra",
                "base_url": "https://api.openai.com/v1",
                "model": "gpt-6.1-terra",
                "key_env": "TEST_OPENAI_KEY",
            }
        ]
    )
    context = client_factory(
        ai_enabled=True, ai_base_url="http://default/v1", ai_model="haiku", ai_providers=profiles
    )
    default = configure_ai(app, {"intro": "Synthetic insight", "confidence": "low"})
    selected = default.with_provider(
        ai=default.ai, model_id="openai:gpt-6.1-terra", health_state=AiHealthState()
    )
    app.state.ai_provider_orchestrators = {"openai": selected}
    async with context as client:
        response = await client.get("/ai/v1/config", headers=auth("provider-alice"))
        assert [p["id"] for p in response.json()["providers"]] == ["default", "openai"]
        assert "synthetic-provider-key" not in response.text
        assert response.headers["cache-control"] == "private, no-store"
        changed = await client.put(
            "/ai/v1/preferences",
            headers=auth("provider-alice"),
            json={"ai_enabled": True, "provider_id": "openai"},
        )
        assert changed.json()["provider_id"] == "openai"
        # Legacy clients changing style must preserve the provider preference.
        await client.put(
            "/ai/v1/preferences",
            headers=auth("provider-alice"),
            json={"style": {"tone": "casual"}, "provider_id": None},
        )
        config = (await client.get("/ai/v1/config", headers=auth("provider-alice"))).json()
        assert config["provider_id"] == "openai"
        assert config["model_id"] == "openai:gpt-6.1-terra"
        assert config["base_url_host"] == "api.openai.com"
        assert (await client.get("/ai/v1/config", headers=auth("provider-bob"))).json()[
            "provider_id"
        ] == "default"
        body = {
            "identity": {"metadata_id": "isbn:9780140328721"},
            "bundle": {"title": "Synthetic book", "author": "Synthetic author"},
        }
        result = await client.post(
            "/ai/v1/insights/lookup", headers=auth("provider-alice"), json=body
        )
        assert result.status_code == 200, result.text
        assert result.json()["model_id"] == "openai:gpt-6.1-terra"
        rejected = await client.put(
            "/ai/v1/preferences",
            headers=auth("provider-alice"),
            json={"provider_id": "not-configured"},
        )
        assert rejected.status_code == 422
        assert (await client.get("/ai/v1/preferences", headers=auth("provider-alice"))).json()[
            "provider_id"
        ] == "openai"
        app.state.ai_provider_orchestrators = {}
        unavailable = await client.post(
            "/ai/v1/insights/lookup", headers=auth("provider-alice"), json=body
        )
        assert unavailable.status_code == 409
        assert unavailable.json()["detail"] == "ai_provider_unavailable"
        reset = await client.put(
            "/ai/v1/preferences", headers=auth("provider-alice"), json={"provider_id": "default"}
        )
        assert reset.json()["provider_id"] == "default"


async def test_provider_picker_follows_router_alias_without_changing_provider_identity(
    client_factory, app, monkeypatch
):
    router_key = "synthetic-router-key"
    monkeypatch.setenv("TEST_ROUTER_KEY", router_key)
    context = client_factory(
        ai_enabled=True,
        ai_base_url="http://router/v1",
        ai_api_key=router_key,
        ai_model="low",
        ai_default_show_upstream_model=True,
        ai_providers=json.dumps(
            [
                {
                    "id": "svincolo-middle",
                    "label": "Svincolo medium",
                    "base_url": "http://router/v1",
                    "model": "medium",
                    "key_env": "TEST_ROUTER_KEY",
                    "show_upstream_model": True,
                }
            ]
        ),
    )
    default_target: str | None
    medium_target: str | None

    def catalog(request):
        assert request.method == "GET"
        assert request.url.path == "/v1/models"
        assert request.headers["authorization"] == f"Bearer {router_key}"
        if default_target is None:
            return httpx.Response(503)
        return httpx.Response(
            200,
            json={
                "data": [
                    {"id": "low", "upstream_model": default_target},
                    {"id": "medium", "upstream_model": medium_target},
                ]
            },
        )

    transport = httpx.MockTransport(catalog)
    monkeypatch.setattr(app.state.ai_client, "_transport", transport)
    app.state.ai_provider_orchestrators["svincolo-middle"].ai = AIClient(
        base_url="http://router/v1",
        api_key=router_key,
        model="medium",
        transport=transport,
    )
    headers = auth("router-alice")
    now = [1000.0]
    monkeypatch.setattr("quinio_server.core.ai.client.monotonic", lambda: now[0])
    async with context as client:
        saved = await client.put(
            "/ai/v1/preferences", headers=headers, json={"provider_id": "svincolo-middle"}
        )
        assert saved.status_code == 200
        for targets, medium_label in [
            (("haiku-v1", "terra-v1"), "Svincolo medium · terra-v1"),
            (("sonnet-v2", "sol-v2"), "Svincolo medium · sol-v2"),
            ((None, None), "Svincolo medium"),
        ]:
            default_target, medium_target = targets
            now[0] += 61
            response = await client.get("/ai/v1/config", headers=headers)
            assert response.status_code == 200, response.text
            config = response.json()
            default, provider = config["providers"]
            assert default["id"] == "default"
            assert default["model_id"] == "low"
            assert default["upstream_model"] == targets[0]
            assert default["label"] == (f"low · {targets[0]}" if targets[0] else "low")
            assert provider["upstream_model"] == targets[1]
            assert provider["label"] == medium_label
            assert config["provider_id"] == provider["id"] == "svincolo-middle"
            assert config["model_id"] == provider["model_id"] == "svincolo-middle:medium"
            assert router_key not in response.text


def test_provider_clones_share_limits_and_locks(monkeypatch):
    from quinio_server.config import get_settings
    from quinio_server.main import create_app

    monkeypatch.setenv("QUINIO_SERVER_AI_BASE_URL", "http://default/v1")
    monkeypatch.setenv("QUINIO_SERVER_AI_MODEL", "haiku")
    monkeypatch.setenv("TEST_OPENAI_KEY", "synthetic-provider-key")
    monkeypatch.setenv(
        "QUINIO_SERVER_AI_PROVIDERS",
        json.dumps(
            [
                {
                    "id": "openai",
                    "label": "Terra",
                    "base_url": "https://api.openai.com/v1",
                    "model": "gpt-6.1-terra",
                    "key_env": "TEST_OPENAI_KEY",
                }
            ]
        ),
    )
    get_settings.cache_clear()
    try:
        app = create_app()
        baseline = app.state.ai_orchestrator
        selected = app.state.ai_provider_orchestrators["openai"]
        for attribute in ("_sem", "_bucket", "_locks", "_profile_locks", "_promote_counter"):
            assert getattr(selected, attribute) is getattr(baseline, attribute)
        assert selected.model_id != baseline.model_id
        assert selected.ai is not baseline.ai
    finally:
        get_settings.cache_clear()
