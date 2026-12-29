import asyncio
import json
import time
from datetime import UTC, datetime, timedelta
from pathlib import Path
from types import SimpleNamespace
from urllib.parse import parse_qs, urlsplit
from uuid import uuid4

import httpx
import jwt
import pytest
from cryptography.hazmat.primitives.asymmetric import rsa
from sqlalchemy import func, select, text
from sqlalchemy.engine import make_url
from sqlalchemy.exc import DBAPIError

from quinio_server.config import get_settings
from quinio_server.db.models import (
    Highlight,
    HighlightSyncState,
    LibraryItem,
    NativeSession,
    NativeUser,
)

PASSWORD = "synthetic-password"  # pragma: allowlist secret
SECOND_PASSWORD = "second-password"  # pragma: allowlist secret
WRONG_PASSWORD = "wrong"  # pragma: allowlist secret
ORIGIN = "https://reader.example.test"
SERVICE = "synthetic-account-service-token-00000000"


def configure(monkeypatch, **values):
    monkeypatch.setenv("QUINIO_IDENTITY_PUBLIC_URL", ORIGIN)
    monkeypatch.setenv("QUINIO_SERVER_WEB_NATIVE_AUTH_ENABLED", "true")
    monkeypatch.setenv("QUINIO_IDENTITY_SERVICE_TOKEN", SERVICE)
    for key, value in values.items():
        monkeypatch.setenv("QUINIO_IDENTITY_" + key.upper(), value)


async def signin(client, app, email="synthetic-browser@example.test"):
    await app.state.auth_backend.register(email=email, password=PASSWORD)
    client.base_url = httpx.URL(ORIGIN)
    response = await client.post(
        "/auth/v1/browser/login",
        headers={"Origin": ORIGIN},
        json={"email": email, "password": PASSWORD},
    )
    assert response.status_code == 200, response.text
    assert "Secure" in response.headers["set-cookie"]
    me = (await client.get("/auth/v1/me")).json()
    return me, {"Origin": ORIGIN, "X-CSRF-Token": me["csrf_token"]}


async def test_browser_pairing_single_use_revocation_and_csrf(
    client_factory, app, session, monkeypatch
):
    configure(monkeypatch)
    async with client_factory(
        auth_backend="native", ai_enabled=False, progress_enabled=True, skip_auth_overrides=True
    ) as client:
        me, proof = await signin(client, app)
        assert (await client.post("/auth/v1/pairing")).status_code == 403
        ticket = (await client.post("/auth/v1/pairing", headers=proof)).json()["ticket"]
        paired = await client.post(
            "/auth/v1/pairing/exchange", json={"ticket": ticket, "device_name": "Synthetic phone"}
        )
        assert paired.status_code == 200, paired.text
        device = {"Authorization": "Bearer " + paired.json()["token"]}
        assert (await client.get("/auth/v1/me", headers=device)).json()["user"] == me["user"]
        assert (
            await client.post("/auth/v1/pairing/exchange", json={"ticket": ticket})
        ).status_code == 401
        old_ticket = (await client.post("/auth/v1/pairing", headers=proof)).json()["ticket"]
        assert (await client.post("/auth/v1/logout", headers=proof)).status_code == 204
        assert (
            await client.post("/auth/v1/pairing/exchange", json={"ticket": old_ticket})
        ).status_code == 401
        # Logging out the browser does not revoke a separately paired phone.
        assert (await client.get("/auth/v1/me", headers=device)).status_code == 200


@pytest.mark.parametrize(
    ("destination", "remember", "seconds", "max_age"),
    [
        ("quire", True, 30 * 24 * 3600, "Max-Age=2592000"),
        ("quire", False, 12 * 3600, None),
        # The account page shares its cookie with the admin console.
        (None, True, 12 * 3600, None),
    ],
)
async def test_browser_sign_in_lasts_as_long_as_the_reader_asked(
    client_factory, app, session, monkeypatch, destination, remember, seconds, max_age
):
    """A remembered browser stays signed in for the full session life, a shared
    one for half a day: an hour cut readers off in the middle of a book."""
    configure(monkeypatch)
    async with client_factory(
        auth_backend="native", ai_enabled=False, skip_auth_overrides=True
    ) as client:
        client.base_url = httpx.URL(ORIGIN)
        await app.state.auth_backend.register(email="reader@example.test", password=PASSWORD)
        response = await client.post(
            "/auth/v1/browser/login",
            headers={"Origin": ORIGIN},
            json={
                "email": "reader@example.test",
                "password": PASSWORD,
                "destination": destination,
                "remember_browser": remember,
            },
        )
        assert response.status_code == 200
        cookie = response.headers["set-cookie"]
        assert (max_age in cookie) if max_age else ("Max-Age" not in cookie)
        left = await session.scalar(
            text(
                "SELECT extract(epoch FROM max(expires_at) - clock_timestamp()) "
                "FROM native_sessions"
            )
        )
        assert abs(left - seconds) < 60


async def test_browser_identity_binding_and_shared_session(
    client_factory, app, session, monkeypatch
):
    configure(monkeypatch)
    async with client_factory(
        auth_backend="native", ai_enabled=False, progress_enabled=True, skip_auth_overrides=True
    ) as client:
        first, _ = await signin(client, app)
        await app.state.auth_backend.register(email="second@example.test", password=SECOND_PASSWORD)
        response = await client.post(
            "/auth/v1/browser/login",
            headers={"Origin": ORIGIN},
            json={
                "email": "second@example.test",
                "password": SECOND_PASSWORD,
                "remember_browser": False,
            },
        )
        assert response.status_code == 200
        assert "Max-Age" not in response.headers["set-cookie"]
        second = (await client.get("/auth/v1/me")).json()
        assert second["user"]["id"] == response.json()["account_id"]
        headers = {
            "X-Quire-Account": first["user"]["id"].encode().hex(),
            "Origin": ORIGIN,
            "X-CSRF-Token": second["csrf_token"],
        }
        assert (await client.get("/auth/v1/me", headers=headers)).status_code == 409
        assert (await client.post("/auth/v1/logout", headers=headers)).status_code == 409
        assert (await client.get("/auth/v1/account/export", headers=headers)).status_code == 409
        assert (await client.get("/auth/v1/me")).json()["user"] == second["user"]
        # Well in the past: the database's clock can run ahead of the server's.
        await session.execute(
            text("UPDATE native_sessions SET expires_at=now() - interval '1 minute'")
        )
        await session.commit()
        assert (await client.get("/auth/v1/me")).status_code == 401
        bootstrap = await client.get("/quire/v1/bootstrap")
        assert bootstrap.status_code == 200
        assert bootstrap.headers["cache-control"] == "no-store"


@pytest.mark.parametrize("body", [b"[]", b"null", b'"ticket"', b"1", b"{", b"\xff"])
async def test_pairing_rejects_malformed_json_object(client_factory, body):
    async with client_factory(
        auth_backend="native", ai_enabled=False, skip_auth_overrides=True
    ) as client:
        result = await client.post(
            "/auth/v1/pairing/exchange",
            content=body,
            headers={"Content-Type": "application/json"},
        )
        assert result.status_code == 400
        assert result.json() == {"detail": "invalid_pairing"}


@pytest.mark.parametrize("prelinked", [False, True])
async def test_oidc_callback_issuer_subject_mapping_and_replay(
    prelinked, client_factory, app, session, monkeypatch
):
    from scripts.link_oidc_account import link

    issuer = "https://identity.example.test/application/o/quinio/"
    configure(
        monkeypatch,
        oidc_issuer=issuer,
        oidc_client_id="quinio",
        **(
            {"oidc_client_secret": "fixture"}  # pragma: allowlist secret
            if prelinked
            else {}
        ),
    )
    private = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    public = jwt.algorithms.RSAAlgorithm.to_jwk(private.public_key(), as_dict=True)
    public.update(kid="synthetic", use="sig", alg="RS256")
    nonce = [None]
    auth_time, subject = [int(time.time())], ["synthetic-exact-subject"]

    def provider(request):
        if request.url.path.endswith("openid-configuration"):
            return httpx.Response(
                200,
                json={
                    "issuer": issuer,
                    "authorization_endpoint": "https://identity.example.test/authorize",
                    "token_endpoint": "https://identity.example.test/token",
                    "jwks_uri": "https://identity.example.test/jwks",
                    "code_challenge_methods_supported": ["S256"],
                },
            )
        if request.url.path == "/jwks":
            return httpx.Response(200, json={"keys": [public]})
        if request.url.path == "/token":
            if prelinked:
                assert request.headers["authorization"] == "Basic cXVpbmlvOmZpeHR1cmU="
            else:
                assert "authorization" not in request.headers
            assert parse_qs(request.content.decode())["code_verifier"]
            token = jwt.encode(
                {
                    "iss": issuer,
                    "aud": "quinio",
                    "sub": subject[0],
                    "auth_time": auth_time[0],
                    "nonce": nonce[0],
                    "iat": int(time.time()),
                    "exp": int(time.time()) + 300,
                    "email": "same-email@example.test",
                    "email_verified": True,
                },
                private,
                algorithm="RS256",
                headers={"kid": "synthetic"},
            )
            return httpx.Response(200, json={"id_token": token})
        raise AssertionError("unexpected provider endpoint")

    async with client_factory(
        auth_backend="native", ai_enabled=False, skip_auth_overrides=True
    ) as client:
        client.base_url = httpx.URL(ORIGIN)
        local_id = await app.state.auth_backend.register(
            email="same-email@example.test", password=PASSWORD
        )
        bootstrap = (await client.get("/quire/v1/bootstrap")).json()
        assert bootstrap["oidc"] and bootstrap["password"]
        assert bootstrap["accountManagement"] is None
        if prelinked:
            for _ in range(2):
                await link(session, local_id, issuer, subject[0])
            await session.commit()
        async with httpx.AsyncClient(transport=httpx.MockTransport(provider)) as provider_client:
            app.state.oidc_client._http = provider_client
            rejected = await client.get("/auth/v1/oidc/start?destination=https://elsewhere.test/")
            assert rejected.status_code == 400
            rejected = await client.get(
                "/auth/v1/oidc/start?destination=quire&reauth=account-delete"
            )
            assert rejected.status_code == 400
            for destination in (None, "quire"):
                params = {"destination": destination} if destination else {}
                start = await client.get("/auth/v1/oidc/start", params=params)
                assert start.status_code == 303
                query = parse_qs(urlsplit(start.headers["location"]).query)
                assert query["redirect_uri"] == [ORIGIN + "/auth/v1/oidc/callback"]
                assert query["client_id"] == ["quinio"]
                nonce[0] = query["nonce"][0]
                callback = "/auth/v1/oidc/callback?code=synthetic&state=" + query["state"][0]
                result = await client.get(callback)
                assert result.status_code == 303
                assert result.headers["location"] == ORIGIN + (
                    "/quire/" if destination else "/cloud/account"
                )
                cookie = result.headers.get_list("set-cookie")[0]
                # Neither is remembered: the account page never is, and this
                # reader did not ask to be.
                assert "Max-Age" not in cookie
                me = (await client.get("/auth/v1/me")).json()
                assert (me["user"]["id"] == f"native:{local_id}") is prelinked
                assert (await client.get(callback)).status_code == 401
            assert len((await session.execute(select(NativeUser))).scalars().all()) == (
                1 if prelinked else 2
            )
            if not prelinked:
                with pytest.raises(SystemExit, match="different account"):
                    await link(session, local_id, issuer, subject[0])
                await session.rollback()
            # Fresh deletion reauthentication cannot use stale auth_time or a
            # different IdP subject, even if the browser already has a session.
            for scenario in ("stale", "different", "revoked", "expired", "wrong_cookie", "fresh"):
                auth_time[0] = int(time.time()) - (3600 if scenario == "stale" else 0)
                subject[0] = (
                    "unrelated-subject" if scenario == "different" else "synthetic-exact-subject"
                )
                start = await client.get(
                    "/auth/v1/oidc/start?reauth=account-delete", follow_redirects=False
                )
                query = parse_qs(urlsplit(start.headers["location"]).query)
                assert query["prompt"] == ["login"] and query["max_age"] == ["0"]
                nonce[0] = query["nonce"][0]
                from quinio_server.core.native_auth import hash_session_token

                digest = hash_session_token(client.cookies.get("__Host-quire-session"))
                if scenario in {"revoked", "expired"}:
                    field = "revoked_at" if scenario == "revoked" else "expires_at"
                    await session.execute(
                        text(
                            "UPDATE native_sessions SET "
                            + field
                            + "=now()-interval '1 second' WHERE token_hash=:hash"
                        ),
                        {"hash": digest},
                    )
                    await session.commit()
                binding = client.cookies.get("__Host-quire-session-oidc")
                result = await client.get(
                    "/auth/v1/oidc/callback",
                    params={"code": "synthetic", "state": query["state"][0]},
                    # Simulate the cross-site callback withholding the ordinary
                    # application cookie while retaining the Lax OIDC binding.
                    headers={
                        "Cookie": "__Host-quire-session-oidc="
                        + binding
                        + (
                            "; __Host-quire-session=" + "wrong-cookie-token-000000000"
                            if scenario == "wrong_cookie"
                            else ""
                        )
                    },
                    follow_redirects=False,
                )
                assert result.status_code == (303 if scenario == "fresh" else 401), result.text
                if scenario in {"revoked", "expired"}:
                    await session.execute(
                        text(
                            "UPDATE native_sessions SET revoked_at=NULL, "
                            "expires_at=now()+interval '1 hour' WHERE token_hash=:hash"
                        ),
                        {"hash": digest},
                    )
                    await session.commit()
            proof = client.cookies.get("__Host-quire-session-delete")
            assert (await client.get("/auth/v1/me")).json()["capabilities"][
                "deletion_authorized"
            ] is True
            me = (await client.get("/auth/v1/me")).json()
            headers = {"Origin": ORIGIN, "X-CSRF-Token": me["csrf_token"]}
            consume = "/auth/v1/account/delete-authorization/consume"
            assert (
                await client.post(consume, headers=headers, json={"proof": proof})
            ).status_code == 200
            assert (
                await client.post(consume, headers=headers, json={"proof": proof})
            ).status_code == 401


# Kept independent of the export/purge list so a dropped table still has a witness.
PRIVATE_ROWS = {
    "assistant_access_preferences": "user_id",
    "highlights": "user_id",
    "highlight_sync_state": "user_id",
    "documents": "user_id",
    "library_items": "user_id",
    "library_sync_receipts": "user_id",
    "cover_selections": "user_id",
    "book_ratings": "user_id",
    "reading_activity": "user_id",
    "reading_activity_resets": "user_id",
    "reading_activity_removals": "user_id",
    "pause_bookmarks": "user_id",
    "user_ai_preferences": "user_id",
    "ai_usage_daily": "user_id",
    "ai_usage_monthly": "user_id",
    "insight_identity_aliases": "user_id",
    "ai_generation_log": "subject",
    "reader_profiles": "subject",
    "account_catalogs": "user_id",
    "book_details_reader": "user_id",
    "convert_jobs": "user_id",
    "hosted_books": "user_id",
}


async def private_rows(session, account):
    rows = {}
    for table, key in PRIVATE_ROWS.items():
        rows[table] = list(
            await session.scalars(
                text(f"SELECT to_jsonb(r)::text FROM {table} r WHERE {key}=:account ORDER BY 1"),
                {"account": account},
            )
        )
    return rows


async def test_purge_accounts_for_every_account_keyed_table(session):
    from quinio_server.api.account_lifecycle import PRIVATE

    tables = set(
        await session.scalars(
            text(
                "SELECT DISTINCT table_name FROM information_schema.columns "
                "WHERE table_schema=current_schema() AND column_name IN ('user_id', 'subject')"
            )
        )
    )
    # These identity tables use numeric keys and their own revocation or cascade rules.
    identity_tables = {
        "external_identities",
        "native_sessions",
        "pairing_tickets",
        "account_delete_authorizations",
    }
    assert tables == set(PRIVATE_ROWS) | identity_tables
    assert PRIVATE == PRIVATE_ROWS


async def test_export_close_purge_isolation_and_shared_cache(
    client_factory, app, configure_ai, session, monkeypatch
):
    configure(monkeypatch)
    async with client_factory(
        auth_backend="native",
        ai_enabled=True,
        ai_base_url="http://fake/v1",
        ai_model="synthetic",
        progress_enabled=True,
        skip_auth_overrides=True,
    ) as client:
        me, proof = await signin(client, app)
        account = me["user"]["id"]
        bob = await app.state.auth_backend.register(
            email="synthetic-bob@example.test", password=PASSWORD
        )
        session.add_all(
            [
                LibraryItem(user_id=account, content_hash="alice-private", title="Alice private"),
                LibraryItem(
                    user_id=f"native:{bob}", content_hash="bob-private", title="Bob private"
                ),
            ]
        )
        await session.commit()
        configure_ai(app, {"schema_version": 2, "intro": "Shared cache", "confidence": "low"})
        token = (
            await client.post(
                "/auth/v1/login",
                json={"email": "synthetic-browser@example.test", "password": PASSWORD},
            )
        ).json()["token"]
        auth = {"Authorization": "Bearer " + token}
        await client.put("/ai/v1/preferences", headers=auth, json={"ai_enabled": True})
        payload = {"identity": {"content_hash": "shared"}, "bundle": {"title": "Shared book"}}
        assert (
            await client.post("/ai/v1/insights/lookup", headers=auth, json=payload)
        ).status_code == 200
        highlights = json.loads(
            (Path(__file__).parents[1] / "fixtures/highlight-sync.json").read_text()
        )["push"]
        assert (
            await client.post("/sync/v1/highlights", headers=auth, json=highlights)
        ).status_code == 200
        bob_token = (
            await client.post(
                "/auth/v1/login",
                json={"email": "synthetic-bob@example.test", "password": PASSWORD},
            )
        ).json()["token"]
        assert (
            await client.post(
                "/sync/v1/highlights",
                headers={"Authorization": "Bearer " + bob_token},
                json=highlights,
            )
        ).status_code == 200
        # A keyed no-op still needs a durable receipt, and it is private to its account.
        for bearer in (token, bob_token):
            keyed = await client.post(
                "/library/v1/sync",
                headers={"Authorization": "Bearer " + bearer, "Idempotency-Key": str(uuid4())},
                json={"items": [{"identity_hash": "not-on-the-shelf", "status": "deleted"}]},
            )
            assert keyed.status_code == 200, keyed.text
        activity = "/library/v1/reading-activity"
        device_headers = (proof, {"Authorization": "Bearer " + bob_token})
        for cover_id, headers in zip((42, 43), device_headers, strict=True):
            selected = await client.post(
                "/library/v1/covers",
                headers=headers,
                json={
                    "items": [
                        {
                            "content_hash": "shared",
                            "cover_url": f"https://covers.openlibrary.org/b/id/{cover_id}-L.jpg",
                            "changed_at": 1,
                            "mutation_id": str(uuid4()),
                        }
                    ],
                },
            )
            assert selected.status_code == 200, selected.text
            rating = await client.post(
                "/library/v1/book-ratings",
                headers=headers,
                json={"ratings": [{"book_key": "private-book", "stars": 4, "updated_at": 1}]},
            )
            assert rating.status_code == 200
            reset = await client.delete(activity, headers=headers)
            assert reset.status_code == 200, reset.text
            cutoff = reset.json()["cleared_before"]
            uploaded = await client.put(
                activity,
                headers=headers,
                json={
                    "cleared_before": cutoff,
                    "sessions": [
                        {
                            "id": "private-session",
                            "book_key": "private-book",
                            "title": "Reading activity",
                            "started_at": cutoff + 1,
                            "utc_offset_seconds": 0,
                            "active_seconds": 60,
                        }
                    ],
                },
            )
            assert uploaded.status_code == 204, uploaded.text
        reading = (
            await client.get("/auth/v1/account/export?reading_only=true", headers=auth)
        ).json()
        assert set(reading) == {
            "version",
            "kind",
            "exported_at",
            "highlights",
            "library_items",
            "book_ratings",
            "reading_activity",
            "pause_bookmarks",
            "progress",
        }
        assert "comment" in reading["highlights"][0]
        assert "opds_href" not in reading["library_items"][0]
        assert reading["book_ratings"] == [
            {"book_key": "private-book", "stars": 4, "updated_at": 1}
        ]
        assert "user_id" not in reading["reading_activity"][0]
        exported_response = await client.get("/auth/v1/account/export", headers=auth)
        assert exported_response.headers["Cache-Control"] == "no-store"
        exported = exported_response.json()
        assert [r["title"] for r in exported["library_items"]] == ["Alice private"]
        assert len(exported["highlights"]) == 1
        assert exported["highlights"][0]["user_id"] == account
        assert exported["highlights"][0]["deleted_at"] is not None
        assert exported["highlight_sync_state"] == [{"user_id": account, "revision": 2}]
        assert [receipt["user_id"] for receipt in exported["library_sync_receipts"]] == [account]
        assert [(row["user_id"], row["cover_url"]) for row in exported["cover_selections"]] == [
            (account, "https://covers.openlibrary.org/b/id/42-L.jpg")
        ]
        assert [row["user_id"] for row in exported["book_ratings"]] == [account]
        assert [row["user_id"] for row in exported["reading_activity"]] == [account]
        assert [row["user_id"] for row in exported["reading_activity_resets"]] == [account]
        assert "password_hash" not in str(exported) and "token_hash" not in str(exported)
        assert exported["epub_files"] == "not_stored"
        for owner in (account, f"native:{bob}"):
            for statement in (
                "INSERT INTO assistant_access_preferences (user_id,library,excerpts,comments) "
                "VALUES (:id,true,false,false)",
                "INSERT INTO reading_activity_removals (user_id,id) VALUES (:id,'old')",
                "INSERT INTO pause_bookmarks (user_id,content_hash,revision) VALUES (:id,'book',1)",
                "INSERT INTO user_ai_preferences (user_id) VALUES (:id) ON CONFLICT DO NOTHING",
                "INSERT INTO ai_usage_daily (user_id, day) VALUES (:id, CURRENT_DATE) "
                "ON CONFLICT DO NOTHING",
                "INSERT INTO ai_usage_monthly (user_id, month, count) "
                "VALUES (:id, '2020-01-01', 1)",
                "INSERT INTO insight_identity_aliases "
                "(user_id, alias_scheme, alias_value, canonical_scheme, canonical_value, source) "
                "VALUES (:id, 'isbn', 'witness', 'content_hash', 'shared', 'client')",
                "INSERT INTO ai_generation_log (subject, model_id, prompt_version, status, kind) "
                "VALUES (:id, 'synthetic', '1', 'miss', 'profile')",
                "INSERT INTO reader_profiles "
                "(tenant_id, subject, payload, schema_version, model_id, prompt_version) "
                "VALUES ('local', :id, '{}', 1, 'synthetic', '1')",
                "INSERT INTO account_catalogs (user_id, id, name, kind, host, secret, position) "
                "VALUES (:id, gen_random_uuid(), 'Witness', 'opds', 'https://example.org', "
                "'k1:witness', 0)",
                "INSERT INTO book_details_reader (user_id, identity_hash, key) "
                "VALUES (:id, repeat('a', 64), repeat('b', 64))",
                "INSERT INTO convert_jobs (id, user_id, idempotency_key, mode, source_sha256, "
                "source_bytes, state, attempt, created_at, updated_at, expires_at) "
                "VALUES (gen_random_uuid(), :id, 'witness-key', 'local', repeat('c', 64), 1, "
                "'created', 1, now(), now(), now() + interval '1 day')",
                "INSERT INTO hosted_books (id, user_id, content_hash, bytes, sha256, state, "
                "created_at, updated_at) VALUES (gen_random_uuid(), :id, 'hosted-witness', 1, "
                "repeat('d', 64), 'ready', now(), now())",
            ):
                await session.execute(text(statement), {"id": owner})
            await session.execute(
                text("INSERT INTO documents (user_id, content_hash) VALUES (:id, 'purge-witness')"),
                {"id": owner},
            )
        await session.commit()
        exported = (await client.get("/auth/v1/account/export", headers=auth)).json()
        assert exported["epub_files"] == "hosted"
        assert [row["content_hash"] for row in exported["hosted_books"]] == ["hosted-witness"]
        forgotten = []
        app.state.books_folder = SimpleNamespace(forget_account=forgotten.append)
        bob_before = await private_rows(session, f"native:{bob}")
        assert all(bob_before.values())
        assert all((await private_rows(session, account)).values())
        number = int(account.split(":")[1])
        sessions = text("SELECT count(*) FROM native_sessions WHERE user_id=:id")
        assert await session.scalar(sessions, {"id": number}) > 0
        bob_sessions = await session.scalar(sessions, {"id": bob})
        assert bob_sessions > 0
        path = "/internal/v1/accounts/" + account
        assert (await client.get(path + "/identity")).status_code == 403
        identity_response = await client.get(
            path + "/identity", headers={"Authorization": "Bearer " + SERVICE}
        )
        assert identity_response.json() == {"account_id": account, "identities": []}
        await session.execute(
            text(
                "INSERT INTO external_identities(issuer,subject,user_id,email,email_verified) "
                "VALUES ('https://identity.example.test','subject-1',:id,'me@example.test',true)"
            ),
            {"id": number},
        )
        await session.commit()
        linked = text(
            "SELECT subject, email, email_verified FROM external_identities WHERE user_id=:id"
        )
        assert (await client.post(path + "/close")).status_code == 403
        service = {"Authorization": "Bearer " + SERVICE}
        assert (await client.post(path + "/purge", headers=service)).status_code == 409
        assert forgotten == []
        assert (await client.post(path + "/close", headers=service)).status_code == 200
        assert (await client.post(path + "/finalize", headers=service)).status_code == 409
        assert await session.get(NativeUser, number) is not None
        assert (await client.get("/auth/v1/me", headers=auth)).status_code == 401
        assert (await client.post(path + "/purge", headers=service)).status_code == 200
        assert forgotten == [account]
        # The closed marker stays, without the address the provider sent.
        assert (await session.execute(linked, {"id": number})).one() == ("subject-1", None, False)
        assert (await client.post(path + "/purge", headers=service)).status_code == 200
        assert (
            await session.execute(select(LibraryItem).where(LibraryItem.user_id == f"native:{bob}"))
        ).scalar_one().title == "Bob private"
        assert await session.get(HighlightSyncState, account) is None
        assert (
            await session.scalars(select(Highlight).where(Highlight.user_id == account))
        ).all() == []
        assert (
            len(
                (
                    await session.scalars(
                        select(Highlight).where(Highlight.user_id == f"native:{bob}")
                    )
                ).all()
            )
            == 1
        )

        assert not any((await private_rows(session, account)).values())
        assert await private_rows(session, f"native:{bob}") == bob_before
        assert await session.scalar(sessions, {"id": number}) == 0
        assert await session.scalar(sessions, {"id": bob}) == bob_sessions
        assert (
            await client.post(
                "/ai/v1/insights/get",
                headers={"Authorization": "Bearer " + bob_token},
                json={"identity": payload["identity"]},
            )
        ).status_code == 200
        assert (await client.post(path + "/finalize", headers=service)).status_code == 200
        assert await session.get(NativeUser, number, populate_existing=True) is None


async def test_closure_waits_for_inflight_private_write(client_factory, app, session, monkeypatch):
    configure(monkeypatch)
    entered, release = asyncio.Event(), asyncio.Event()
    async with client_factory(
        auth_backend="native", ai_enabled=False, skip_auth_overrides=True
    ) as client:
        me, proof = await signin(client, app)
        account = me["user"]["id"]

        @app._real.post("/library/v1/synthetic-slow-write")
        async def slow_write():
            entered.set()
            await release.wait()
            async with app.state.identity_factory() as write:
                write.add(LibraryItem(user_id=account, content_hash="inflight", title="Synthetic"))
                await write.commit()
            return {"saved": True}

        writing = asyncio.create_task(
            client.post("/library/v1/synthetic-slow-write", headers=proof)
        )
        await asyncio.wait_for(entered.wait(), 2)
        closing = asyncio.create_task(
            client.post(
                "/internal/v1/accounts/" + account + "/close",
                headers={"Authorization": "Bearer " + SERVICE},
            )
        )
        with pytest.raises(TimeoutError):
            await asyncio.wait_for(asyncio.shield(closing), 0.05)
        release.set()
        assert (await writing).status_code == 200
        assert (await closing).status_code == 200
        assert (
            await client.post(
                "/internal/v1/accounts/" + account + "/purge",
                headers={"Authorization": "Bearer " + SERVICE},
            )
        ).status_code == 200
        assert (
            not (await session.execute(select(LibraryItem).where(LibraryItem.user_id == account)))
            .scalars()
            .all()
        )


async def test_deletion_proof_requires_password_and_same_live_session_once(
    client_factory, app, session, monkeypatch
):
    from sqlalchemy import text

    configure(monkeypatch)
    async with client_factory(
        auth_backend="native", ai_enabled=False, skip_auth_overrides=True
    ) as client:
        me, csrf = await signin(client, app)
        endpoint = "/auth/v1/account/delete-authorization"
        assert (await client.post(endpoint, json={"password": PASSWORD})).status_code == 403
        assert (
            await client.post(endpoint, headers=csrf, json={"password": WRONG_PASSWORD})
        ).status_code == 401
        for path, refusal in [
            (endpoint, (400, "invalid_reauthentication")),
            (endpoint + "/consume", (401, "reauthentication_required")),
        ]:
            empty = await client.post(path, headers=csrf)
            assert (empty.status_code, empty.json()["detail"]) == refusal
        result = await client.post(endpoint, headers=csrf, json={"password": PASSWORD})
        proof = result.json()["proof"]
        device, _ = await app.state.auth_backend.login(
            email="synthetic-browser@example.test", password=PASSWORD
        )
        consumed = endpoint + "/consume"
        assert (
            await client.post(
                consumed, headers={"Authorization": "Bearer " + device}, json={"proof": proof}
            )
        ).status_code == 401
        assert (await client.post(consumed, headers=csrf, json={"proof": proof})).json() == {
            "account_id": me["user"]["id"],
            "status": "authorized",
        }
        assert (await client.post(consumed, headers=csrf, json={"proof": proof})).status_code == 401
        proof = (await client.post(endpoint, headers=csrf, json={"password": PASSWORD})).json()[
            "proof"
        ]
        await session.execute(
            text("UPDATE account_delete_authorizations SET expires_at=now()-interval '1 second'")
        )
        await session.commit()
        assert (await client.post(consumed, headers=csrf, json={"proof": proof})).status_code == 401


@pytest.mark.parametrize("endpoint", ["/quinio-admin/probe", "/quinio-admin/settings"])
async def test_native_admin_forms_require_same_origin_csrf(
    client_factory, app, monkeypatch, session, endpoint
):
    import re

    configure(monkeypatch)
    async with client_factory(
        auth_backend="native", ai_enabled=True, admin_users="placeholder", skip_auth_overrides=True
    ) as client:
        me, _ = await signin(client, app)
        app.state.admin_users = {me["user"]["id"].lower()}
        page = await client.get("/quinio-admin")
        assert page.status_code == 200
        fields = re.findall(r'name="csrf_token" value="([^"]+)"', page.text)
        # Probe, save, and the separate reset form all carry the browser proof.
        assert fields == [me["csrf_token"]] * 3
        for origin, data in [
            (ORIGIN, {}),
            (ORIGIN, {"csrf_token": WRONG_PASSWORD}),
            (ORIGIN, {"csrf_token": "é"}),
            ("https://untrusted.example.test", {"csrf_token": fields[0]}),
        ]:
            rejected = await client.post(endpoint, headers={"Origin": origin}, data=data)
            assert rejected.status_code == 403
        accepted = await client.post(
            endpoint, headers={"Origin": ORIGIN}, data={"csrf_token": fields[0]}
        )
        assert accepted.status_code == 200, accepted.text


async def test_me_checks_the_deletion_proof_only_when_the_browser_holds_one(
    client_factory, app, session, monkeypatch
):
    from sqlalchemy import event

    configure(monkeypatch)
    async with client_factory(
        auth_backend="native", ai_enabled=False, skip_auth_overrides=True
    ) as client:
        _, csrf = await signin(client, app)
        statements = []
        engine = app.state.identity_factory.kw["bind"].sync_engine
        event.listen(engine, "before_cursor_execute", lambda *args: statements.append(args[2]))
        me = (await client.get("/auth/v1/me")).json()
        assert me["capabilities"]["deletion_authorized"] is False
        assert not any("account_delete_authorizations" in sql for sql in statements)
        proof = (
            await client.post(
                "/auth/v1/account/delete-authorization", headers=csrf, json={"password": PASSWORD}
            )
        ).json()["proof"]
        client.cookies.set("__Host-quire-session-delete", proof)
        me = (await client.get("/auth/v1/me")).json()
        assert me["capabilities"]["deletion_authorized"] is True


async def test_a_failed_provider_sign_in_goes_back_to_the_reader(
    client_factory, app, session, monkeypatch
):
    issuer = "https://identity.example.test/application/o/quinio/"
    configure(monkeypatch, oidc_issuer=issuer, oidc_client_id="quinio")
    up = [True]

    def provider(request):
        if not up[0] or not request.url.path.endswith("openid-configuration"):
            return httpx.Response(503)
        return httpx.Response(
            200,
            json={
                "issuer": issuer,
                "authorization_endpoint": "https://identity.example.test/authorize",
                "token_endpoint": "https://identity.example.test/token",
                "jwks_uri": "https://identity.example.test/jwks",
            },
        )

    page = {"Accept": "text/html,application/xhtml+xml"}
    reader, account = "/auth/v1/oidc/start?destination=quire", "/auth/v1/oidc/start"
    async with (
        client_factory(auth_backend="native", ai_enabled=False, skip_auth_overrides=True) as client,
        httpx.AsyncClient(transport=httpx.MockTransport(provider)) as provider_client,
    ):
        client.base_url = httpx.URL(ORIGIN)
        app.state.oidc_client._http = provider_client

        async def fail(start, answer, headers):
            response = await client.get(start, headers=headers)
            state = parse_qs(urlsplit(response.headers["location"]).query)["state"][0]
            return await client.get(
                f"/auth/v1/oidc/callback?state={state}{answer}", headers=headers
            )

        cancelled = await fail(reader, "&error=access_denied", page)
        assert cancelled.status_code == 303
        assert cancelled.headers["location"] == ORIGIN + "/quire/?signin=cancelled"
        assert cancelled.headers["cache-control"] == "no-store"
        broken = await fail(reader, "&code=synthetic", page)
        assert broken.headers["location"] == ORIGIN + "/quire/?signin=unavailable"
        late = await client.get("/auth/v1/oidc/callback?code=synthetic&state=gone", headers=page)
        assert late.headers["location"] == ORIGIN + "/quire/?signin=expired"
        # The account page's sign-in and callers that want JSON keep the JSON.
        for start, headers in ((account, page), (reader, {"Accept": "application/json"})):
            refused = await fail(start, "&error=access_denied", headers)
            assert (refused.status_code, refused.json()["detail"]) == (401, "invalid_oidc_login")
        up[0] = False
        down = await client.get(reader, headers=page)
        assert down.headers["location"] == ORIGIN + "/quire/?signin=unavailable"
        assert (await client.get(account, headers=page)).status_code == 503


async def test_the_status_page_tells_a_native_account_what_to_do(
    client_factory, app, session, monkeypatch
):
    configure(monkeypatch)
    page = {"Accept": "text/html"}
    async with client_factory(
        auth_backend="native", ai_enabled=False, admin_users="native:0", skip_auth_overrides=True
    ) as client:
        client.base_url = httpx.URL(ORIGIN)
        signed_out = await client.get("/quinio-admin", headers=page)
        script = await client.get("/quinio-admin")
        client.cookies.set("__Host-quire-session", "an-old-session")
        old_session = await client.get("/quinio-admin", headers=page)
        client.cookies.clear()
        me, _ = await signin(client, app)
        refused = await client.get("/quinio-admin", headers=page)
    for answer in (signed_out, old_session):
        assert answer.status_code == 401
        assert '<a href="/quire/">Sign in to Quinio</a>' in answer.text
        assert answer.headers["content-security-policy"].startswith("default-src 'none'")
    assert script.status_code == 401 and set(script.json()) == {"detail"}
    assert refused.status_code == 403
    assert f"<code>{me['user']['id']}</code>" in refused.text
    assert "QUINIO_SERVER_ADMIN_USERS" in refused.text


async def test_signing_in_does_not_wait_for_a_slow_request_of_another_device(
    client_factory, app, session, monkeypatch
):
    """Every request holds the account open with a shared lock until it is
    answered, and an insight can take two minutes."""
    configure(monkeypatch)
    async with client_factory(
        auth_backend="native", ai_enabled=False, skip_auth_overrides=True
    ) as client:
        _, proof = await signin(client, app)
        ticket = (await client.post("/auth/v1/pairing", headers=proof)).json()["ticket"]
        login = {"email": "synthetic-browser@example.test", "password": PASSWORD}
        async with app.state.identity_factory() as slow:
            await slow.execute(select(NativeUser).with_for_update(read=True))
            for path, body in (
                ("/auth/v1/login", login),
                ("/auth/v1/browser/login", login),
                ("/auth/v1/pairing/exchange", {"ticket": ticket}),
            ):
                answer = await asyncio.wait_for(
                    client.post(path, headers={"Origin": ORIGIN}, json=body), 2
                )
                assert answer.status_code == 200, (path, answer.text)


async def test_an_account_closed_during_sign_in_gets_no_session(
    client_factory, app, session, monkeypatch
):
    configure(monkeypatch)
    async with client_factory(
        auth_backend="native", ai_enabled=False, skip_auth_overrides=True
    ) as client:
        await signin(client, app)
        sessions = select(func.count()).select_from(NativeSession)
        before = await session.scalar(sessions)
        async with app.state.identity_factory() as closing:
            user = (await closing.execute(select(NativeUser).with_for_update())).scalar_one()
            signing_in = asyncio.create_task(
                client.post(
                    "/auth/v1/login",
                    json={"email": "synthetic-browser@example.test", "password": PASSWORD},
                )
            )
            # The password is right and the account still looks open, so the
            # sign-in gets as far as waiting for this lock.
            with pytest.raises(TimeoutError):
                await asyncio.wait_for(asyncio.shield(signing_in), 1)
            user.closed_at = datetime.now(UTC)
            await closing.commit()
        assert (await signing_in).status_code == 401
        assert await session.scalar(sessions) == before


async def test_a_new_session_clears_the_ones_that_ended_long_ago(
    client_factory, app, session, monkeypatch
):
    configure(monkeypatch)
    now = datetime.now(UTC)
    async with client_factory(
        auth_backend="native", ai_enabled=False, skip_auth_overrides=True
    ) as client:
        _, proof = await signin(client, app)
        user_id = await session.scalar(select(NativeUser.id))
        other = await app.state.auth_backend.register(email="o@example.test", password=PASSWORD)

        async def add_ended():
            async with app.state.identity_factory() as write:
                for owner, name, expires, revoked in (
                    (user_id, "expired", now - timedelta(days=31), None),
                    (user_id, "revoked", now + timedelta(days=1), now - timedelta(days=31)),
                    (user_id, "yesterday", now + timedelta(days=1), now - timedelta(days=1)),
                    (other, "other-reader", now - timedelta(days=31), None),
                ):
                    await write.merge(
                        NativeSession(
                            token_hash=name, user_id=owner, expires_at=expires, revoked_at=revoked
                        )
                    )
                await write.commit()

        login = {"email": "synthetic-browser@example.test", "password": PASSWORD}
        ticket = (await client.post("/auth/v1/pairing", headers=proof)).json()["ticket"]
        for path, body in (
            ("/auth/v1/login", login),
            ("/auth/v1/pairing/exchange", {"ticket": ticket}),
        ):
            await add_ended()
            assert (await client.post(path, json=body)).status_code == 200
            left = set(await session.scalars(select(NativeSession.token_hash)))
            assert left & {"expired", "revoked", "yesterday", "other-reader"} == {
                "yesterday",
                "other-reader",
            }, path


async def test_too_many_pairing_codes_say_when_the_oldest_expires(
    client_factory, app, session, monkeypatch
):
    configure(monkeypatch)
    async with client_factory(
        auth_backend="native", ai_enabled=False, skip_auth_overrides=True
    ) as client:
        _, proof = await signin(client, app)
        for _ in range(10):
            assert (await client.post("/auth/v1/pairing", headers=proof)).status_code == 200
        refused = await client.post("/auth/v1/pairing", headers=proof)
        assert (refused.status_code, refused.json()) == (429, {"detail": "pairing_rate_limited"})
        assert 100 < int(refused.headers["retry-after"]) <= 120


async def test_health_answers_a_browser_whose_session_is_gone(
    client_factory, app, session, monkeypatch
):
    configure(monkeypatch)
    async with client_factory(
        auth_backend="native", ai_enabled=False, skip_auth_overrides=True
    ) as client:
        client.base_url = httpx.URL(ORIGIN)
        for path in ("/health", "/readyz"):
            plain = await client.get(path)
            stale = await client.get(
                path, headers={"Cookie": app.state.identity_settings.cookie_name + "=" + "x" * 43}
            )
            assert (stale.status_code, stale.json()) == (plain.status_code, plain.json())
            assert stale.status_code != 401


async def test_a_refused_statement_does_not_print_what_it_carried(client_factory, app, session):
    async with client_factory(auth_backend="native", ai_enabled=False, skip_auth_overrides=True):
        async with app.state.identity_factory() as failing:
            with pytest.raises(DBAPIError) as refused:
                await failing.execute(
                    text("SELECT CAST(:quote AS text), CAST(:number AS integer)"),
                    {"quote": "a private quote", "number": "not a number"},
                )
    assert "a private quote" not in str(refused.value)
    assert "hide_parameters" in str(refused.value)


async def test_creating_an_account_says_what_went_wrong(
    client_factory, app, session, postgres_url, monkeypatch, capsys
):
    from scripts import create_native_account

    async with client_factory(auth_backend="native", ai_enabled=False):
        await create_native_account.create("reader@example.test", PASSWORD)
        assert "Created native:" in capsys.readouterr().out
        with pytest.raises(SystemExit, match="already has an account") as taken:
            await create_native_account.create("Reader@example.test", PASSWORD)

        closed = make_url(postgres_url).set(host="127.0.0.1", port=1)
        monkeypatch.setenv(
            "QUINIO_SERVER_DATABASE_URL", closed.render_as_string(hide_password=False)
        )
        get_settings.cache_clear()
        with pytest.raises(SystemExit, match="database cannot be reached") as unreachable:
            await create_native_account.create("second@example.test", PASSWORD)
    for failure in (taken, unreachable):
        assert "argon2" not in str(failure.value)
