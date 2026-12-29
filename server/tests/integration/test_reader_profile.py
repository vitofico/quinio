"""Integration tests for pr-α — Reader Profile substrate.

Covers:
 * `_compute_reader_stats` deterministic results.
 * `pick_priority` regression (REJECT (e)) — metadata-id beats content-hash
   even when both candidates share the same tie value on a naive
   `(metadata_id IS NOT NULL) DESC` ordering.
 * `GET /ai/v1/profile` cache-only semantics: 404 missing, 200 present,
   200 even for opted-out callers (no opt-in gate on the read endpoint).
 * `POST /ai/v1/profile/refresh` daily cap follows
   `QUINIO_SERVER_AI_PROFILE_REFRESH_DAILY_LIMIT`, with 0 turning it off.
 * Terminal-state invariant: DB check constraint, push write path clears
   the opposite flag, push preserves percent on the abandon transition,
   pull defensive read drops `abandoned_at` when both are set on a
   corrupt row.
 * Server LWW guard drops stale client_updated_at on abandon push.
 * `input_fingerprint` column is VARCHAR(16) — width violation on >16.
"""

from __future__ import annotations

import base64
import json
import logging
import uuid
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace
from typing import Any, cast

import httpx
import pytest
from sqlalchemy import inspect, select, text
from sqlalchemy.exc import DBAPIError, IntegrityError
from sqlalchemy.ext.asyncio import async_sessionmaker

from quinio_server.api.ai_schemas import (
    AuthorCount,
    ReaderProfilePayload,
    ReaderStats,
)
from quinio_server.core.ai.client import AIClient, ProviderUnreachable
from quinio_server.core.ai.health_state import AiHealthState
from quinio_server.core.ai.profile import (
    _build_in_library_candidates,
    _compute_extended_stats,
    _themes_by_book,
)
from quinio_server.core.ai.service import (
    InsightOrchestrator,
    ProfileGenerationError,
    _compute_reader_stats,
)
from quinio_server.db.models import (
    AIUsageDaily,
    BookInsight,
    BookTheme,
    Document,
    LibraryItem,
    Progress,
    ReaderProfile,
    UserAIPreference,
)

pytestmark = [
    pytest.mark.requires_ai,
    pytest.mark.requires_progress,
    pytest.mark.ci_lane("full"),
]


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------


def _basic_header(user: str, password: str = "p") -> dict[str, str]:
    return {"Authorization": "Basic " + base64.b64encode(f"{user}:{password}".encode()).decode()}


async def _seed_library_item(
    session,
    *,
    user_id: str,
    metadata_id: str | None,
    content_hash: str,
    title: str = "T",
    authors: list[str] | None = None,
) -> LibraryItem:
    item = LibraryItem(
        user_id=user_id,
        metadata_id=metadata_id,
        content_hash=content_hash,
        title=title,
        authors=authors or [],
    )
    session.add(item)
    await session.flush()
    return item


async def _seed_document(
    session,
    *,
    user_id: str,
    metadata_id: str | None,
    content_hash: str,
) -> Document:
    doc = Document(user_id=user_id, metadata_id=metadata_id, content_hash=content_hash)
    session.add(doc)
    await session.flush()
    return doc


async def _seed_progress(
    session,
    *,
    document_pk: int,
    percent: float = 0.0,
    finished: bool = False,
    abandoned: bool = False,
    when: datetime | None = None,
) -> Progress:
    when = when or datetime.now(UTC)
    p = Progress(
        document_pk=document_pk,
        locator="{}",
        percent=percent,
        client_updated_at=when,
        finished_at=when if finished else None,
        abandoned_at=when if abandoned else None,
    )
    session.add(p)
    await session.flush()
    return p


async def _seed_insight(
    session,
    *,
    metadata_id: str | None,
    content_hash: str,
    themes: list[tuple[str, float]] | None = None,
) -> BookInsight:
    row = BookInsight(
        metadata_id=metadata_id,
        content_hash=content_hash,
        model_id="test-model",
        prompt_version="t1",
        tone="neutral",
        language="auto",
        sources_used=[],
        payload={"schema_version": 4, "intro": "i", "confidence": "low"},
        sources=[],
        generated_by="test",
    )
    session.add(row)
    await session.flush()
    for theme, confidence in themes or []:
        session.add(BookTheme(book_insight_id=row.id, theme=theme, confidence=confidence))
    await session.flush()
    return row


# ---------------------------------------------------------------------------
# _compute_reader_stats
# ---------------------------------------------------------------------------


async def test_compute_reader_stats_fixture(session):
    """5 books: 3 finished, 1 abandoned (60%), 1 in-progress (30%). One book
    has theme `noir`, two books have theme `dystopia` (one finished, one
    not). One book has theme `noir` and is finished. Two books by Le Guin,
    one by Stross.
    """
    user = "alice"
    # 5 books, deterministic content_hashes
    books = [
        # (content_hash, metadata_id, authors, finished, abandoned, percent, themes)
        ("h1", "m1", ["Le Guin"], True, False, 1.0, [("noir", 1.0)]),
        ("h2", "m2", ["Le Guin"], True, False, 1.0, [("dystopia", 1.0)]),
        ("h3", "m3", ["Stross"], True, False, 1.0, [("dystopia", 1.0)]),
        ("h4", "m4", ["Wells"], False, True, 0.6, []),  # abandoned at 60%
        ("h5", "m5", ["Verne"], False, False, 0.3, []),
    ]
    # Sentinel: book h2 is dystopia AND finished, h3 is dystopia AND finished.
    # We want a non-100% finish-rate on at least one theme. Change h3 so
    # it has dystopia but is NOT finished.
    books = [
        ("h1", "m1", ["Le Guin"], True, False, 1.0, [("noir", 1.0)]),
        ("h2", "m2", ["Le Guin"], True, False, 1.0, [("dystopia", 1.0)]),
        ("h3", "m3", ["Stross"], False, False, 0.5, [("dystopia", 1.0)]),
        ("h4", "m4", ["Wells"], False, True, 0.6, []),
        ("h5", "m5", ["Verne"], False, False, 0.3, []),
    ]
    for ch, mid, authors, finished, abandoned, percent, themes in books:
        await _seed_library_item(
            session,
            user_id=user,
            metadata_id=mid,
            content_hash=ch,
            authors=authors,
        )
        doc = await _seed_document(session, user_id=user, metadata_id=mid, content_hash=ch)
        # Only seed Progress if the book has any progress (h5 has 30%).
        # Books with no progress row never appear in counts.
        if finished or abandoned or percent > 0:
            await _seed_progress(
                session,
                document_pk=doc.pk,
                percent=percent,
                finished=finished,
                abandoned=abandoned,
            )
        if themes:
            await _seed_insight(
                session,
                metadata_id=mid,
                content_hash=ch,
                themes=themes,
            )

    stats = await _compute_reader_stats(session, user)

    assert stats.total_books == 5
    assert stats.finished_count == 2  # h1, h2
    assert stats.in_progress_count == 2  # h3 (50%), h5 (30%)
    assert stats.abandoned_count == 1  # h4
    assert stats.avg_session_minutes is None
    # noir: 1 book, finished. dystopia: 2 books, 1 finished -> 0.5.
    assert stats.finish_rate_by_theme == {"noir": 1.0, "dystopia": 0.5}
    # Le Guin: 2, Stross: 1, Wells: 1, Verne: 1.
    assert stats.most_read_authors[:1] == [AuthorCount(name="Le Guin", count=2)]
    names = {a.name for a in stats.most_read_authors}
    assert "Le Guin" in names and "Stross" in names
    # pr-β / Lock #15: counted in _compute_reader_stats. Fixture has 3
    # books with v4 themed insights (h1, h2, h3).
    assert stats.books_with_themes_count == 3


async def test_compute_reader_stats_pick_priority_regression(session):
    """REJECT (e) regression: `pick_priority` MUST pick the metadata-id match.

    The library_item has metadata_id="m-A" and content_hash="h-X".
    Two BookInsight rows:
      - Row A: metadata_id="m-B" (different), content_hash="h-X"
               (matches via content). Theme `alpha`, finished_at set later.
      - Row B: metadata_id="m-A" (matches via metadata), content_hash="h-Y"
               (different). Theme `beta`, NOT finished.

    Under the correct `pick_priority` (case expression):
      - Row B wins because its metadata_id matches the library item's.
      - finish_rate_by_theme contains `beta` only.

    Under the WRONG naive ordering `(metadata_id IS NOT NULL) DESC` both
    rows tie (both have non-null metadata_id), so order falls back to
    `generated_at DESC` — Row B happens to be older, so Row A wins,
    `alpha` appears, and `beta` does not. This test FAILS under the bug.
    """
    user = "bob"
    await _seed_library_item(
        session,
        user_id=user,
        metadata_id="m-A",
        content_hash="h-X",
        authors=["Z"],
    )
    # Book is not finished (we just want to assert pick selects Row B).
    await _seed_document(session, user_id=user, metadata_id="m-A", content_hash="h-X")
    # Row A generated LATER so naive ordering picks it.
    await _seed_insight(
        session,
        metadata_id="m-B",
        content_hash="h-X",
        themes=[("alpha", 1.0)],
    )
    # Bump Row A generated_at to be max.
    row_a = (
        await session.execute(select(BookInsight).where(BookInsight.metadata_id == "m-B"))
    ).scalar_one()
    row_a.generated_at = datetime.now(UTC) + timedelta(days=1)
    # Row B - metadata match, earlier generated_at.
    await _seed_insight(
        session,
        metadata_id="m-A",
        content_hash="h-Y",
        themes=[("beta", 1.0)],
    )
    await session.flush()

    # Mark the picked book finished so finish_rate is computable.
    # We don't have a Progress row yet — book is in-progress (no progress at all).
    # finish_rate counts a theme as long as the picked insight exists; the
    # finish ratio uses the LEFT JOIN to Progress, so unfinished books still
    # appear in the denominator. Picked theme = `beta` only.
    stats = await _compute_reader_stats(session, user)
    assert "beta" in stats.finish_rate_by_theme
    assert "alpha" not in stats.finish_rate_by_theme


async def test_the_most_common_themes_are_reported(session):
    themes = [[t] for t in "abcdefghijkl"] + [["war"]] * 5
    for i, names in enumerate(themes):
        await _seed_library_item(
            session, user_id="alice", metadata_id=f"m{i}", content_hash=f"h{i}"
        )
        await _seed_insight(
            session,
            metadata_id=f"m{i}",
            content_hash=f"h{i}",
            themes=[(name, 1.0) for name in names],
        )
    stats = await _compute_reader_stats(session, "alice")
    assert sorted(stats.finish_rate_by_theme) == [*"abcdefghi", "war"]


# ---------------------------------------------------------------------------
# What the profile prompt is built from
# ---------------------------------------------------------------------------

ALICE = SimpleNamespace(subject="alice", tenant_id="local", auth_mode="basic")


async def _seed_book(session, key: str, *, metadata_id=None, author="Someone", **progress) -> None:
    await _seed_library_item(
        session,
        user_id="alice",
        metadata_id=metadata_id,
        content_hash=key,
        title=f"Title {key}",
        authors=[author],
    )
    if progress:
        doc = await _seed_document(
            session, user_id="alice", metadata_id=metadata_id, content_hash=key
        )
        await _seed_progress(session, document_pk=doc.pk, **progress)


async def test_only_books_still_to_be_read_are_offered_from_the_library(session):
    await _seed_book(session, "unread")
    await _seed_book(session, "begun", metadata_id="m-begun", percent=0.4)
    await _seed_book(session, "finished", percent=1.0, finished=True)
    await _seed_book(session, "given-up", percent=0.2, abandoned=True)
    await _seed_book(session, "read", metadata_id="m-read", percent=1.0, finished=True)
    offered = await _build_in_library_candidates(session, ALICE, limit=30)
    assert {c.content_hash for c in offered} == {"unread", "begun"}
    assert len(await _build_in_library_candidates(session, ALICE, limit=1)) == 1


async def test_a_book_without_an_identifier_keeps_its_themes(session):
    await _seed_book(session, "h1")
    themes = [("war", 1.0), ("art", 0.6), ("aging", 1.0), ("doubt", 0.4), ("exile", 1.0)]
    await _seed_insight(session, metadata_id=None, content_hash="h1", themes=themes)
    assert await _themes_by_book(session, ALICE) == {"h1": ["aging", "exile", "war", "art"]}


async def test_discovery_starts_from_the_authors_the_reader_finishes(session):
    for i in range(5):
        await _seed_book(session, f"unread{i}", author="Unread Author")
    for i in range(2):
        await _seed_book(session, f"read{i}", author="Read Author", percent=1.0, finished=True)
    stats = await _compute_extended_stats(session, ALICE)
    assert stats.top_author_names == ["Read Author", "Unread Author"]
    assert [a.name for a in stats.public.most_read_authors] == ["Unread Author", "Read Author"]


# ---------------------------------------------------------------------------
# A refresh among the other model calls
# ---------------------------------------------------------------------------


class _Profiler:
    """A model that counts the connections in use while it writes."""

    def __init__(self, engine) -> None:
        self.engine = engine
        self.held: list[int] = []
        self.fails: Exception | None = None

    async def chat_structured(self, *, system, user, schema, timeout_s):
        self.held.append(self.engine.pool.checkedout())
        if self.fails:
            raise self.fails
        return schema.model_validate({"narrative": "n", "confidence": "low"})


class _Month:
    def __init__(self) -> None:
        self.used = 0

    async def reserve(self, user_id):
        self.used += 1
        return datetime.now(UTC).date().replace(day=1)

    async def release(self, user_id, month):
        self.used -= 1


@pytest.fixture
def refresh(engine):
    """An orchestrator with one model slot, and a refresh of Alice's profile on it."""

    async def permitted(session, user_id, task):
        await session.execute(text("SELECT 1"))

    orch = InsightOrchestrator(
        ai=_Profiler(engine),
        retriever_factory=lambda s: cast(Any, None),
        sources_enabled=("openlibrary",),
        model_id="m",
        prompt_version="t1",
        max_concurrency=1,
        ai_timeout_s=5.0,
        health_state=AiHealthState(),
        monthly_policy=_Month(),
        permission_check=permitted,
    )
    tokens = []

    async def acquire():
        tokens.append(1)

    orch._bucket.acquire = acquire

    async def run():
        async with async_sessionmaker(engine, expire_on_commit=False)() as own:
            return await orch.refresh_profile(principal=ALICE, session=own)

    return SimpleNamespace(orch=orch, run=run, tokens=tokens)


async def test_a_refresh_counts_in_the_rate_limit_and_holds_no_connection(session, refresh):
    await session.commit()
    assert (await refresh.run()).stats.finished_count == 0
    assert refresh.tokens == []

    await _seed_book(session, "h1", percent=1.0, finished=True)
    await session.commit()
    assert (await refresh.run()).narrative == "n"
    assert refresh.tokens == [1]
    assert refresh.orch.ai.held == [0]
    assert refresh.orch._monthly_policy.used == 1
    assert (await refresh.orch._health.snapshot()).provider_reachable is True


async def test_a_refresh_the_provider_fails_shows_on_the_status_page(session, refresh, caplog):
    await _seed_book(session, "h1", percent=1.0, finished=True)
    await session.commit()
    refresh.orch.ai.fails = ProviderUnreachable("down")
    with pytest.raises(ProfileGenerationError):
        await refresh.run()
    health = await refresh.orch._health.snapshot()
    assert health.provider_reachable is False
    assert health.last_failure_class == "ProviderUnreachable"
    assert refresh.orch._monthly_policy.used == 0


@pytest.mark.parametrize("step", ["_list_finished", "_build_reading_history_digest"])
async def test_a_refresh_that_breaks_on_the_server_is_given_back(
    session, refresh, monkeypatch, step
):
    await _seed_book(session, "h1", percent=1.0, finished=True)
    await session.commit()

    def broken(*args, **kwargs):
        raise RuntimeError(step)

    monkeypatch.setattr(f"quinio_server.core.ai.service.{step}", broken)
    with pytest.raises(RuntimeError, match=step):
        await refresh.run()
    assert refresh.orch._monthly_policy.used == 0
    assert refresh.orch.ai.held == []


async def test_discovery_leaves_the_model_slot_to_other_readers(session, refresh):
    await _seed_book(session, "h1", percent=1.0, finished=True)
    await session.commit()
    slots = []

    class Bibliography:
        async def author_bibliography(self, name):
            slots.append(refresh.orch._sem.locked())
            return []

    refresh.orch._profile_retriever_factory = lambda s: Bibliography()
    await refresh.run()
    assert slots == [False]


# ---------------------------------------------------------------------------
# GET /ai/v1/profile
# ---------------------------------------------------------------------------


async def test_get_profile_404_when_missing(client_factory, configure_ai, app, session):
    _ = session
    async with client_factory(ai_enabled=True, ai_base_url="http://x", ai_model="m") as client:
        configure_ai(app, {"schema_version": 4, "intro": "ok", "confidence": "low"})
        r = await client.get("/ai/v1/profile", headers=_basic_header("alice"))
    assert r.status_code == 404
    assert r.json()["detail"] == "no_profile"


async def test_get_profile_200_when_present(client_factory, configure_ai, app, session):
    """Insert a reader_profiles row directly (no orchestrator yet) and
    assert the envelope round-trips field-for-field.
    """
    async with client_factory(ai_enabled=True, ai_base_url="http://x", ai_model="m") as client:
        configure_ai(app, {"schema_version": 4, "intro": "ok", "confidence": "low"})

        payload = ReaderProfilePayload(
            schema_version=1,
            stats=ReaderStats(
                total_books=4,
                finished_count=2,
                in_progress_count=1,
                abandoned_count=1,
                avg_session_minutes=None,
                finish_rate_by_theme={"noir": 0.5},
                most_read_authors=[AuthorCount(name="X", count=2)],
                books_with_themes_count=3,
            ),
            narrative="hello",
            in_library_recommendations=[],
            discovery_recommendations=[],
            confidence="medium",
        )
        session.add(
            ReaderProfile(
                tenant_id="local",
                subject="alice",
                payload=payload.model_dump(),
                schema_version=1,
                model_id="test-model",
                prompt_version="0",
                input_fingerprint=None,
            )
        )
        await session.commit()

        r = await client.get("/ai/v1/profile", headers=_basic_header("alice"))
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["schema_version"] == 1
    assert body["model_id"] == "test-model"
    assert body["prompt_version"] == "0"
    assert body["input_fingerprint"] is None
    assert body["payload"]["narrative"] == "hello"
    assert body["payload"]["confidence"] == "medium"
    assert body["payload"]["stats"]["books_with_themes_count"] == 3
    assert body["payload"]["stats"]["finish_rate_by_theme"] == {"noir": 0.5}
    assert body["payload"]["stats"]["most_read_authors"] == [{"name": "X", "count": 2}]


async def test_refresh_profile_returns_envelope_shape(client_factory, configure_ai, app, session):
    """``POST /ai/v1/profile/refresh`` MUST return the same envelope as
    ``GET /ai/v1/profile`` (``ReaderProfileResponse``).

    This regression guards against a previous shape mismatch where the
    POST returned only the raw ``ReaderProfilePayload`` while the Android
    client decoded the wrapped envelope, causing every real refresh to
    fail client-side. The low-data short-circuit (0 finished books) is
    exercised here so no LLM call is needed and the assertion focuses on
    the envelope wrapper, not the orchestrator internals.
    """
    async with client_factory(ai_enabled=True, ai_base_url="http://x", ai_model="m") as client:
        configure_ai(app, {"schema_version": 4, "intro": "ok", "confidence": "low"})

        # Opt-in is required by the handler.
        session.add(UserAIPreference(user_id="alice", ai_enabled=True))
        await session.commit()

        r = await client.post("/ai/v1/profile/refresh", headers=_basic_header("alice"))

    assert r.status_code == 200, r.text
    body = r.json()
    # Envelope fields (top-level, NOT under "payload").
    assert "payload" in body, "missing top-level `payload` — handler likely returns raw payload"
    assert "model_id" in body
    assert "prompt_version" in body
    assert "generated_at" in body
    # `schema_version` lives both top-level (envelope) and inside the
    # payload (Lock #15 compatibility surface).
    assert body["schema_version"] == body["payload"]["schema_version"]
    # Low-data short-circuit invariants — sanity-check the payload was
    # actually generated, not just an empty envelope.
    assert body["payload"]["stats"]["finished_count"] == 0
    assert body["payload"]["confidence"] == "low"
    # Envelope must include the fingerprint column when set (low-data
    # path still computes one).
    assert body["input_fingerprint"] is not None
    assert len(body["input_fingerprint"]) == 16


# ---------------------------------------------------------------------------
# Daily refresh cap follows QUINIO_SERVER_AI_PROFILE_REFRESH_DAILY_LIMIT
# ---------------------------------------------------------------------------


def _profile_transport(orch, transport: httpx.MockTransport) -> None:
    """Keep the real discovery and DB cache paths, replacing only external HTTP."""
    wired = orch._profile_retriever_factory

    def with_fake_openlibrary(s):
        retriever = wired(s)
        retriever._transport = transport
        return retriever

    if wired is not None:
        orch._profile_retriever_factory = with_fake_openlibrary


def _no_author_matches(request: httpx.Request) -> httpx.Response:
    assert request.url.path == "/search/authors.json"
    return httpx.Response(200, json={"docs": []})


def _answer_profile_calls(app) -> None:
    """Give the real profile orchestrator deterministic model and Open Library responses.

    ``configure_ai`` would replace the whole orchestrator, and with it the
    daily cap these tests are about, so the one ``create_app`` wired from the
    settings stays in place and only stops reaching for a real provider.
    """

    def handler(req: httpx.Request) -> httpx.Response:
        content = json.dumps({"narrative": "n", "confidence": "low"})
        return httpx.Response(
            200,
            json={"choices": [{"index": 0, "message": {"role": "assistant", "content": content}}]},
        )

    _profile_transport(app.state.ai_orchestrator, httpx.MockTransport(_no_author_matches))
    app.state.ai_orchestrator.ai = AIClient(
        base_url="http://fake/v1",
        api_key=None,
        model="test-model",
        transport=httpx.MockTransport(handler),
    )


async def _seed_refreshes_used_today(session, *, user_id: str, used: int) -> None:
    """An opted-in reader with one finished book and ``used`` refreshes spent
    today. Without a finished book the route takes the low-data path, which
    never checks the cap.
    """
    await _seed_library_item(
        session, user_id=user_id, metadata_id="m-cap", content_hash="h-cap", authors=["A"]
    )
    doc = await _seed_document(session, user_id=user_id, metadata_id="m-cap", content_hash="h-cap")
    await _seed_progress(session, document_pk=doc.pk, percent=1.0, finished=True)
    session.add(UserAIPreference(user_id=user_id, ai_enabled=True))
    session.add(AIUsageDaily(user_id=user_id, day=datetime.now(UTC).date(), profile_count=used))
    await session.commit()


async def test_refresh_profile_daily_cap_is_the_configured_limit(client_factory, app, session):
    """``create_app`` used to leave the setting out, so the cap stayed at the
    orchestrator's built-in 3 whatever the operator set.
    """
    async with client_factory(
        ai_enabled=True, ai_base_url="http://x", ai_model="m", ai_profile_refresh_daily_limit=5
    ) as client:
        _answer_profile_calls(app)
        await _seed_refreshes_used_today(session, user_id="alice", used=4)
        fifth = await client.post("/ai/v1/profile/refresh", headers=_basic_header("alice"))
        sixth = await client.post("/ai/v1/profile/refresh", headers=_basic_header("alice"))

    # Four used of five: the built-in 3 refused this one.
    assert fifth.status_code == 200, fifth.text
    assert sixth.status_code == 429, sixth.text
    assert sixth.json()["detail"]["limit"] == 5


async def test_refresh_profile_daily_limit_zero_turns_the_cap_off(client_factory, app, session):
    async with client_factory(
        ai_enabled=True, ai_base_url="http://x", ai_model="m", ai_profile_refresh_daily_limit=0
    ) as client:
        _answer_profile_calls(app)
        await _seed_refreshes_used_today(session, user_id="alice", used=50)
        r = await client.post("/ai/v1/profile/refresh", headers=_basic_header("alice"))

    assert r.status_code == 200, r.text


# ---------------------------------------------------------------------------
# Discovery: the Reader Profile looks up the top authors' works on Open Library
# ---------------------------------------------------------------------------


def _answer_profile_with_discovery(app) -> list[httpx.Request]:
    """Answer the profile call with one pick from the discovery candidates,
    and serve Open Library from a fake, keeping the retriever ``create_app``
    wired. Returns the list the fake records Open Library requests into.
    """

    def model(req: httpx.Request) -> httpx.Response:
        content = json.dumps(
            {
                "narrative": "n",
                "confidence": "low",
                "discovery_recommendations": [{"candidate_id": "dis-001", "rationale": "why"}],
            }
        )
        return httpx.Response(
            200,
            json={"choices": [{"index": 0, "message": {"role": "assistant", "content": content}}]},
        )

    seen: list[httpx.Request] = []

    def openlibrary(req: httpx.Request) -> httpx.Response:
        seen.append(req)
        if req.url.path == "/search/authors.json":
            return httpx.Response(200, json={"docs": [{"key": "OL1A", "name": "Ann Author"}]})
        if req.url.path == "/authors/OL1A/works.json":
            # The first work is the one the reader owns, so it must not be offered.
            entries = [
                {"title": "Owned Book", "key": "/works/OL1W"},
                {"title": "Unread Book", "key": "/works/OL2W"},
            ]
            return httpx.Response(200, json={"entries": entries})
        return httpx.Response(404)

    orch = app.state.ai_orchestrator
    orch.ai = AIClient(
        base_url="http://fake/v1",
        api_key=None,
        model="test-model",
        transport=httpx.MockTransport(model),
    )
    _profile_transport(orch, httpx.MockTransport(openlibrary))
    return seen


async def _seed_finished_book_by(session, *, user_id: str, author: str) -> None:
    await _seed_library_item(
        session,
        user_id=user_id,
        metadata_id="m-dis",
        content_hash="h-dis",
        title="Owned Book",
        authors=[author],
    )
    doc = await _seed_document(session, user_id=user_id, metadata_id="m-dis", content_hash="h-dis")
    await _seed_progress(session, document_pk=doc.pk, percent=1.0, finished=True)
    session.add(UserAIPreference(user_id=user_id, ai_enabled=True))
    await session.commit()


async def test_refresh_profile_offers_unread_works_by_top_authors(client_factory, app, session):
    """``create_app`` used to leave the discovery retriever out, so every
    profile came back with no discovery recommendations.
    """
    async with client_factory(ai_enabled=True, ai_base_url="http://x", ai_model="m") as client:
        seen = _answer_profile_with_discovery(app)
        await _seed_finished_book_by(session, user_id="alice", author="Ann Author")
        r = await client.post("/ai/v1/profile/refresh", headers=_basic_header("alice"))

    assert r.status_code == 200, r.text
    assert [req.url.params.get("q") for req in seen[:1]] == ["Ann Author"]
    recs = r.json()["payload"]["discovery_recommendations"]
    assert [(rec["title"], rec["author"]) for rec in recs] == [("Unread Book", "Ann Author")]
    assert recs[0]["source_type"] == "discovery_openlibrary"
    assert recs[0]["source_url"].endswith("/works/OL2W")


async def test_refresh_profile_skips_discovery_without_openlibrary(client_factory, app, session):
    """``QUINIO_SERVER_AI_SOURCES`` without ``openlibrary`` keeps the profile
    off Open Library too, as it does card retrieval.
    """
    async with client_factory(
        ai_enabled=True, ai_base_url="http://x", ai_model="m", ai_sources="wikipedia"
    ) as client:
        seen = _answer_profile_with_discovery(app)
        await _seed_finished_book_by(session, user_id="alice", author="Ann Author")
        r = await client.post("/ai/v1/profile/refresh", headers=_basic_header("alice"))

    assert r.status_code == 200, r.text
    assert seen == []
    assert r.json()["payload"]["discovery_recommendations"] == []


async def test_get_profile_200_when_opted_out(client_factory, configure_ai, app, session):
    """No opt-in gate on GET /profile — opted-out callers can still read
    their last generation (spec line 289 / brief line 42).
    """
    async with client_factory(ai_enabled=True, ai_base_url="http://x", ai_model="m") as client:
        configure_ai(app, {"schema_version": 4, "intro": "ok", "confidence": "low"})

        # Explicitly opt out.
        session.add(UserAIPreference(user_id="alice", ai_enabled=False))
        # Hand-insert a profile row.
        payload = ReaderProfilePayload(
            stats=ReaderStats(
                total_books=0,
                finished_count=0,
                in_progress_count=0,
                abandoned_count=0,
            )
        )
        session.add(
            ReaderProfile(
                tenant_id="local",
                subject="alice",
                payload=payload.model_dump(),
                schema_version=1,
                model_id="test-model",
                prompt_version="0",
                input_fingerprint=None,
            )
        )
        await session.commit()

        r = await client.get("/ai/v1/profile", headers=_basic_header("alice"))
    assert r.status_code == 200, r.text
    assert r.json()["payload"]["stats"]["total_books"] == 0


# ---------------------------------------------------------------------------
# Terminal-state invariant
# ---------------------------------------------------------------------------


async def test_check_constraint_rejects_both_terminal_states(session):
    doc = await _seed_document(session, user_id="alice", metadata_id="m-c", content_hash="h-c")
    now = datetime.now(UTC)
    bad = Progress(
        document_pk=doc.pk,
        locator="{}",
        percent=0.5,
        client_updated_at=now,
        finished_at=now,
        abandoned_at=now,
    )
    session.add(bad)
    with pytest.raises(IntegrityError) as excinfo:
        await session.flush()
    assert "ck_progress_abandoned_xor_finished" in str(excinfo.value)
    await session.rollback()


async def test_push_progress_finishing_clears_abandoned(app_under_test, cwa_users):
    user = f"user-{uuid.uuid4().hex[:8]}"
    cwa_users[user] = "pw"
    from httpx import ASGITransport, AsyncClient

    headers = _basic_header(user, "pw")
    now = datetime.now(UTC)
    later = now + timedelta(seconds=10)

    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test"
    ) as c:
        # First: push an abandoned row.
        r = await c.post(
            "/sync/v1/progress",
            json={
                "items": [
                    {
                        "document": {"metadata_id": None, "content_hash": "h-cf"},
                        "locator": "{}",
                        "percent": 0.6,
                        "client_updated_at": now.isoformat(),
                        "abandoned_at": now.isoformat(),
                    }
                ]
            },
            headers=headers,
        )
        assert r.status_code == 200, r.text

        # Then: push a finished update with later timestamp.
        r = await c.post(
            "/sync/v1/progress",
            json={
                "items": [
                    {
                        "document": {"metadata_id": None, "content_hash": "h-cf"},
                        "locator": "{}",
                        "percent": 1.0,
                        "client_updated_at": later.isoformat(),
                        "finished_at": later.isoformat(),
                        "abandoned_at": None,
                    }
                ]
            },
            headers=headers,
        )
        assert r.status_code == 200, r.text

        # Pull back and verify.
        r = await c.get(
            f"/sync/v1/progress?since={(now - timedelta(seconds=60)).isoformat()}",
            headers=headers,
        )
    assert r.status_code == 200
    items = r.json()["items"]
    assert len(items) == 1
    assert items[0]["finished_at"] is not None
    assert items[0]["abandoned_at"] is None


async def test_push_progress_abandoning_clears_finished_and_keeps_percent(
    app_under_test, cwa_users
):
    """Seed a finished row at 100%; push an abandoned event at 60% with a
    later timestamp. The row should be (finished_at=null, abandoned_at set,
    percent=0.6).
    """
    user = f"user-{uuid.uuid4().hex[:8]}"
    cwa_users[user] = "pw"
    from httpx import ASGITransport, AsyncClient

    headers = _basic_header(user, "pw")
    now = datetime.now(UTC)
    later = now + timedelta(seconds=10)

    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test"
    ) as c:
        r = await c.post(
            "/sync/v1/progress",
            json={
                "items": [
                    {
                        "document": {"metadata_id": None, "content_hash": "h-pk"},
                        "locator": "{}",
                        "percent": 1.0,
                        "client_updated_at": now.isoformat(),
                        "finished_at": now.isoformat(),
                    }
                ]
            },
            headers=headers,
        )
        assert r.status_code == 200, r.text
        r = await c.post(
            "/sync/v1/progress",
            json={
                "items": [
                    {
                        "document": {"metadata_id": None, "content_hash": "h-pk"},
                        "locator": "{}",
                        "percent": 0.6,
                        "client_updated_at": later.isoformat(),
                        "finished_at": None,
                        "abandoned_at": later.isoformat(),
                    }
                ]
            },
            headers=headers,
        )
        assert r.status_code == 200, r.text

        r = await c.get(
            f"/sync/v1/progress?since={(now - timedelta(seconds=60)).isoformat()}",
            headers=headers,
        )
    items = r.json()["items"]
    assert len(items) == 1
    assert items[0]["finished_at"] is None
    assert items[0]["abandoned_at"] is not None
    assert items[0]["percent"] == 0.6


async def test_pull_progress_defensive_read_when_both_set(
    app_under_test, cwa_users, session, engine, caplog
):
    """Insert a corrupt row directly with both flags set (bypassing the
    check constraint by temporarily dropping it). The pull endpoint must
    drop `abandoned_at` (finished wins) and emit a warning.

    The constraint is restored at the end of the test so downstream tests
    in the same session keep their invariants.
    """
    user = f"user-{uuid.uuid4().hex[:8]}"
    cwa_users[user] = "pw"
    from httpx import ASGITransport, AsyncClient

    headers = _basic_header(user, "pw")
    now = datetime.now(UTC)

    # Drop the check constraint, insert the corrupt row.
    await session.execute(
        text("ALTER TABLE progress DROP CONSTRAINT ck_progress_abandoned_xor_finished")
    )
    doc = await _seed_document(session, user_id=user, metadata_id=None, content_hash="h-corrupt")
    await _seed_progress(
        session,
        document_pk=doc.pk,
        percent=0.8,
        finished=True,
        abandoned=True,
        when=now,
    )
    await session.commit()

    try:
        caplog.set_level(logging.WARNING, logger="quinio_server.api.progress")
        async with AsyncClient(
            transport=ASGITransport(app=app_under_test), base_url="http://test"
        ) as c:
            r = await c.get(
                f"/sync/v1/progress?since={(now - timedelta(seconds=60)).isoformat()}",
                headers=headers,
            )
        assert r.status_code == 200
        items = r.json()["items"]
        assert len(items) == 1
        assert items[0]["finished_at"] is not None
        assert items[0]["abandoned_at"] is None
        assert any("terminal_state_both_set" in rec.message for rec in caplog.records)
    finally:
        # Delete the corrupt row, then restore the constraint so the
        # next test's autouse-truncate (and downstream invariants) work.
        async with engine.begin() as conn:
            await conn.execute(
                text("DELETE FROM progress WHERE document_pk = :pk"),
                {"pk": doc.pk},
            )
            await conn.execute(
                text(
                    "ALTER TABLE progress ADD CONSTRAINT "
                    "ck_progress_abandoned_xor_finished "
                    "CHECK (finished_at IS NULL OR abandoned_at IS NULL)"
                )
            )


async def test_push_stale_client_updated_at_dropped(app_under_test, cwa_users):
    """Server has a finished row at T2; client pushes abandoned at T1 < T2.
    The LWW guard keeps the existing finished state.
    """
    user = f"user-{uuid.uuid4().hex[:8]}"
    cwa_users[user] = "pw"
    from httpx import ASGITransport, AsyncClient

    headers = _basic_header(user, "pw")
    t1 = datetime.now(UTC)
    t2 = t1 + timedelta(seconds=10)

    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test"
    ) as c:
        # Push finished at T2.
        r = await c.post(
            "/sync/v1/progress",
            json={
                "items": [
                    {
                        "document": {"metadata_id": None, "content_hash": "h-stale"},
                        "locator": "{}",
                        "percent": 1.0,
                        "client_updated_at": t2.isoformat(),
                        "finished_at": t2.isoformat(),
                    }
                ]
            },
            headers=headers,
        )
        assert r.status_code == 200, r.text

        # Push stale abandoned at T1 < T2.
        r = await c.post(
            "/sync/v1/progress",
            json={
                "items": [
                    {
                        "document": {"metadata_id": None, "content_hash": "h-stale"},
                        "locator": "{}",
                        "percent": 0.5,
                        "client_updated_at": t1.isoformat(),
                        "abandoned_at": t1.isoformat(),
                    }
                ]
            },
            headers=headers,
        )
        assert r.status_code == 200, r.text
        body = r.json()
        assert body["results"][0]["status"] == "stale"

        # Pull and verify the finished state survived.
        r = await c.get(
            f"/sync/v1/progress?since={(t1 - timedelta(seconds=60)).isoformat()}",
            headers=headers,
        )
    items = r.json()["items"]
    assert len(items) == 1
    assert items[0]["finished_at"] is not None
    assert items[0]["abandoned_at"] is None


async def test_input_fingerprint_column_is_varchar_16(session, engine):
    """Verify the column is declared at length 16, and that an attempt to
    INSERT a 17-character value raises a width violation.
    """

    def _inspect(conn):
        ins = inspect(conn)
        cols = ins.get_columns("reader_profiles")
        return next(c for c in cols if c["name"] == "input_fingerprint")

    async with engine.connect() as conn:
        col = await conn.run_sync(_inspect)
    # Postgres reports VARCHAR(16) as a String type with length=16.
    assert getattr(col["type"], "length", None) == 16

    # Width violation.
    payload = {
        "schema_version": 1,
        "stats": {
            "total_books": 0,
            "finished_count": 0,
            "in_progress_count": 0,
            "abandoned_count": 0,
        },
    }
    bad = ReaderProfile(
        tenant_id="local",
        subject="bob",
        payload=payload,
        schema_version=1,
        model_id="m",
        prompt_version="0",
        input_fingerprint="0123456789abcdefX",  # 17 chars
    )
    session.add(bad)
    with pytest.raises(DBAPIError):
        await session.flush()
    await session.rollback()


# ---------------------------------------------------------------------------
# Language: the profile follows the reader's insight language
# ---------------------------------------------------------------------------


def _record_profile_prompts(app, *, suggest_first=False) -> list[str]:
    """Answer profile calls like ``_answer_profile_calls`` and record each
    user prompt the model was sent."""
    prompts: list[str] = []

    def handler(req: httpx.Request) -> httpx.Response:
        messages = json.loads(req.content)["messages"]
        prompts.append(next(m["content"] for m in messages if m["role"] == "user"))
        output: dict = {"narrative": "n", "confidence": "low"}
        if suggest_first:
            output["in_library_recommendations"] = [
                {"candidate_id": "lib-001", "rationale": "book"}
            ]
        content = json.dumps(output)
        return httpx.Response(
            200,
            json={"choices": [{"index": 0, "message": {"role": "assistant", "content": content}}]},
        )

    _profile_transport(app.state.ai_orchestrator, httpx.MockTransport(_no_author_matches))
    app.state.ai_orchestrator.ai = AIClient(
        base_url="http://fake/v1",
        api_key=None,
        model="test-model",
        transport=httpx.MockTransport(handler),
    )
    return prompts


async def test_refresh_profile_writes_in_the_app_language_by_default(client_factory, app, session):
    async with client_factory(ai_enabled=True, ai_base_url="http://x", ai_model="m") as client:
        prompts = _record_profile_prompts(app)
        await _seed_refreshes_used_today(session, user_id="alice", used=0)
        headers = _basic_header("alice") | {"Accept-Language": "it-IT,it;q=0.9,en;q=0.8"}
        r = await client.post("/ai/v1/profile/refresh", headers=headers)
        same = await client.get("/ai/v1/profile", headers=headers)
        other = await client.get(
            "/ai/v1/profile", headers=_basic_header("alice") | {"Accept-Language": "fr"}
        )
        unknown = await client.get("/ai/v1/profile", headers=_basic_header("alice"))

    assert r.status_code == 200, r.text
    assert "Italian (ISO 639-1: it)" in prompts[0]
    assert r.json()["payload"]["language"] == "it"
    assert r.json()["prompt_version"] == "3"
    assert same.status_code == 200, same.text
    # An app shown in French still reads it, and learns it is in Italian.
    assert other.status_code == 200
    assert other.json()["payload"]["language"] == "it"
    assert unknown.status_code == 200


async def test_refresh_profile_follows_a_chosen_insight_language(client_factory, app, session):
    async with client_factory(ai_enabled=True, ai_base_url="http://x", ai_model="m") as client:
        prompts = _record_profile_prompts(app)
        await _seed_refreshes_used_today(session, user_id="alice", used=0)
        pref = await session.get(UserAIPreference, "alice")
        pref.style = {"tone": "neutral", "language": "de"}
        await session.commit()
        headers = _basic_header("alice") | {"Accept-Language": "it"}
        r = await client.post("/ai/v1/profile/refresh", headers=headers)
        again = await client.get("/ai/v1/profile", headers=headers)

    assert r.status_code == 200, r.text
    assert "German (ISO 639-1: de)" in prompts[0]
    assert r.json()["payload"]["language"] == "de"
    assert again.status_code == 200


async def test_a_profile_from_before_languages_reads_as_english_in_any_app(
    client_factory, configure_ai, app, session
):
    async with client_factory(ai_enabled=True, ai_base_url="http://x", ai_model="m") as client:
        configure_ai(app, {"schema_version": 4, "intro": "ok", "confidence": "low"})
        payload = ReaderProfilePayload(
            stats=ReaderStats(
                total_books=1,
                finished_count=1,
                in_progress_count=0,
                abandoned_count=0,
                avg_session_minutes=None,
                finish_rate_by_theme={},
                most_read_authors=[],
                books_with_themes_count=0,
            ),
            narrative="An English narrative.",
        )
        session.add(
            ReaderProfile(
                tenant_id="local",
                subject="alice",
                payload=payload.model_dump(exclude={"language"}),
                schema_version=1,
                model_id="test-model",
                prompt_version="1",
                input_fingerprint=None,
            )
        )
        await session.commit()
        italian = await client.get(
            "/ai/v1/profile", headers=_basic_header("alice") | {"Accept-Language": "it"}
        )
        english = await client.get(
            "/ai/v1/profile", headers=_basic_header("alice") | {"Accept-Language": "en-GB"}
        )

    # Never hidden: an opted-out reader cannot refresh it, and two devices in
    # different languages would otherwise refresh the one profile in turn.
    assert italian.status_code == 200
    assert italian.json()["payload"]["language"] == "en"
    assert english.json()["payload"]["language"] == "en"


async def test_ratings_only_augment_existing_profile_titles_and_invalidate_cache(
    client_factory, app, session
):
    async with client_factory(ai_enabled=True, ai_base_url="http://x", ai_model="m") as client:
        prompts = _record_profile_prompts(app, suggest_first=True)
        alice, bob = _basic_header("alice"), _basic_header("bob")
        await _seed_refreshes_used_today(session, user_id="alice", used=0)
        await _seed_library_item(
            session,
            user_id="alice",
            metadata_id="candidate",
            content_hash="unread",
            title="For later",
        )
        await session.commit()

        async def rate(headers, key, stars, at):
            result = await client.post(
                "/library/v1/book-ratings",
                headers=headers,
                json={"ratings": [{"book_key": key, "stars": stars, "updated_at": at}]},
            )
            assert result.status_code == 200, result.text

        await rate(alice, "h-cap", 5, 1)
        await rate(alice, "unread", 1, 1)
        await rate(alice, "private-key", 3, 1)
        await rate(bob, "h-cap", 2, 1)
        assert not prompts
        refreshed = await client.post("/ai/v1/profile/refresh", headers=alice)
        assert refreshed.status_code == 200, refreshed.text
        assert refreshed.json()["payload"]["in_library_recommendations"] == []
        prompt = prompts[0]
        assert "private-key" not in prompt and "h-cap" not in prompt
        assert prompt.count("manual_stars") == 2
        data = json.loads(prompt[prompt.index("{") :])
        assert data["reading_history"]["finished"][0]["manual_stars"] == 5
        assert data["in_library_candidates"][0]["manual_stars"] == 1
        await rate(bob, "h-cap", 3, 2)
        await rate(alice, "h-cap", 1, 0)
        await rate(alice, "h-cap", 5, 2)
        await rate(alice, "private-key", 4, 2)
        assert (await client.get("/ai/v1/profile", headers=alice)).status_code == 200
        await rate(alice, "h-cap", None, 2)
        assert (await client.get("/ai/v1/profile", headers=alice)).status_code == 404
        assert len(prompts) == 1
        assert (await client.post("/ai/v1/profile/refresh", headers=alice)).status_code == 200
        assert prompts[1].count("manual_stars") == 1


async def test_clearing_rating_during_discovery_keeps_it_out_of_provider_prompt(
    client_factory, app, session, monkeypatch
):
    async with client_factory(ai_enabled=True, ai_base_url="http://x", ai_model="m") as client:
        await _seed_refreshes_used_today(session, user_id="alice", used=0)
        prompts = _record_profile_prompts(app)
        headers = _basic_header("alice")

        async def rate(stars, updated_at):
            response = await client.post(
                "/library/v1/book-ratings",
                headers=headers,
                json={"ratings": [{"book_key": "h-cap", "stars": stars, "updated_at": updated_at}]},
            )
            assert response.status_code == 200, response.text

        async def discovery(*args, **kwargs):
            await rate(None, 2)
            return []

        await rate(5, 1)
        monkeypatch.setattr("quinio_server.core.ai.service._build_discovery_seed", discovery)
        refreshed = await client.post("/ai/v1/profile/refresh", headers=headers)
        assert refreshed.status_code == 200, refreshed.text
        assert len(prompts) == 1
        assert "manual_stars" not in prompts[0]


async def test_inflight_profile_does_not_restore_stale_ratings(client_factory, app, session):
    async with client_factory(ai_enabled=True, ai_base_url="http://x", ai_model="m") as client:
        await _seed_refreshes_used_today(session, user_id="alice", used=0)
        headers = _basic_header("alice")

        async def handler(req):
            result = await client.post(
                "/library/v1/book-ratings",
                headers=headers,
                json={"ratings": [{"book_key": "h-cap", "stars": 4, "updated_at": 1}]},
            )
            assert result.status_code == 200
            content = json.dumps({"narrative": "outdated", "confidence": "low"})
            return httpx.Response(
                200,
                json={
                    "choices": [{"index": 0, "message": {"role": "assistant", "content": content}}]
                },
            )

        _profile_transport(app.state.ai_orchestrator, httpx.MockTransport(_no_author_matches))
        app.state.ai_orchestrator.ai = AIClient(
            base_url="http://fake/v1",
            api_key=None,
            model="test-model",
            transport=httpx.MockTransport(handler),
        )
        result = await client.post("/ai/v1/profile/refresh", headers=headers)
        assert result.status_code == 409, result.text
        assert result.json()["detail"] == "profile_ratings_changed"
        assert (await client.get("/ai/v1/profile", headers=headers)).status_code == 404
