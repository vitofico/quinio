"""Unit tests for the admin status helpers (issue #102, phase 2)."""

from __future__ import annotations

import json
import re
from base64 import b64encode
from datetime import UTC, datetime, timedelta
from importlib.resources import files

import pytest

from quinio_server.api.admin import (
    MASK,
    SECRET_SETTINGS,
    UNPARSEABLE_URL,
    URL_SETTINGS,
    settings_view,
)
from quinio_server.api.admin_page import render_page
from quinio_server.config import Settings, admin_user_ids


def _rows(settings: Settings) -> dict[str, dict]:
    return {row["name"]: row for row in settings_view(settings)}


def test_admin_user_ids_lowercases_and_drops_blanks():
    assert admin_user_ids(Settings(admin_users=" Alice, ,bob ")) == {"alice", "bob"}
    assert admin_user_ids(Settings(admin_users="")) == frozenset()


def test_settings_view_masks_secrets_and_url_passwords():
    settings = Settings(
        ai_api_key="sk-live-123",
        ai_token_secrets={"k1": "s" * 32},
        database_url="postgresql+asyncpg://quinio:hunter2@db:5432/quinio",
        ai_base_url="http://user:p%40ss@ollama:11434/v1",
    )
    rows = _rows(settings)

    assert rows["QUINIO_SERVER_AI_API_KEY"]["value"] == MASK
    assert rows["QUINIO_SERVER_AI_TOKEN_SECRETS"]["value"] == MASK
    assert (
        rows["QUINIO_SERVER_DATABASE_URL"]["value"]
        == "postgresql+asyncpg://quinio:***@db:5432/quinio"
    )
    assert rows["QUINIO_SERVER_AI_BASE_URL"]["value"] == "http://user:***@ollama:11434/v1"
    dumped = json.dumps(settings_view(settings))
    for secret in ("sk-live-123", "s" * 32, "hunter2", "p%40ss"):
        assert secret not in dumped


def test_settings_view_masks_query_values_and_fragments():
    rows = _rows(
        Settings(
            ai_base_url="https://api.example/v1?key=AIzaSecret&region=eu#token=frag",
            database_url="postgresql+asyncpg://quinio@db/quinio?password=hunter2",
        )
    )

    assert (
        rows["QUINIO_SERVER_AI_BASE_URL"]["value"]
        == "https://api.example/v1?key=***&region=***#***"
    )
    assert rows["QUINIO_SERVER_DATABASE_URL"]["value"] == (
        "postgresql+asyncpg://quinio@db/quinio?password=***"
    )


def test_settings_view_hides_url_settings_it_cannot_parse():
    rows = _rows(
        Settings(
            ai_base_url="http://[broken",
            cwa_base_url="calibre:secret@cwa:8083",
            database_url="//quinio:hunter2@db/quinio",
        )
    )

    for name in ("AI_BASE_URL", "CWA_BASE_URL", "DATABASE_URL"):
        assert rows[f"QUINIO_SERVER_{name}"]["value"] == UNPARSEABLE_URL, name


def test_settings_view_masks_a_password_containing_an_at_sign():
    rows = _rows(Settings(database_url="postgresql+asyncpg://quinio:hun@ter2@db/quinio"))

    assert (
        rows["QUINIO_SERVER_DATABASE_URL"]["value"] == "postgresql+asyncpg://quinio:***@db/quinio"
    )


def test_settings_view_leaves_unset_secrets_null_and_plain_urls_alone():
    rows = _rows(Settings(ai_api_key=None, cwa_base_url="http://calibre-web:8083"))

    assert rows["QUINIO_SERVER_AI_API_KEY"]["value"] is None
    assert rows["QUINIO_SERVER_AI_TOKEN_SECRETS"]["value"] is None
    assert rows["QUINIO_SERVER_CWA_BASE_URL"]["value"] == "http://calibre-web:8083"


def test_settings_view_says_which_values_were_set():
    rows = _rows(Settings(ai_model="llama3.2"))

    assert rows["QUINIO_SERVER_AI_MODEL"] == {
        "name": "QUINIO_SERVER_AI_MODEL",
        "value": "llama3.2",
        "source": "set",
    }
    assert rows["QUINIO_SERVER_AI_TIMEOUT_S"]["source"] == "default"


def test_settings_view_lists_every_setting():
    names = [row["name"] for row in settings_view(Settings())]

    assert names == [f"QUINIO_SERVER_{name.upper()}" for name in Settings.model_fields]


def test_every_url_setting_is_masked():
    """A new ``*_url`` setting must be added to URL_SETTINGS."""
    urls = {name for name in Settings.model_fields if name.endswith("_url")}

    assert urls <= URL_SETTINGS, f"unmasked: {sorted(urls - URL_SETTINGS)}"


def test_every_secret_looking_setting_is_masked():
    """A new setting named like a secret must be added to SECRET_SETTINGS."""
    pattern = re.compile(r"key|secret|password")
    # The path of the key file, not the key: an operator needs to see it.
    not_secret = {"catalog_key_file"}
    looks_secret = {name for name in Settings.model_fields if pattern.search(name)} - not_secret

    assert looks_secret <= SECRET_SETTINGS, f"unmasked: {sorted(looks_secret - SECRET_SETTINGS)}"


# ---------------------------------------------------------------------------
# HTML page
# ---------------------------------------------------------------------------


def _status(**overrides) -> dict:
    status = {
        "version": "abc123",
        "modes": ["progress", "ai"],
        "warnings": [],
        "ai": {
            "configured": True,
            "health": {
                "provider_reachable": None,
                "provider_last_checked_at": None,
                "model_id": None,
                "last_failure_at": None,
                "last_failure_class": None,
                "retrieval_sources": [
                    {"name": "wikipedia", "reachable": None, "last_checked_at": None}
                ],
            },
        },
        "migrations": {"applied": ["ai_007"], "required": ["ai_007"], "missing": []},
        "catalogs": {"key_source": "environment", "saved": 0},
        "settings": settings_view(Settings(ai_model="llama3.2", ai_base_url="http://o/v1")),
    }
    status.update(overrides)
    return status


def test_render_page_escapes_every_value():
    status = _status(warnings=["<script>alert(1)</script>"])
    status["settings"].append({"name": "X", "value": '"><img src=x>', "source": "set"})

    page = render_page(status)

    assert "<script>" not in page
    assert "<img" not in page
    assert "&lt;script&gt;alert(1)&lt;/script&gt;" in page


def test_background_choice_is_independent_and_validated():
    original = render_page(_status())
    legacy = render_page(_status(), background_style="artwork")
    curves = render_page(_status(), background_style="curves")
    plain = render_page(_status(), background_style="plain")
    invalid = render_page(_status(), background_style='plain" onload="alert(1)')
    assert '<body data-background-style="original">' in original
    assert '<body data-background-style="curves">' in curves
    assert '<body data-background-style="plain">' in plain
    assert '<option value="plain" selected>Plain</option>' in plain
    assert original == legacy == invalid
    assert "<script" not in original

    assets = files("quinio_server").joinpath("assets")
    ink = b64encode(assets.joinpath("background-ink.webp").read_bytes()).decode()
    print_curves = b64encode(assets.joinpath("malachite-curves.webp").read_bytes()).decode()
    assert ink in original and ink not in curves
    assert print_curves in curves and print_curves not in original
    assert "data:image/webp" not in plain


@pytest.mark.parametrize(
    ("saved", "expected"), [("plain", "plain"), ("curves", "curves"), ("artwork", "original")]
)
def test_background_preference_cookie_survives_page_actions(saved, expected):
    from starlette.requests import Request

    from quinio_server.api.admin import _page_response

    request = Request(
        {
            "type": "http",
            "method": "GET",
            "path": "/quinio-admin",
            "scheme": "https",
            "query_string": f"background={saved}".encode(),
            "headers": [],
            "server": ("example.org", 443),
        }
    )
    response = _page_response(request, _status())
    assert f'data-background-style="{expected}"' in response.body.decode()
    assert f"quire_background_style={expected}" in response.headers["set-cookie"]
    assert "HttpOnly" in response.headers["set-cookie"]
    assert "Secure" in response.headers["set-cookie"]
    request = Request(
        {
            "type": "http",
            "method": "POST",
            "path": "/quinio-admin/probe",
            "scheme": "https",
            "query_string": b"",
            "headers": [(b"cookie", f"quire_background_style={saved}".encode())],
            "server": ("example.org", 443),
        }
    )
    response = _page_response(request, _status())
    assert f'data-background-style="{expected}"' in response.body.decode()


def test_render_page_says_when_the_provider_was_never_checked():
    page = render_page(_status())

    assert "Not checked since the server started." in page
    # The answer opens at the section that holds the result.
    assert 'action="/quinio-admin/probe#ai-provider"' in page and 'id="ai-provider"' in page
    assert "llama3.2" in page
    assert "waits up to 120 seconds" in page


def test_render_page_shows_a_successful_probe():
    probe = {"ok": True, "model": "llama3.2", "elapsed_ms": 812, "error": None}

    page = render_page(_status(), probe=probe)

    assert "The AI provider answered in 0.8 s." in page


def test_render_page_shows_a_failed_probe_with_its_hint():
    probe = {
        "ok": False,
        "model": "llama3.2",
        "elapsed_ms": 10004,
        "error": {
            "code": "provider_rejected",
            "message": "The AI provider does not know the configured model.",
            "hint": "Check QUINIO_SERVER_AI_MODEL; for a local Ollama, run: ollama pull llama3.2",
            "provider_status": 404,
        },
    }

    page = render_page(_status(), probe=probe)

    assert "The AI provider does not know the configured model." in page
    assert "ollama pull llama3.2" in page
    assert "Code provider_rejected, provider answered HTTP 404, after 10.0 s." in page


def test_render_page_flags_missing_migrations_and_disabled_ai():
    migrations = {"applied": ["0004"], "required": ["ai_007"], "missing": ["ai_007"]}

    page = render_page(_status(ai=None, migrations=migrations))

    assert "Migrations are behind: ai_007 not applied." in page
    assert "AI insights are switched off" in page


@pytest.mark.parametrize(
    ("source", "expected"),
    [
        ("environment", "The key comes from <code>QUINIO_SERVER_CATALOG_KEYS</code>"),
        ("file", "Back that file up together with the database"),
        ("none", "Off: the server has no key"),
    ],
)
def test_render_page_says_where_the_catalog_key_comes_from(source, expected):
    page = render_page(_status(catalogs={"key_source": source, "saved": 3}))

    assert expected in page
    assert "Catalogs saved, all accounts together: 3" in page
    if source == "file":
        assert "<code>/var/lib/quire/catalog.key</code>" in page


@pytest.mark.parametrize(
    ("result", "title", "role"),
    [
        ({"settings_notice": {"ok": True, "changed": ["X"]}}, "Saved, ", "status"),
        ({"settings_notice": {"ok": True, "changed": []}}, "Nothing changed, ", "status"),
        ({"settings_notice": {"ok": False, "errors": ["No."]}}, "Not saved, ", "alert"),
        (
            {"probe": {"ok": True, "model": "m", "elapsed_ms": 1, "error": None}},
            "AI connection works, ",
            "status",
        ),
        ({}, "", None),
    ],
)
def test_the_outcome_comes_first_for_a_screen_reader(result, title, role):
    page = render_page(_status(editable=[]), **result)

    assert f"<title>{title}Quinio Server status</title>" in page
    assert re.findall(r'role="(\w+)"', page) == ([role] if role else [])
    assert re.findall(r"<th\b[^>]*>", page) == ['<th scope="col">'] * 3
    assert "></th>" not in page


def test_storage_is_shown_in_words():
    swept = (datetime.now(UTC) - timedelta(seconds=130)).isoformat()
    convert = {
        "enabled": True,
        "degraded": True,
        "last_successful_sweep": swept,
        "sweep_error": None,
        "disk_free_bytes": 53687091200,
        "pending_jobs": 1,
        "oldest_pending_age_s": 200.4,
        "worker_present": False,
    }
    books = convert | {
        "degraded": False,
        "last_successful_sweep": None,
        "sweep_error": "OSError",
        "pending_jobs": 0,
        "oldest_pending_age_s": None,
    }
    del books["worker_present"]

    page = render_page(_status(storage={"convert": convert, "books": books}))
    section = page[page.index("File storage") :]
    rows = re.findall(r"<dt>([^<]*)</dt><dd>([^<]*)</dd>", section)

    assert rows == [
        ("Free space", "50.0 GB"),
        ("Waiting", "1"),
        ("Oldest waiting", "3 min"),
        ("Last cleanup", "2 min ago"),
        ("Conversion worker", "not seen"),
        ("Free space", "50.0 GB"),
        ("Waiting", "0"),
        ("Last cleanup", "none since the server started"),
        ("Cleanup error", "OSError"),
    ]
