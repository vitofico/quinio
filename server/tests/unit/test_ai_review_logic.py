"""Pure regression cases for ownership of AI inputs, matching, and bookkeeping."""

import asyncio
import gc
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace
from typing import Any
from unittest.mock import AsyncMock

import pytest
from fastapi import HTTPException

from quinio_server.api.ai import _permissions_from_pref, _require_opt_in, put_preferences
from quinio_server.api.ai_auth import AiPrincipal
from quinio_server.api.ai_schemas import (
    AiPermissions,
    Citation,
    DocumentIdentity,
    PreferencesBody,
    ReaderStats,
    _LLMRec,
)
from quinio_server.core.ai.matching import _matching_openlibrary_doc, _matching_wikipedia_pages
from quinio_server.core.ai.profile import (
    _build_reading_history_digest,
    _compute_input_fingerprint,
    _DiscoveryCandidate,
    _LibCandidate,
    _materialize_ai_suggested,
    _materialize_discovery_recs,
    _materialize_lib_recs,
    _ProgressRow,
)
from quinio_server.core.ai.retrieval import Retriever, _OpenLibraryMatch
from quinio_server.core.ai.service import InsightOrchestrator, QuotaExceeded
from quinio_server.db.models import UserAIPreference


def orchestrator(**kwargs):
    return InsightOrchestrator(
        ai=AsyncMock(),
        retriever_factory=lambda session: AsyncMock(),
        sources_enabled=(),
        model_id="fixture",
        prompt_version="5",
        max_concurrency=1,
        ai_timeout_s=1,
        **kwargs,
    )


async def test_idle_identity_and_profile_locks_are_reclaimed_after_waiters_leave():
    orch = orchestrator()
    first = await orch.lock_for("shared")
    entered = asyncio.Event()
    release = asyncio.Event()
    order = []

    async def hold():
        async with await orch.lock_for("shared"):
            order.append("first")
            entered.set()
            await release.wait()

    async def wait():
        async with await orch.lock_for("shared"):
            order.append("second")

    holder = asyncio.create_task(hold())
    await entered.wait()
    waiter = asyncio.create_task(wait())
    await asyncio.sleep(0)
    assert await orch.lock_for("shared") is first
    gc.collect()
    assert len(orch._locks) == 1
    release.set()
    await asyncio.gather(holder, waiter)
    assert order == ["first", "second"]
    del first
    for number in range(500):
        async with await orch.lock_for(str(number)):
            pass
        async with await orch._acquire_profile_lock(tenant_id="t", subject=str(number)):
            pass
    gc.collect()
    assert not orch._locks
    assert not orch._profile_locks


async def test_daily_counter_expiry_is_shared_with_provider_clones(monkeypatch):
    current = datetime(2026, 12, 11, tzinfo=UTC)

    class Clock(datetime):
        @classmethod
        def now(cls, tz=None):
            return cls.fromtimestamp(current.timestamp(), tz)

    monkeypatch.setattr("quinio_server.core.ai.service.datetime", Clock)
    orch = orchestrator()
    selected = orch.with_provider(ai=orch.ai, model_id="other", health_state=None)
    await orch.reserve_promote_budget(user_id="old", limit=1)
    with pytest.raises(QuotaExceeded):
        await selected.reserve_promote_budget(user_id="old", limit=1)
    current += timedelta(days=1)
    await selected.reserve_promote_budget(user_id="new", limit=1)
    assert orch._promote_counter is selected._promote_counter
    assert orch._promote_counter == {("new", current.date()): 1}


@pytest.mark.parametrize("task", ["profile", "discussion"])
async def test_metadata_only_permissions_do_not_enable_other_tasks(task):
    pref = UserAIPreference(
        user_id="reader",
        ai_enabled=True,
        permissions={"metadata": True, "profile": False, "discussion": False},
    )
    session: Any = SimpleNamespace(
        execute=AsyncMock(return_value=SimpleNamespace(scalar_one_or_none=lambda: pref))
    )
    assert await _require_opt_in(session, "reader") is pref
    with pytest.raises(HTTPException) as error:
        await _require_opt_in(session, "reader", task)
    assert error.value.detail == f"ai_{task}_not_opted_in"
    statement = session.execute.call_args.args[0]
    assert statement.get_execution_options()["populate_existing"] is True


async def test_legacy_preference_update_preserves_revoked_task_permissions():
    pref = UserAIPreference(
        user_id="reader",
        ai_enabled=True,
        provider_id=None,
        permissions={"metadata": True, "profile": False, "discussion": False},
    )
    session: Any = SimpleNamespace(
        execute=AsyncMock(return_value=SimpleNamespace(scalar_one_or_none=lambda: pref)),
        commit=AsyncMock(),
        refresh=AsyncMock(),
    )
    response = await put_preferences(
        PreferencesBody(ai_enabled=False), AiPrincipal("reader", "local", (), "basic"), session
    )
    assert response.ai_enabled is False
    assert response.permissions == AiPermissions(metadata=True, profile=False, discussion=False)
    assert _permissions_from_pref(UserAIPreference(permissions=None)) == AiPermissions()
    assert _permissions_from_pref(UserAIPreference(permissions="broken")) == AiPermissions(
        metadata=False,
        profile=False,
        discussion=False,
    )


async def test_revocation_while_waiting_for_provider_releases_budget_without_model_call():
    async def revoked(session, owner, task):
        assert (owner, task) == ("reader", "discussion")
        raise HTTPException(409, "ai_discussion_not_opted_in")

    orch = orchestrator(permission_check=revoked)
    orch._reserve_budget = AsyncMock(return_value="reservation")
    orch._refund_budget = AsyncMock()
    await orch._sem.acquire()
    request = asyncio.create_task(
        orch.generate_structured(
            None,
            kind="discuss",
            prompt_version="1",
            system="fixture",
            user="private",
            schema=dict,
            user_id="reader",
            tenant_id="local",
        )
    )
    await asyncio.sleep(0)
    orch._sem.release()
    with pytest.raises(HTTPException):
        await request
    orch.ai.chat_structured.assert_not_called()
    orch._refund_budget.assert_awaited_once_with(None, user_id="reader", reservation="reservation")


def test_profile_selection_and_digest_keep_trusted_fields_and_order():
    identity = DocumentIdentity(content_hash="hash")
    owned = _LibCandidate("lib-001", "m1", "hash", "Trusted title", "Trusted author", identity)
    proposal = _LLMRec(candidate_id="lib-001", title="Invented title", rationale="  why  ")
    selected = _materialize_lib_recs(
        [proposal], {owned.candidate_id: owned}, finished_metadata_ids=set()
    )
    assert [(r.title, r.author, r.rationale, r.owned_state) for r in selected] == [
        ("Trusted title", "Trusted author", "why", "owned_unread"),
    ]
    candidate = _DiscoveryCandidate(
        "dis-001",
        "Already Owned",
        "Writer",
        "/works/OL1W",
        "https://openlibrary.org/works/OL1W",
        None,
    )
    assert (
        _materialize_discovery_recs(
            [_LLMRec(candidate_id="dis-001", rationale="why")],
            {candidate.candidate_id: candidate},
            owned_metadata_ids=set(),
            owned_norm_pairs={("already owned", "writer")},
        )
        == []
    )
    assert _materialize_ai_suggested([_LLMRec(title="", author="Writer", rationale="why")]) == []
    digest = _build_reading_history_digest(
        finished=[_ProgressRow("m1", "hash", "Book", "Writer")],
        abandoned=[],
        in_progress=[],
        themes_by_metadata={"m1": ["a", "b", "c", "d", "e", "ignored"]},
    )
    assert digest == {
        "finished": [
            {
                "title": "Book",
                "author": "Writer",
                "themes": ["a", "b", "c", "d", "e"],
                "status": "finished",
            }
        ],
        "abandoned": [],
        "in_progress": [],
    }
    stats = ReaderStats(total_books=1, finished_count=1, in_progress_count=0, abandoned_count=0)
    assert (
        _compute_input_fingerprint(stats, library_items_count=1, latest_progress_updated_at=None)
        == "61671177c6a6d1de"
    )


@pytest.mark.parametrize(
    "title,author,docs,expected",
    [
        (
            "Emma",
            "Jane Austen",
            [
                {"key": "/works/OL1W", "title": "Emma", "author_name": ["Jane Austen"]},
                {"key": "/works/OL2W", "title": "Emma", "author_name": ["Another Writer"]},
            ],
            "/works/OL1W",
        ),
        (
            "Spice and Wolf, Vol. 14",
            "",
            [{"key": "/works/OL1W", "title": "Spice and Wolf, Vol. 1"}],
            None,
        ),
        (
            "Dune",
            "Frank Herbert",
            [
                {
                    "key": "/works/OL1W",
                    "title": "Dune (graphic novel)",
                    "author_name": ["Frank Herbert"],
                }
            ],
            None,
        ),
    ],
)
def test_source_matching_namesakes_volumes_and_adaptations(title, author, docs, expected):
    from quinio_server.core.ai.matching import _title_candidates

    match = _matching_openlibrary_doc(
        docs, title, _title_candidates(title), by_isbn=False, author=author
    )
    assert (match or {}).get("key") == expected


def test_wikipedia_matching_rejects_namesake_author():
    pages = [{"title": "Emma (novel)", "key": "wrong", "description": "A novel by Another Writer"}]
    assert _matching_wikipedia_pages(pages, ["Emma"], tried="Emma", author="Jane Austen") == []


async def test_source_provenance_never_claims_an_edition_from_work_search():
    fake_session: Any = None
    retriever = Retriever(session=fake_session)
    retriever._read_cache = AsyncMock(return_value=None)
    retriever._write_cache = AsyncMock()
    retriever._openlibrary_work = AsyncMock(
        return_value=_OpenLibraryMatch(
            {"key": "/works/OL1W", "title": "Emma", "author_name": ["Jane Austen"]},
            None,
            "isbn_search",
        )
    )
    (citation,) = await retriever.lookup_openlibrary(
        author="Jane Austen", title="Emma", isbn="fixture"
    )
    assert citation.match_scope == "work"
    assert citation.match_basis == "isbn_search"
    assert citation.matched_authors == ["Jane Austen"]
    assert citation.edition_verified is False
    assert Citation(kind="wikipedia", title="Old cache").match_scope == "unknown"
