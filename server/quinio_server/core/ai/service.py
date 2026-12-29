"""Insight orchestrator.

Responsibilities:
- Cache lookup (metadata_id first, content_hash second) with alias
  reconciliation. Filters out superseded rows.
- Per-identity coalescing via in-process asyncio locks.
- Server-wide concurrency cap via asyncio.Semaphore.
- Process-wide rate-limit via TokenBucket against AI_BASE_URL.
- Per-user daily budget enforced via ai_usage_daily.
- Pre-prompt retrieval from configured sources, in parallel.
- Series override: bundle's series wins over the model's.
- Persist + return.
- Regenerate: marks live row superseded, generates new row with previous_insight_ids set.
"""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Callable
from copy import copy
from dataclasses import dataclass
from datetime import UTC, date, datetime, timedelta
from typing import TYPE_CHECKING, Protocol
from weakref import WeakValueDictionary

from sqlalchemy import (
    delete,
    func,
    literal,
    or_,
    select,
    text,
    update,
)
from sqlalchemy.dialects.postgresql import insert as pg_insert
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from quinio_server.api.ai_schemas import (
    AiStyle,
    BookInsightPayload,
    BookInsightResponse,
    Citation,
    ComparativeAnchor,
    DocumentIdentity,
    MetadataBundle,
    ReaderProfilePayload,
    ReaderProfilePromptOutput,
    SeriesInsight,
)
from quinio_server.core.ai.client import ProviderError
from quinio_server.core.ai.health_state import AiHealthState
from quinio_server.core.ai.identity import (
    IDENTITY_HIERARCHY,
    CanonicalIdentity,
    is_catalog_preview,
    load_live_insight_ids_for_canonicals,
    reconcile_aliases,
    resolve_identity,
)
from quinio_server.core.ai.profile import (
    _build_discovery_seed,
    _build_in_library_candidates,
    _build_low_data_payload,
    _build_reading_history_digest,
    _compute_extended_stats,
    _compute_input_fingerprint,
    _list_abandoned,
    _list_finished,
    _list_in_progress,
    _materialize_ai_suggested,
    _materialize_discovery_recs,
    _materialize_lib_recs,
    _PrincipalLike,
    _profile_ratings,
    _ReaderStatsExtended,
    _serialize_profile_user_prompt,
    _themes_by_book,
)
from quinio_server.core.ai.profile import (
    _compute_reader_stats as _compute_reader_stats,
)
from quinio_server.core.ai.prompts import (
    READER_PROFILE_PROMPT,
    READER_PROFILE_PROMPT_VERSION,
    SYSTEM_PROMPT,
    _normalize_book_language,
    compose_user_prompt,
    profile_language_directive,
)
from quinio_server.core.ai.provider_errors import describe
from quinio_server.core.ai.themes import normalize_theme
from quinio_server.core.book_ratings import lock_ratings
from quinio_server.core.logging_ctx import request_id_var
from quinio_server.db.models import (
    AIGenerationLog,
    AIUsageDaily,
    BookInsight,
    BookTheme,
    InsightIdentityAlias,
    LibraryItem,
    ReaderProfile,
)

if TYPE_CHECKING:
    from quinio_server.core.ai.retrieval import OpenLibraryBook

logger = logging.getLogger(__name__)


class QuotaExceeded(Exception):
    """Raised when a per-user daily limit is full. Carries values for the 429 body.

    ``cap`` is ``"regenerate"`` when the regeneration limit was hit and
    ``"daily"`` for every other daily limit, so clients can say which one.
    """

    def __init__(self, *, used: int, limit: int, resets_at: datetime, cap: str = "daily") -> None:
        self.used = used
        self.limit = limit
        self.resets_at = resets_at
        self.cap = cap
        super().__init__(f"{cap} limit exhausted: {used}/{limit}")


@dataclass(frozen=True, slots=True)
class _Reservation:
    """What ``_reserve_budget`` charged, so a failed model call can give it back."""

    day: date | None  # the ai_usage_daily row counted, None when none was
    is_regen: bool
    month: date | None  # the hosted monthly window charged, None when none was


@dataclass(slots=True)
class PromoteResult:
    """Outcome of a successful ``InsightOrchestrator.promote_insight`` call."""

    insight_id: int
    already_promoted: bool


class PromoteOwnershipError(Exception):
    """Caller does not own a ``library_items`` row at the ``to`` identity."""


class ProfileRatingsChanged(Exception):
    """A rating used for a generation changed while the provider was working."""


class ProfileGenerationError(Exception):
    """Raised when ``refresh_profile`` cannot produce a payload.

    Wraps any underlying LLM / model error (timeout, malformed response, …)
    so the route handler can map to 502 without leaking implementation
    details. The ``ai_generation_log`` row with ``status='error'`` is written
    BEFORE this is raised.
    """


class IdentityUnresolvable(Exception):
    """No canonical identity could be derived from the supplied hints.

    Raised on write paths (`generate`, `regenerate`) when neither a
    canonical (metadata_id/content_hash) was supplied directly nor an
    alias hint resolved to one via `insight_identity_aliases`. Read
    paths (`get`, `invalidate`) treat this as a cache miss / no-op
    respectively rather than raising.
    """


class TokenBucket:
    """Process-wide async token bucket. Smooths bursts against AI_BASE_URL."""

    def __init__(self, *, rate_per_min: int, clock: Callable[[], float] = time.monotonic) -> None:
        self._clock = clock
        self._capacity = float(max(rate_per_min, 1))
        self._refill_per_s = self._capacity / 60.0
        self._tokens = self._capacity
        self._last = self._clock()
        self._lock = asyncio.Lock()
        # Set, and replaced, by `set_rate`, so a waiter sized for the old
        # rate recomputes its wait instead of sleeping it out.
        self._rate_changed = asyncio.Event()

    async def acquire(self) -> None:
        while True:
            async with self._lock:
                now = self._clock()
                self._tokens = min(
                    self._capacity, self._tokens + (now - self._last) * self._refill_per_s
                )
                self._last = now
                if self._tokens >= 1.0:
                    self._tokens -= 1.0
                    return
                wait_s = (1.0 - self._tokens) / self._refill_per_s
                rate_changed = self._rate_changed
            try:
                await asyncio.wait_for(rate_changed.wait(), timeout=wait_s)
            except TimeoutError:
                pass

    def set_rate(self, rate_per_min: int) -> None:
        """Change the rate in place (issue #102: the status page can change it).

        Tokens earned so far are credited at the old rate, and any above the
        new ceiling are dropped. Requests already waiting wake up and size
        their wait again at the new rate.
        """
        now = self._clock()
        self._tokens = min(self._capacity, self._tokens + (now - self._last) * self._refill_per_s)
        self._last = now
        self._capacity = float(max(rate_per_min, 1))
        self._refill_per_s = self._capacity / 60.0
        self._tokens = min(self._tokens, self._capacity)
        self._rate_changed.set()
        self._rate_changed = asyncio.Event()


class _AIClientLike(Protocol):
    async def chat_structured(self, *, system: str, user: str, schema: type, timeout_s: float): ...


class _RetrieverLike(Protocol):
    async def lookup_wikipedia(
        self, *, author: str | None, title: str, series: str | None = None
    ) -> list[Citation]: ...

    async def lookup_openlibrary(
        self, *, author: str | None, title: str, isbn: str | None, series: str | None = None
    ) -> list[Citation]: ...

    async def lookup_book_language(self, isbn: str) -> str | None: ...

    async def work_exists(self, *, title: str, author: str) -> bool | None: ...

    async def lookup_openlibrary_book(
        self, *, author: str | None, title: str, isbn: str | None
    ) -> OpenLibraryBook | None: ...


class _ProfileRetrieverLike(Protocol):
    """Minimal contract for the retriever used by ``refresh_profile``.

    Distinct from ``_RetrieverLike`` so unit tests can stub a simpler
    bibliography-only fake without satisfying the wikipedia / openlibrary
    methods (which the profile path never calls).
    """

    async def author_bibliography(self, name: str): ...


class InsightOrchestrator:
    def __init__(
        self,
        *,
        ai: _AIClientLike,
        retriever_factory: Callable[[AsyncSession], _RetrieverLike],
        sources_enabled: tuple[str, ...],
        model_id: str,
        prompt_version: str,
        max_concurrency: int,
        ai_timeout_s: float,
        rate_per_min: int = 10,
        daily_budget: int = 200,
        regen_daily_limit: int = 3,
        health_state: AiHealthState | None = None,
        session_factory: async_sessionmaker[AsyncSession] | None = None,
        # pr-β: optional profile-only retriever factory (author bibliography).
        # When None, ``refresh_profile`` skips discovery candidates entirely.
        profile_retriever_factory: Callable[[AsyncSession], _ProfileRetrieverLike] | None = None,
        # pr-β: per-user-per-UTC-day cap on /ai/v1/profile/refresh. 0 disables.
        profile_refresh_daily_limit: int = 3,
        # pr-β: per-call budget for the /profile/refresh model call. The client
        # retries once on malformed output, each attempt under this budget, and
        # the orchestrator's outer backstop is derived from it (issue #102).
        profile_timeout_s: float = 90.0,
        monthly_policy=None,
        permission_check=None,
    ) -> None:
        self.ai = ai
        self.retriever_factory = retriever_factory
        self.sources_enabled = tuple(sources_enabled)
        self.model_id = model_id
        self.prompt_version = prompt_version
        self._sem = asyncio.Semaphore(max_concurrency)
        self._locks: WeakValueDictionary[str, asyncio.Lock] = WeakValueDictionary()
        self._locks_master = asyncio.Lock()
        self._ai_timeout_s = ai_timeout_s
        self._bucket = TokenBucket(rate_per_min=rate_per_min)
        self._daily_budget = daily_budget
        self._regen_daily_limit = regen_daily_limit
        # When None, the orchestrator silently skips health updates. Tests
        # that don't care about reachability state can omit it.
        self._health = health_state
        # When set, `_retrieve` mints a fresh AsyncSession per source-lookup
        # task so the two concurrent retriever calls don't race on a single
        # asyncpg connection (which raises "This session is provisioning a
        # new connection; concurrent operations are not permitted" and gets
        # swallowed by asyncio.gather(..., return_exceptions=True)). When
        # None (legacy / unit-test default), `_retrieve` falls back to the
        # shared request-scoped session — fine for FakeRetriever stubs that
        # never touch the DB.
        self._session_factory = session_factory
        # PR-ζ: per-user, per-UTC-day promote-call counter. Process-local
        # (no DB row) — pod restart resets, accepted because promote has
        # no LLM cost. Keyed by (user_id, day) -> count.
        self._promote_counter: dict[tuple[str, date], int] = {}
        self._promote_counter_lock = asyncio.Lock()
        # pr-β: per-(tenant_id, subject) singleflight locks for the reader
        # profile refresh path. Mirrors the per-identity insight locks; the
        # collapse semantics (each waiter still writes a kind='profile'
        # status='hit' row) are documented in refresh_profile().
        self._profile_locks: WeakValueDictionary[tuple[str, str], asyncio.Lock] = (
            WeakValueDictionary()
        )
        self._profile_locks_master = asyncio.Lock()
        self._profile_retriever_factory = profile_retriever_factory
        self._profile_refresh_daily_limit = profile_refresh_daily_limit
        self._profile_timeout_s = profile_timeout_s
        self._monthly_policy = monthly_policy
        self._permission_check = permission_check

    def with_provider(self, *, ai: _AIClientLike, model_id: str, health_state: AiHealthState):
        # Share locks, concurrency, rate and quota guards across provider choices.
        selected = copy(self)
        selected.ai = ai
        selected.model_id = model_id
        selected._health = health_state
        return selected

    def apply_tunables(
        self,
        *,
        ai_timeout_s: float,
        profile_timeout_s: float,
        sources_enabled: tuple[str, ...],
        rate_per_min: int,
        daily_budget: int,
        regen_daily_limit: int,
    ) -> None:
        """Take new values for the settings the status page can change (issue #102).

        Every one of them is read per call, so the next request uses them.
        """
        self._ai_timeout_s = ai_timeout_s
        self._profile_timeout_s = profile_timeout_s
        self.sources_enabled = tuple(sources_enabled)
        self._bucket.set_rate(rate_per_min)
        self._daily_budget = daily_budget
        self._regen_daily_limit = regen_daily_limit

    # ------- public API -------

    async def get(
        self,
        session: AsyncSession,
        ident: DocumentIdentity,
        *,
        user_id: str | None = None,
        style: AiStyle | None = None,
        tenant_id: str = "local",
    ) -> BookInsightResponse | None:
        tone = _tone_of(style)
        language = _language_of(style)
        # PR2: resolve any alias hints to canonical(s); also handles the
        # rare collision where two pre-existing insights resolve to the
        # same book by superseding the loser in a single transaction.
        ident, _hints = await self._resolve_canonical(
            session, ident, user_id=user_id, tone=tone, language=language
        )
        if not _has_canonical(ident):
            return None  # treat as cache miss on the read path
        row = await self._cache_lookup(
            session,
            ident,
            tone=tone,
            language=language,
            allow_backfill=False,
            book_language=await self._library_language(session, ident, user_id=user_id),
        )
        if row is None:
            return None
        if user_id is not None:
            await self._log_generation(
                session,
                book_insight_id=row.id,
                subject=user_id,
                tenant_id=tenant_id,
                status="hit",
                latency_ms=0,
            )
            await session.commit()
        return self._row_to_response(row)

    async def generate(
        self,
        session: AsyncSession,
        ident: DocumentIdentity,
        bundle: MetadataBundle,
        *,
        user_id: str,
        style: AiStyle | None = None,
        tenant_id: str = "local",
    ) -> BookInsightResponse:
        tone = _tone_of(style)
        language = _language_of(style)
        # PR2: pre-resolve aliases. The original hints are captured so the
        # post-generation `reconcile_aliases` step can write alias rows
        # for every non-canonical hint atomically with the insight row.
        original_hints = ident.alias_dict()
        ident, _collided = await self._resolve_canonical(
            session, ident, user_id=user_id, tone=tone, language=language
        )
        if not _has_canonical(ident):
            raise IdentityUnresolvable(
                "no canonical identity (metadata_id or content_hash) supplied "
                "and no alias hint resolved to one"
            )

        async def cache_hit() -> BookInsightResponse | None:
            row = await self._cache_lookup(
                session,
                ident,
                tone=tone,
                language=language,
                allow_backfill=True,
                book_language=_bundle_language(bundle),
            )
            if row is not None:
                await self._log_generation(
                    session,
                    book_insight_id=row.id,
                    subject=user_id,
                    tenant_id=tenant_id,
                    status="hit",
                    latency_ms=0,
                )
                await session.commit()
                return self._row_to_response(row)
            # Give the connection back for the wait on the lock, the rate
            # limit, the sources and the model.
            await session.commit()
            return None

        if cached := await cache_hit():
            return cached

        lock = await self._acquire_identity_lock(ident, tone=tone, language=language)
        async with lock:
            if cached := await cache_hit():
                return cached

            reservation = await self._reserve_budget(session, user_id=user_id, is_regen=False)
            await self._bucket.acquire()
            row = await self._do_generate(
                session,
                ident,
                bundle,
                reservation=reservation,
                user_id=user_id,
                tenant_id=tenant_id,
                style=style,
                tone=tone,
                language=language,
                feedback=None,
                previous_insight_ids=None,
                original_hints=original_hints,
            )
            return self._row_to_response(row)

    async def regenerate(
        self,
        session: AsyncSession,
        ident: DocumentIdentity,
        bundle: MetadataBundle,
        *,
        user_id: str,
        reason: str,
        style: AiStyle | None = None,
        tenant_id: str = "local",
    ) -> BookInsightResponse:
        """Supersede the existing live row (if any) and generate a fresh one."""
        tone = _tone_of(style)
        language = _language_of(style)
        # PR2: resolve aliases BEFORE acquiring the lock so two requests
        # for the same book via different alias schemes serialize on the
        # same canonical-keyed lock.
        original_hints = ident.alias_dict()
        ident, _collided = await self._resolve_canonical(
            session, ident, user_id=user_id, tone=tone, language=language
        )
        if not _has_canonical(ident):
            raise IdentityUnresolvable(
                "no canonical identity (metadata_id or content_hash) supplied "
                "and no alias hint resolved to one"
            )
        await session.commit()  # hold no connection while waiting for the lock
        lock = await self._acquire_identity_lock(ident, tone=tone, language=language)
        async with lock:
            # Admission can reject for daily/monthly quota or policy outage.
            # Preserve the shared live insight until that decision succeeds.
            reservation = await self._reserve_budget(session, user_id=user_id, is_regen=True)
            existing = await self._cache_lookup(
                session,
                ident,
                tone=tone,
                language=language,
                allow_backfill=False,
                book_language=_bundle_language(bundle),
            )
            previous_ids: list[int] = []
            if existing is not None:
                previous_ids = list(existing.previous_insight_ids or [])
                previous_ids.append(existing.id)

            await session.commit()
            await self._bucket.acquire()
            row = await self._do_generate(
                session,
                ident,
                bundle,
                reservation=reservation,
                user_id=user_id,
                tenant_id=tenant_id,
                style=style,
                tone=tone,
                language=language,
                feedback=reason,
                previous_insight_ids=previous_ids or None,
                original_hints=original_hints,
                supersedes=existing,
            )
            return self._row_to_response(row)

    async def invalidate(
        self,
        session: AsyncSession,
        ident: DocumentIdentity,
        *,
        user_id: str | None = None,
    ) -> int:
        # PR2: resolve aliases first so DELETE finds the row even when
        # the caller only knows an alias (catalog-preview invalidate).
        tone_unused = "neutral"
        language_unused = "auto"
        ident, _collided = await self._resolve_canonical(
            session,
            ident,
            user_id=user_id,
            tone=tone_unused,
            language=language_unused,
        )
        if not _has_canonical(ident):
            return 0  # nothing to invalidate
        stmt = delete(BookInsight).where(
            BookInsight.model_id == self.model_id,
            BookInsight.prompt_version == self.prompt_version,
        )
        if ident.metadata_id and ident.content_hash:
            stmt = stmt.where(
                (BookInsight.metadata_id == ident.metadata_id)
                | (BookInsight.content_hash == ident.content_hash)
            )
        elif ident.metadata_id:
            stmt = stmt.where(BookInsight.metadata_id == ident.metadata_id)
        else:
            stmt = stmt.where(BookInsight.content_hash == ident.content_hash)
        result = await session.execute(stmt)
        await session.commit()
        return result.rowcount or 0

    # ------- internals -------

    async def _log_generation(
        self,
        session: AsyncSession,
        *,
        kind: str = "insight",
        book_insight_id: int | None,
        subject: str,
        tenant_id: str,
        status: str,
        latency_ms: int | None,
        error_class: str | None = None,
        model_id: str | None = None,
        prompt_version: str | None = None,
    ) -> None:
        """Stage one ai_generation_log row. Caller commits the surrounding tx.

        ``kind`` (ai_006): row family discriminator. Defaults to ``'insight'``
        for back-compat with the original PR-C call sites; pr-β explicitly
        passes ``'profile'`` for refresh-profile rows and ``'promote'`` for
        catalog→EPUB copy rows. Schema invariant enforced both at the helper
        boundary (ValueError BEFORE the DB round-trip) AND at the table
        (``ck_ai_generation_log_kind_fk``):

          * ``kind='insight'`` or ``'promote'`` → ``book_insight_id`` MUST be
            non-null.
          * ``kind='profile'`` → ``book_insight_id`` MUST be null.

        ``model_id`` / ``prompt_version`` override the orchestrator's
        defaults — used for profile rows that carry the reader-profile prompt
        version, not the per-book one.
        """
        if kind in ("insight", "promote") and book_insight_id is None:
            raise ValueError(f"kind={kind!r} requires non-null book_insight_id")
        if kind in ("profile", "details", "cover_art", "discuss") and book_insight_id is not None:
            raise ValueError(f"kind={kind!r} requires book_insight_id IS NULL")
        session.add(
            AIGenerationLog(
                kind=kind,
                book_insight_id=book_insight_id,
                tenant_id=tenant_id,
                subject=subject,
                request_id=(request_id_var.get() or None),
                model_id=model_id if model_id is not None else self.model_id,
                prompt_version=(
                    prompt_version if prompt_version is not None else self.prompt_version
                ),
                latency_ms=latency_ms,
                status=status,
                error_class=error_class,
            )
        )

    async def _checked_anchors(
        self, session: AsyncSession, anchors: list[ComparativeAnchor] | None
    ) -> list[ComparativeAnchor] | None:
        """Drop the comparative anchors Open Library cannot find.

        The model names these books from memory and gets some wrong: probing
        gpt-oss:120b on 2026-09-29 credited Asimov's The End of Eternity to
        Heinlein. An anchor Open Library does not list, by that title and that
        author, is dropped. One it cannot check (Open Library unreachable) is
        kept, so an outage never empties the card, and nothing is checked when
        the admin turned Open Library off.
        """
        if not anchors or "openlibrary" not in self.sources_enabled:
            return anchors

        async def exists(anchor: ComparativeAnchor) -> bool | None:
            try:
                if self._session_factory is None:
                    retriever = self.retriever_factory(session)
                    return await retriever.work_exists(title=anchor.book, author=anchor.author)
                async with self._session_factory() as s:
                    retriever = self.retriever_factory(s)
                    return await retriever.work_exists(title=anchor.book, author=anchor.author)
            except Exception as e:
                logger.info("ai.anchors.check_failed book=%s err=%s", anchor.book, e)
                return None

        if self._session_factory is None:
            # One shared session cannot run queries concurrently.
            found = [await exists(a) for a in anchors]
        else:
            found = await asyncio.gather(*(exists(a) for a in anchors))
        dropped = [a.book for a, ok in zip(anchors, found, strict=True) if ok is False]
        if dropped:
            logger.info("ai.anchors.dropped books=%s", dropped)
        kept = [a for a, ok in zip(anchors, found, strict=True) if ok is not False]
        return kept or None

    async def _do_generate(
        self,
        session: AsyncSession,
        ident: DocumentIdentity,
        bundle: MetadataBundle,
        *,
        reservation: _Reservation | None,
        user_id: str,
        tenant_id: str,
        style: AiStyle | None,
        tone: str,
        language: str,
        feedback: str | None,
        previous_insight_ids: list[int] | None,
        original_hints: dict[str, str] | None = None,
        supersedes: BookInsight | None = None,
    ) -> BookInsight:
        try:
            row = await self._generate_and_store(
                session,
                ident,
                bundle,
                user_id=user_id,
                tenant_id=tenant_id,
                style=style,
                tone=tone,
                language=language,
                feedback=feedback,
                previous_insight_ids=previous_insight_ids,
                original_hints=original_hints,
                supersedes=supersedes,
            )
        except Exception:
            # Whatever failed, the reader got no insight for the charge.
            await self._refund_budget(
                session, user_id=user_id, reservation=reservation, roll_back=True
            )
            raise
        await session.refresh(row)
        return row

    async def _generate_and_store(
        self,
        session: AsyncSession,
        ident: DocumentIdentity,
        bundle: MetadataBundle,
        *,
        user_id: str,
        tenant_id: str,
        style: AiStyle | None,
        tone: str,
        language: str,
        feedback: str | None,
        previous_insight_ids: list[int] | None,
        original_hints: dict[str, str] | None,
        supersedes: BookInsight | None,
    ) -> BookInsight:
        # Before the title and author go to the sources, and again before
        # they go to the model.
        await self._check_permission(session, user_id, "metadata")
        bundle = await self._backfill_language(session, bundle)
        citations = await self._retrieve(session, bundle)
        # A None style means "defaults", which the cache key already treats
        # as "auto" (see `_language_of(None)`). Pass a concrete AiStyle so
        # auto-language resolution stays consistent with that key —
        # `compose_user_prompt` reads `style=None` as "emit no style
        # clauses", which would silently diverge from the row's language.
        user_prompt = compose_user_prompt(
            bundle, citations, style=style or AiStyle(), feedback=feedback
        )
        # Only the model call holds a slot: a slow source must not keep
        # other readers from generating.
        async with self._sem:
            await self._check_permission(session, user_id, "metadata")
            t0 = time.monotonic()
            try:
                payload = await self.ai.chat_structured(
                    system=SYSTEM_PROMPT,
                    user=user_prompt,
                    schema=BookInsightPayload,
                    timeout_s=self._ai_timeout_s,
                )
            except Exception as e:
                # Errors don't produce an ai_generation_log row (no FK target).
                # The structured log line is the operator-facing audit trail;
                # request_id is attached by RequestIdLogFilter (record.request_id).
                await self._record_call_failure(
                    e,
                    tenant_id=tenant_id,
                    user_id=user_id,
                    prompt_version=self.prompt_version,
                    started=t0,
                    prompt_chars=len(user_prompt),
                )
                raise
        # PR5: chat_structured succeeded → provider is reachable now.
        if self._health is not None:
            await self._health.record_provider_success(model_id=self.model_id)
        # Pin schema_version server-side (v5 since curiosities). The model
        # may emit an older value by mistake (or copy it from cached
        # examples); the cache row must always reflect the schema we
        # generated under, not whatever the model guessed.
        payload.schema_version = 5
        latency_ms = int((time.monotonic() - t0) * 1000)
        logger.info(
            "ai.generate content_hash=%s model=%s latency_ms=%d sources=%s regen=%s",
            ident.content_hash,
            self.model_id,
            latency_ms,
            ",".join(sorted({c.kind for c in citations})) or "-",
            bool(feedback),
        )
        payload.comparative_anchors = await self._checked_anchors(
            session, payload.comparative_anchors
        )

        if bundle.series_name:
            payload.series = SeriesInsight(
                name=bundle.series_name,
                position=bundle.series_position,
            )

        for section in (payload.author, payload.series):
            if section and section.source_ids:
                section.source_ids = list(
                    dict.fromkeys(n for n in section.source_ids if 1 <= n <= len(citations))
                )
        sources = list(citations)
        sources.append(Citation(kind="model", title=self.model_id, snippet="generated"))

        # `BookInsight.content_hash` is NOT NULL (legacy schema invariant).
        # On the catalog-preview path the caller may have no real content_hash
        # because the EPUB hasn't been downloaded yet. We persist a synthetic
        # placeholder so the row is unique and roundtrippable; when the user
        # later downloads and the real content_hash arrives, the collision-
        # detection path in `_resolve_canonical` finds the synthetic row,
        # marks it superseded, and merges its lineage onto the real row.
        effective_content_hash = ident.content_hash or _synthetic_content_hash(
            ident, original_hints
        )
        # Keep the previous shared insight live during all external work.
        # Superseding and inserting the replacement belong to one transaction;
        # flush the update first so the live-row unique indexes permit insert.
        if supersedes is not None:
            supersedes.superseded_at = datetime.now(UTC)
            await session.flush()
        row = BookInsight(
            metadata_id=ident.metadata_id,
            content_hash=effective_content_hash,
            # Phase 0, task F-1: persist the incoming identity-hash version
            # so future reads return the correct level. Defaults to `1` for
            # pre-versioning clients.
            identity_hash_version=getattr(ident, "identity_hash_version", 1),
            model_id=self.model_id,
            prompt_version=self.prompt_version,
            tone=tone,
            language=language,
            sources_used=list({c.kind for c in citations}),
            payload=payload.model_dump(),
            sources=[c.model_dump() for c in sources],
            # generated_by is grandfathered: NOT NULL legacy column. PR-C still
            # WRITES it (to satisfy the constraint) but NEVER READS it. A
            # follow-up PR will null then drop it. The replacement audit trail
            # is AIGenerationLog (FK from book_insight_id).
            generated_by=user_id,
            previous_insight_ids=previous_insight_ids,
        )
        session.add(row)
        await session.flush()  # populate row.id before logging

        # PR3: persist themes as side-table rows. FK + ON DELETE CASCADE means
        # invalidate (DELETE on the parent) drops these for free. Regenerate is
        # supersede-not-delete, so old theme rows survive for audit alongside
        # the new row's themes; PR9's top_themes query must filter
        # `book_insights.superseded_at IS NULL` on the join to avoid double-
        # counting. Dedup via `seen` so model quirks like ["mystery", "Mystery"]
        # don't trip the composite PK constraint with an IntegrityError.
        if payload.themes:
            seen: set[str] = set()
            for raw in payload.themes:
                if not isinstance(raw, str):
                    continue
                normalized, conf = normalize_theme(raw)
                if normalized in seen:
                    continue
                seen.add(normalized)
                session.add(
                    BookTheme(
                        book_insight_id=row.id,
                        theme=normalized,
                        confidence=conf,
                    )
                )

        await self._log_generation(
            session,
            book_insight_id=row.id,
            subject=user_id,
            tenant_id=tenant_id,
            status="miss",
            latency_ms=latency_ms,
        )

        # PR2: write alias rows for every non-canonical original hint in the
        # SAME transaction as the insight row, the load-bearing atomicity
        # invariant for the catalog-preview-then-download convergence flow. A
        # hint that already names another book, such as a catalog entry whose
        # download link changed, keeps its alias: it must not cost the reader
        # the insight just paid for.
        if original_hints:
            canonical = _canonical_from_row(row)
            source_tag = "opf_extracted" if ident.metadata_id else "opds_feed"
            await reconcile_aliases(
                session,
                hints=original_hints,
                canonical=canonical,
                source=source_tag,
                user_id=user_id,
                keep_existing=True,
            )

        await session.commit()
        return row

    async def _record_call_failure(
        self,
        e: Exception,
        *,
        tenant_id: str,
        user_id: str,
        prompt_version: str,
        started: float,
        prompt_chars: int,
        timeout_var: str = "QUINIO_SERVER_AI_TIMEOUT_S",
    ) -> None:
        latency_ms = int((time.monotonic() - started) * 1000)
        # Issue #102: the same hint the HTTP response carries, so the
        # container log alone is enough to fix the deploy. prompt_chars
        # answers "was the prompt too big for this model" without a
        # debugger: retrieval off (QUINIO_SERVER_AI_SOURCES=) shrinks it.
        hint = (
            describe(
                e, timeout_s=self._ai_timeout_s, model=self.model_id, timeout_var=timeout_var
            ).hint
            if isinstance(e, ProviderError)
            else None
        )
        logger.warning(
            "event=ai.generate.error tenant_id=%s subject=%s model=%s "
            "prompt_version=%s latency_ms=%d error_class=%s "
            "prompt_chars=%d hint=%s",
            tenant_id,
            user_id,
            self.model_id,
            prompt_version,
            latency_ms,
            type(e).__name__,
            prompt_chars,
            hint or "none",
        )
        # PR5: surface provider reachability to GET /ai/v1/health.
        if self._health is not None:
            await self._health.record_provider_failure(error_class=type(e).__name__)

    async def generate_structured(
        self,
        session: AsyncSession,
        *,
        kind: str,
        prompt_version: str,
        system: str,
        user: str,
        schema: type,
        user_id: str,
        tenant_id: str,
    ):
        """One model call outside the insight card, under the same guards.

        It counts against the reader's daily and monthly allowance, never the
        regeneration limit, and gives both back when the model call fails. It
        waits for the process-wide rate and the concurrency cap, and stages
        the ``kind`` row of ``ai_generation_log``, which the caller commits
        with its result. Book details and discussion use it.
        """
        reservation = await self._reserve_budget(session, user_id=user_id, is_regen=False)
        await self._bucket.acquire()
        async with self._sem:
            try:
                await self._check_permission(
                    session, user_id, "discussion" if kind == "discuss" else "metadata"
                )
            except Exception:
                await self._refund_budget(session, user_id=user_id, reservation=reservation)
                raise
            t0 = time.monotonic()
            try:
                out = await self.ai.chat_structured(
                    system=system, user=user, schema=schema, timeout_s=self._ai_timeout_s
                )
            except Exception as e:
                await self._record_call_failure(
                    e,
                    tenant_id=tenant_id,
                    user_id=user_id,
                    prompt_version=prompt_version,
                    started=t0,
                    prompt_chars=len(user),
                )
                await self._refund_budget(session, user_id=user_id, reservation=reservation)
                raise
            if self._health is not None:
                await self._health.record_provider_success(model_id=self.model_id)
        await self._log_generation(
            session,
            kind=kind,
            book_insight_id=None,
            subject=user_id,
            tenant_id=tenant_id,
            status="miss",
            latency_ms=int((time.monotonic() - t0) * 1000),
            prompt_version=prompt_version,
        )
        return out

    async def _check_permission(self, session: AsyncSession, user_id: str, task: str) -> None:
        if self._permission_check is not None:
            await self._permission_check(session, user_id, task)
            # A model or source call follows: do not hold a connection for it.
            await session.commit()

    async def _reserve_budget(
        self,
        session: AsyncSession,
        *,
        user_id: str,
        is_regen: bool,
    ) -> _Reservation | None:
        """Charge one generation before the model call; ``None`` when nothing was."""
        if self._daily_budget <= 0 and not is_regen:
            await session.commit()  # hold no connection while waiting for the model
            if self._monthly_policy is None:
                return None
            month = await self._monthly_policy.reserve(user_id)
            return _Reservation(day=None, is_regen=False, month=month)
        # Distinct books use distinct singleflight locks. Serialize daily
        # admission by user across workers, including creation of today's row.
        await session.execute(
            text("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))"),
            {"key": "ai-daily:" + user_id},
        )
        today = datetime.now(UTC).date()
        usage = (
            await session.execute(
                select(AIUsageDaily).where(
                    AIUsageDaily.user_id == user_id, AIUsageDaily.day == today
                )
            )
        ).scalar_one_or_none()
        if usage is None:
            usage = AIUsageDaily(user_id=user_id, day=today, count=0, regen_count=0)
            session.add(usage)
            await session.flush()

        if self._daily_budget > 0 and usage.count >= self._daily_budget:
            raise QuotaExceeded(
                used=usage.count,
                limit=self._daily_budget,
                resets_at=_next_utc_midnight(today),
            )
        if is_regen and usage.regen_count >= self._regen_daily_limit:
            raise QuotaExceeded(
                used=usage.regen_count,
                limit=self._regen_daily_limit,
                resets_at=_next_utc_midnight(today),
                cap="regenerate",
            )

        month = None
        if self._monthly_policy is not None:
            month = await self._monthly_policy.reserve(user_id)
        usage.count += 1
        if is_regen:
            usage.regen_count += 1
        await session.commit()
        return _Reservation(day=today, is_regen=is_regen, month=month)

    async def _refund_budget(
        self,
        session: AsyncSession,
        *,
        user_id: str,
        reservation: _Reservation | None,
        roll_back: bool = False,
    ) -> None:
        """Give back what ``_reserve_budget`` charged when no answer was stored.

        Takes the same per-user lock as admission, whose read-then-write would
        otherwise overwrite this decrement, and never goes below zero. A
        refund that fails is logged, so the reader still sees the model error.
        ``roll_back`` drops a transaction that may have failed first. It also
        expires loaded rows, so it is only for callers that are done with theirs.
        """
        if reservation is None:
            return
        try:
            if roll_back:
                await session.rollback()
            if reservation.day is not None:
                await session.execute(
                    text("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))"),
                    {"key": "ai-daily:" + user_id},
                )
                await session.execute(
                    update(AIUsageDaily)
                    .where(AIUsageDaily.user_id == user_id, AIUsageDaily.day == reservation.day)
                    .values(
                        count=func.greatest(AIUsageDaily.count - 1, 0),
                        regen_count=func.greatest(
                            AIUsageDaily.regen_count - int(reservation.is_regen), 0
                        ),
                    )
                )
                await session.commit()
            if reservation.month is not None and self._monthly_policy is not None:
                await self._monthly_policy.release(user_id, reservation.month)
        except Exception as e:
            logger.warning("ai.refund.failed subject=%s err=%s", user_id, type(e).__name__)

    async def _backfill_language(
        self, session: AsyncSession, bundle: MetadataBundle
    ) -> MetadataBundle:
        """Fill in a missing book language from OpenLibrary so ``auto`` insights
        match the book.

        Only the scanned-book case is in scope: a bundle that carries an ISBN
        but no language. Library EPUBs already declare ``<dc:language>`` in the
        OPF, so this is a no-op for them — and we never override a language the
        client provided. Best-effort: any failure (network, parse, a retriever
        stub without the method) leaves the bundle untouched. The resolved
        value affects only the prompt body, never the cache key (which is keyed
        on the user's ``style.language``, i.e. ``"auto"``).
        """
        if bundle.language or not bundle.isbn:
            return bundle
        if "openlibrary" not in self.sources_enabled:
            return bundle
        try:
            if self._session_factory is not None:
                async with self._session_factory() as s:  # type: ignore[misc]
                    lookup = getattr(self.retriever_factory(s), "lookup_book_language", None)
                    raw = await lookup(bundle.isbn) if lookup is not None else None
            else:
                lookup = getattr(self.retriever_factory(session), "lookup_book_language", None)
                raw = await lookup(bundle.isbn) if lookup is not None else None
        except Exception as e:  # best-effort enrichment, never fails generation
            logger.info("ai.language_backfill.exception err=%s", e)
            return bundle
        normalized = _normalize_book_language(raw) if raw else None
        if normalized:
            return bundle.model_copy(update={"language": normalized})
        return bundle

    async def _retrieve(self, session: AsyncSession, bundle: MetadataBundle) -> list[Citation]:
        # Each retrieval task must get its own AsyncSession when a factory is
        # configured: SQLAlchemy AsyncSession (and the underlying asyncpg
        # connection it provisions on first use) is not safe for concurrent
        # `.execute()` calls. Sharing the request-scoped session across the
        # wikipedia + openlibrary lookups under asyncio.gather raises
        # "This session is provisioning a new connection; concurrent
        # operations are not permitted" on the loser, which gather swallows
        # via return_exceptions=True. Net effect in prod: openlibrary always
        # lost the race, never issued an HTTP call, never recorded
        # reachability, and never wrote a row to external_source_cache.
        tasks: list = []

        async def _run_with_own_session(coro_factory):
            async with self._session_factory() as s:  # type: ignore[misc]
                retriever = self.retriever_factory(s)
                return await coro_factory(retriever)

        if self._session_factory is not None:
            if "wikipedia" in self.sources_enabled:
                tasks.append(
                    _run_with_own_session(
                        lambda r: r.lookup_wikipedia(
                            author=bundle.author, title=bundle.title, series=bundle.series_name
                        )
                    )
                )
            if "openlibrary" in self.sources_enabled:
                tasks.append(
                    _run_with_own_session(
                        lambda r: r.lookup_openlibrary(
                            author=bundle.author,
                            title=bundle.title,
                            isbn=bundle.isbn,
                            series=bundle.series_name,
                        )
                    )
                )
        else:
            # Legacy / test fallback: a single shared session. Safe only when
            # the retriever is a stub that doesn't issue concurrent DB calls.
            retriever = self.retriever_factory(session)
            if "wikipedia" in self.sources_enabled:
                tasks.append(
                    retriever.lookup_wikipedia(
                        author=bundle.author, title=bundle.title, series=bundle.series_name
                    )
                )
            if "openlibrary" in self.sources_enabled:
                tasks.append(
                    retriever.lookup_openlibrary(
                        author=bundle.author,
                        title=bundle.title,
                        isbn=bundle.isbn,
                        series=bundle.series_name,
                    )
                )

        if not tasks:
            return []
        results = await asyncio.gather(*tasks, return_exceptions=True)
        out: list[Citation] = []
        for r in results:
            if isinstance(r, Exception):
                logger.info("ai.retrieval.exception err=%s", r)
                continue
            out.extend(r)
        return out

    async def _cache_lookup(
        self,
        session: AsyncSession,
        ident: DocumentIdentity,
        *,
        tone: str,
        language: str,
        allow_backfill: bool,
        book_language: str | None = None,
    ) -> BookInsight | None:
        row = await self._cache_lookup_exact(
            session, ident, tone=tone, language=language, allow_backfill=allow_backfill
        )
        if row is None and language != "auto" and book_language == language:
            # Written while `auto` meant the book's own language, which is the
            # language asked for: the text already reads right, so reuse it.
            row = await self._cache_lookup_exact(
                session, ident, tone=tone, language="auto", allow_backfill=allow_backfill
            )
        return row

    async def _library_language(
        self, session: AsyncSession, ident: DocumentIdentity, *, user_id: str | None
    ) -> str | None:
        """The book's language as the reader's library records it, as an ISO 639-1 code."""
        if user_id is None or not (ident.metadata_id or ident.content_hash):
            return None
        match = []
        if ident.metadata_id:
            match.append(LibraryItem.metadata_id == ident.metadata_id)
        if ident.content_hash:
            match.append(LibraryItem.content_hash == ident.content_hash)
        raw = (
            await session.execute(
                select(LibraryItem.language)
                .where(
                    LibraryItem.user_id == user_id,
                    LibraryItem.deleted_at.is_(None),
                    LibraryItem.language.is_not(None),
                    or_(*match),
                )
                .limit(1)
            )
        ).scalar_one_or_none()
        return _normalize_book_language(raw) if raw else None

    async def _cache_lookup_exact(
        self,
        session: AsyncSession,
        ident: DocumentIdentity,
        *,
        tone: str,
        language: str,
        allow_backfill: bool,
    ) -> BookInsight | None:
        # Step 1: by metadata_id (live rows only)
        if ident.metadata_id:
            row = (
                await session.execute(
                    select(BookInsight).where(
                        BookInsight.metadata_id == ident.metadata_id,
                        BookInsight.model_id == self.model_id,
                        BookInsight.prompt_version == self.prompt_version,
                        BookInsight.tone == tone,
                        BookInsight.language == language,
                        BookInsight.superseded_at.is_(None),
                    )
                )
            ).scalar_one_or_none()
            if row is not None:
                _maybe_upgrade_identity_hash_version(row, ident)
                return row
        # Step 2: by content_hash (live rows only)
        if not ident.content_hash:
            return None
        row = (
            await session.execute(
                select(BookInsight).where(
                    BookInsight.content_hash == ident.content_hash,
                    BookInsight.model_id == self.model_id,
                    BookInsight.prompt_version == self.prompt_version,
                    BookInsight.tone == tone,
                    BookInsight.language == language,
                    BookInsight.superseded_at.is_(None),
                )
            )
        ).scalar_one_or_none()
        if row is None:
            return None
        # Phase 0, task F-1: upgrade the row's identity_hash_version if the
        # incoming identity is newer. Same downgrade-protection rule as
        # Document/LibraryItem: max(existing, incoming).
        _maybe_upgrade_identity_hash_version(row, ident)
        # Alias reconciliation: backfill metadata_id if we just learned it.
        if allow_backfill and ident.metadata_id and row.metadata_id is None:
            row.metadata_id = ident.metadata_id
            await session.commit()
            await session.refresh(row)
        return row

    async def _resolve_canonical(
        self,
        session: AsyncSession,
        ident: DocumentIdentity,
        *,
        user_id: str | None,
        tone: str,
        language: str,
    ) -> tuple[DocumentIdentity, bool]:
        """Walk all supplied identity hints, resolve aliases, detect collisions.

        Returns the populated `DocumentIdentity` plus a flag indicating
        whether a collision was detected and resolved (superseded a row).

        Algorithm (per spec §3.6):
          1. For each hint in IDENTITY_HIERARCHY, call `resolve_identity`
             and collect canonicals.
          2. If 0 or 1 distinct canonicals: merge into ident and return. Of
             several catalog preview keys, the one with the live row wins.
          3. If 2+ distinct canonicals: load live BookInsight rows for
             each. If 2+ live rows, the metadata_id-keyed row wins; the
             rest are marked superseded and their lineage merged onto
             the winner. Commit, then return.
        """
        # Collect canonicals from every supplied hint.
        canonicals: list[CanonicalIdentity] = []
        seen: set[tuple[str, str]] = set()
        for scheme in IDENTITY_HIERARCHY:
            value = getattr(ident, scheme, None)
            if value is None:
                continue
            c = await resolve_identity(
                session, alias_scheme=scheme, alias_value=value, user_id=user_id
            )
            if c is None:
                continue
            key = (c.scheme, c.value)
            if key in seen:
                continue
            seen.add(key)
            canonicals.append(c)

        if not canonicals:
            return ident, False

        if len(canonicals) == 1:
            return _populate_ident(ident, canonicals[0]), False

        # 2+ distinct canonicals: collision-detection.
        rows = await load_live_insight_ids_for_canonicals(
            session,
            canonicals=canonicals,
            model_id=self.model_id,
            prompt_version=self.prompt_version,
            tone=tone,
            language=language,
        )
        if len(rows) == 1 and all(is_catalog_preview(c.value) for c in canonicals):
            # The catalog changed the entry's download link, and with it the
            # preview key: serve the insight stored under the other key.
            return ident.model_copy(update={"metadata_id": rows[0][0].value}), False
        if len(rows) <= 1:
            # No collision in cache — just merge the strongest canonical
            # (metadata_id wins over content_hash by hierarchy order).
            best = min(canonicals, key=_canonical_rank)
            return _populate_ident(ident, best), False

        # Collision: 2+ live rows for what we now know is the same book.
        winner_pair = min(rows, key=lambda pair: _canonical_rank(_canonical_from_row(pair[1])))
        winner_row = winner_pair[1]
        losers = [r for c, r in rows if r.id != winner_row.id]

        # Merge lineage with stable de-dupe.
        merged: list[int] = []
        seen_ids: set[int] = set()

        def _append_unique(seq: list[int] | None) -> None:
            for x in seq or []:
                if x not in seen_ids:
                    seen_ids.add(x)
                    merged.append(x)

        _append_unique(winner_row.previous_insight_ids)
        for loser in losers:
            _append_unique(loser.previous_insight_ids)
            if loser.id not in seen_ids:
                seen_ids.add(loser.id)
                merged.append(loser.id)
            loser.superseded_at = datetime.now(UTC)
            # Also propagate metadata_id onto the winner if the winner lacks it
            # and a loser carries it. (Defensive: in practice the winner is
            # selected because it already has metadata_id.)
            if winner_row.metadata_id is None and loser.metadata_id is not None:
                winner_row.metadata_id = loser.metadata_id
        winner_row.previous_insight_ids = merged or None
        await session.commit()
        await session.refresh(winner_row)

        return _populate_ident(ident, _canonical_from_row(winner_row)), True

    async def _acquire_identity_lock(
        self, ident: DocumentIdentity, *, tone: str, language: str
    ) -> asyncio.Lock:
        # Per-(identity, tone, language): users hitting the same book with
        # different cache-key dimensions should not serialize through one lock.
        # The canonical key is metadata_id-preferred (falls back to content_hash)
        # so two requests for the same book via different alias schemes
        # serialize through one lock after `_resolve_canonical` runs.
        canonical_value = ident.metadata_id or ident.content_hash or ""
        return await self.lock_for(f"{canonical_value}|{tone}|{language}")

    async def lock_for(self, key: str) -> asyncio.Lock:
        """The in-process singleflight lock for one cache key."""
        async with self._locks_master:
            lock = self._locks.get(key)
            if lock is None:
                lock = asyncio.Lock()
                self._locks[key] = lock
            return lock

    # ------- PR-ζ promote --------------------------------------------------

    async def reserve_promote_budget(self, *, user_id: str, limit: int) -> None:
        """Per-user, per-UTC-day promote rate limit (process-local).

        ``limit <= 0`` disables the check entirely. The counter increments
        on every accepted reservation (idempotent re-promotes count too —
        the cost we are bounding is the request volume, not the DB write).
        Raises ``QuotaExceeded`` when the limit is hit.
        """
        if limit <= 0:
            return
        today = datetime.now(UTC).date()
        async with self._promote_counter_lock:
            # All retained entries belong to one UTC day. Provider clones share
            # this dictionary, so expire in place rather than replacing it.
            if self._promote_counter and next(iter(self._promote_counter))[1] != today:
                self._promote_counter.clear()
            used = self._promote_counter.get((user_id, today), 0)
            if used >= limit:
                raise QuotaExceeded(
                    used=used,
                    limit=limit,
                    resets_at=_next_utc_midnight(today),
                )
            self._promote_counter[(user_id, today)] = used + 1

    async def _assert_owns(
        self,
        session: AsyncSession,
        *,
        identity: DocumentIdentity,
        user_id: str,
    ) -> None:
        """Ownership gate: ``to`` must match a live ``library_items`` row.

        Lock #13 sequences the caller so the library PUT lands before promote
        fires; this check guarantees we don't copy an insight under a row the
        user doesn't own (cross-user defense).
        """
        clauses = []
        if identity.metadata_id is not None:
            clauses.append(LibraryItem.metadata_id == identity.metadata_id)
        if identity.content_hash is not None:
            clauses.append(LibraryItem.content_hash == identity.content_hash)
        if not clauses:
            raise PromoteOwnershipError("`to` has no canonical identity")
        stmt = (
            select(LibraryItem.pk)
            .where(
                LibraryItem.user_id == user_id,
                LibraryItem.deleted_at.is_(None),
                or_(*clauses),
            )
            .limit(1)
        )
        if (await session.execute(stmt)).first() is None:
            raise PromoteOwnershipError("no matching library_items row")

    async def promote_insight(
        self,
        session: AsyncSession,
        *,
        from_identity: DocumentIdentity,
        to_identity: DocumentIdentity,
        user_id: str,
        tenant_id: str,
        tone: str,
        language: str,
    ) -> PromoteResult | None:
        """Row-copy + alias-link promote (Lock #1).

        Returns:
          * ``PromoteResult`` on a fresh copy or an idempotent hit.
          * ``None`` when nothing to promote (no source row at ``from`` for
            this variant). Caller maps that to ``204``.

        Algorithm:
          1. Ownership gate (``library_items`` join).
          2. Alias-row idempotency anchor (Lock #1): identity-level "already
             promoted" sentinel; NOT keyed on (tone, language).
          3. Look up the source ``book_insights`` row at ``from`` for the
             requested (model, prompt_version, tone, language).
          4. Look up whether the ``to``-side row at that variant exists.
          5. Idempotent fast-path: alias AND ``to``-side variant both
             present → return existing id.
          6. Row-copy with ``generated_at = NOW()`` (Lock #23) and
             ``previous_insight_ids=[src.id]`` for audit lineage.
          7. ``book_themes`` copy with ON CONFLICT DO NOTHING.
          8. Alias write (audit; ``source='promoted_on_download'``).
          9. Stdout audit (Lock #11 amendment — NO DB row in PR-ζ).
        """
        t0 = time.monotonic()
        await self._assert_owns(session, identity=to_identity, user_id=user_id)

        from_scheme, from_value = _canonical_scheme_value(from_identity)
        to_scheme, to_value = _canonical_scheme_value(to_identity)

        # Step 2: alias-row idempotency anchor.
        alias_q = (
            select(InsightIdentityAlias.id)
            .where(
                InsightIdentityAlias.alias_scheme == from_scheme,
                InsightIdentityAlias.alias_value == from_value,
                InsightIdentityAlias.canonical_scheme == to_scheme,
                InsightIdentityAlias.canonical_value == to_value,
                InsightIdentityAlias.user_id == user_id,
                InsightIdentityAlias.source == "promoted_on_download",
            )
            .limit(1)
        )
        alias_row_exists = (await session.execute(alias_q)).first() is not None

        # Step 3: source row for this (model, prompt_version, tone, language).
        # Pick on whichever canonical scheme `from` carries.
        src_filters = [
            BookInsight.model_id == self.model_id,
            BookInsight.prompt_version == self.prompt_version,
            BookInsight.tone == tone,
            BookInsight.language == language,
            BookInsight.superseded_at.is_(None),
        ]
        if from_scheme == "metadata_id":
            src_filters.append(BookInsight.metadata_id == from_value)
        else:
            src_filters.append(BookInsight.content_hash == from_value)
        src_q = select(BookInsight).where(*src_filters).limit(1)
        src_row = (await session.execute(src_q)).scalar_one_or_none()
        if src_row is None:
            # Nothing to promote for this variant. Caller maps to 204.
            return None

        # Step 4: destination-side existence check for the same variant.
        dst_filters = [
            BookInsight.model_id == self.model_id,
            BookInsight.prompt_version == self.prompt_version,
            BookInsight.tone == tone,
            BookInsight.language == language,
            BookInsight.superseded_at.is_(None),
        ]
        if to_scheme == "metadata_id":
            dst_filters.append(BookInsight.metadata_id == to_value)
        else:
            dst_filters.append(BookInsight.content_hash == to_value)
        dst_q = select(BookInsight.id).where(*dst_filters).limit(1)
        existing_to_id = (await session.execute(dst_q)).scalar_one_or_none()

        # Step 5: idempotent fast-path.
        if existing_to_id is not None and alias_row_exists:
            latency_ms = int((time.monotonic() - t0) * 1000)
            self._log_promote_event(
                source_id=src_row.id,
                copied_id=existing_to_id,
                user_id=user_id,
                tenant_id=tenant_id,
                source_generated_at=src_row.generated_at,
                latency_ms=latency_ms,
                outcome="idempotent",
            )
            # pr-β / Lock #11 amendment: also write a kind='promote' DB row.
            await self._log_generation(
                session,
                kind="promote",
                book_insight_id=existing_to_id,
                tenant_id=tenant_id,
                subject=user_id,
                status="hit",
                latency_ms=latency_ms,
                model_id=src_row.model_id,
                prompt_version=src_row.prompt_version,
            )
            await session.commit()
            return PromoteResult(insight_id=existing_to_id, already_promoted=True)

        # Step 6: row-copy.
        new_row = BookInsight(
            metadata_id=to_identity.metadata_id,
            content_hash=to_identity.content_hash or src_row.content_hash,
            # Phase 0, task F-1: the copied row takes the maximum of the
            # source row's version and the destination identity's version
            # so a v2 destination promoted from a v1 source persists as v2.
            identity_hash_version=max(
                src_row.identity_hash_version,
                getattr(to_identity, "identity_hash_version", 1),
            ),
            model_id=src_row.model_id,
            prompt_version=src_row.prompt_version,
            tone=src_row.tone,
            language=src_row.language,
            sources_used=list(src_row.sources_used or []),
            payload=dict(src_row.payload),
            sources=list(src_row.sources or []),
            generated_at=func.now(),
            generated_by=f"promote:{user_id}",
            previous_insight_ids=[src_row.id],
            superseded_at=None,
        )
        session.add(new_row)
        try:
            await session.flush()
            new_id = new_row.id
            copied = True
        except IntegrityError:
            # Race: another writer created the `to`-side variant in parallel.
            # Roll back the savepoint, re-resolve the winning id, treat as
            # idempotent and skip theme-copy (the winner owns its own themes).
            await session.rollback()
            winner_id = (await session.execute(dst_q)).scalar_one_or_none()
            if winner_id is None:
                # Conflict was on something else (defensive).
                raise
            await self._maybe_register_alias(
                session,
                from_scheme=from_scheme,
                from_value=from_value,
                to_scheme=to_scheme,
                to_value=to_value,
                user_id=user_id,
                alias_already=alias_row_exists,
            )
            latency_ms = int((time.monotonic() - t0) * 1000)
            self._log_promote_event(
                source_id=src_row.id,
                copied_id=winner_id,
                user_id=user_id,
                tenant_id=tenant_id,
                source_generated_at=src_row.generated_at,
                latency_ms=latency_ms,
                outcome="race_lost",
            )
            # pr-β / Lock #11 amendment: DB row for the race-lost promote.
            await self._log_generation(
                session,
                kind="promote",
                book_insight_id=winner_id,
                tenant_id=tenant_id,
                subject=user_id,
                status="hit",
                latency_ms=latency_ms,
                model_id=src_row.model_id,
                prompt_version=src_row.prompt_version,
            )
            await session.commit()
            return PromoteResult(insight_id=winner_id, already_promoted=True)

        # Step 7: book_themes copy (Core INSERT ... SELECT, ON CONFLICT DO NOTHING).
        theme_copy = pg_insert(BookTheme).from_select(
            ["book_insight_id", "theme", "confidence"],
            select(
                literal(new_id).label("book_insight_id"),
                BookTheme.theme,
                BookTheme.confidence,
            ).where(BookTheme.book_insight_id == src_row.id),
        )
        theme_copy = theme_copy.on_conflict_do_nothing(
            index_elements=["book_insight_id", "theme"],
        )
        await session.execute(theme_copy)

        # Step 8: alias write (audit anchor).
        await self._maybe_register_alias(
            session,
            from_scheme=from_scheme,
            from_value=from_value,
            to_scheme=to_scheme,
            to_value=to_value,
            user_id=user_id,
            alias_already=alias_row_exists,
        )

        latency_ms = int((time.monotonic() - t0) * 1000)
        # pr-β / Lock #11 amendment: kind='promote' audit row alongside the
        # stdout structured log. Both are kept — stdout for operator-grep
        # convenience, DB for the authoritative audit trail.
        await self._log_generation(
            session,
            kind="promote",
            book_insight_id=new_id,
            tenant_id=tenant_id,
            subject=user_id,
            status="hit",
            latency_ms=latency_ms,
            model_id=src_row.model_id,
            prompt_version=src_row.prompt_version,
        )
        await session.commit()

        # Step 9: stdout audit (retained from PR-ζ; the DB row above is the
        # primary record post-ai_006).
        self._log_promote_event(
            source_id=src_row.id,
            copied_id=new_id,
            user_id=user_id,
            tenant_id=tenant_id,
            source_generated_at=src_row.generated_at,
            latency_ms=latency_ms,
            outcome="copied" if copied else "race_lost",
        )
        return PromoteResult(insight_id=new_id, already_promoted=False)

    async def _maybe_register_alias(
        self,
        session: AsyncSession,
        *,
        from_scheme: str,
        from_value: str,
        to_scheme: str,
        to_value: str,
        user_id: str,
        alias_already: bool,
    ) -> None:
        """Write the ``promoted_on_download`` audit alias as a user-scoped row.

        We bypass ``register_alias`` because that helper applies
        ``SCOPE_BY_SCHEME`` and would store ``metadata_id`` aliases globally
        (user_id=NULL). The promote anchor MUST be user-scoped (Lock #1):
        different users promote the same OPDS href onto their own canonical
        identity independently, and the idempotency check is per-user.
        """
        if alias_already:
            return
        from sqlalchemy import text as _text

        stmt = (
            pg_insert(InsightIdentityAlias)
            .values(
                alias_scheme=from_scheme,
                alias_value=from_value,
                canonical_scheme=to_scheme,
                canonical_value=to_value,
                source="promoted_on_download",
                user_id=user_id,
            )
            .on_conflict_do_nothing(
                index_elements=["alias_scheme", "alias_value", "user_id"],
                index_where=_text("user_id IS NOT NULL"),
            )
        )
        await session.execute(stmt)

    def _log_promote_event(
        self,
        *,
        source_id: int,
        copied_id: int,
        user_id: str,
        tenant_id: str,
        source_generated_at: datetime | None,
        latency_ms: int,
        outcome: str,
    ) -> None:
        """Structured stdout audit (Lock #11 amendment). NO DB row in PR-ζ.

        PR-β later extends ``_log_generation`` to accept ``kind='promote'``
        and the promote path begins writing a DB row alongside this line.
        Strictly an additive PR-β edit; PR-ζ does not retrofit.
        """
        logger.info(
            "event=ai.promote tenant_id=%s subject=%s model=%s "
            "prompt_version=%s source_insight_id=%s copied_insight_id=%s "
            "source_generated_at=%s outcome=%s latency_ms=%d",
            tenant_id,
            user_id,
            self.model_id,
            self.prompt_version,
            source_id,
            copied_id,
            source_generated_at.isoformat() if source_generated_at else None,
            outcome,
            latency_ms,
        )

    # ------- pr-β reader-profile orchestrator -----------------------------

    async def _acquire_profile_lock(self, *, tenant_id: str, subject: str) -> asyncio.Lock:
        """Per-(tenant_id, subject) singleflight lock for refresh_profile.

        Mirrors ``_acquire_identity_lock``; the master mutex protects the
        dict, the returned lock serializes a single user's concurrent
        refresh calls. Each collapsed waiter still writes a
        ``kind='profile'`` audit row before returning the existing row
        (Critical Gap #3 from the v2 plan review).
        """
        key = (tenant_id, subject)
        async with self._profile_locks_master:
            lock = self._profile_locks.get(key)
            if lock is None:
                lock = asyncio.Lock()
                self._profile_locks[key] = lock
            return lock

    async def refresh_profile(
        self,
        *,
        principal: _PrincipalLike,
        session: AsyncSession,
        language: str = "auto",
    ) -> ReaderProfilePayload:
        """Compute (or short-circuit) the reader profile and persist it.

        Control flow (pr-β plan §4.7.3, with Critical Gap #3/#4 fixes):

          1. Acquire per-user singleflight lock.
          2. Inside the lock, re-read the existing reader_profiles row. If
             a fresh row exists (generated_at >= entry time), write a
             ``kind='profile'`` status='hit' audit row for THIS waiter and
             return the existing payload (collapsed waiter contract).
          3. Compute stats UNCONDITIONALLY (before any cap check).
          4. LOW-DATA short-circuit: if finished_count == 0, persist a
             stats-only payload with weight=0 (profile_count NOT
             incremented) and return. This branch runs even when the daily
             cap is already hit.
          5. Daily-cap enforcement (raises QuotaExceeded → 429).
          6. Build digest + candidate maps; call the model under the global
             rate limit and semaphore; materialize ``BookRec`` entries from the trusted
             maps; persist; bump ``profile_count``; write status='miss'
             audit row.
        """
        log = logger
        started_at = datetime.now(UTC)
        await session.commit()  # hold no connection while waiting for the lock

        # 1. Singleflight.
        lock = await self._acquire_profile_lock(
            tenant_id=principal.tenant_id, subject=principal.subject
        )
        async with lock:
            await self._check_permission(session, principal.subject, "profile")
            # 2. Collapse check.
            existing = await self._read_reader_profile(session, principal)
            if existing is not None and existing.generated_at >= started_at:
                latency_ms = _ms_since(started_at)
                await self._write_profile_log(
                    session,
                    principal=principal,
                    status="hit",
                    latency_ms=latency_ms,
                    error_class=None,
                )
                await session.commit()
                log.info(
                    "profile.refresh.singleflight_collapse tenant=%s subject=%s",
                    principal.tenant_id,
                    principal.subject,
                )
                return _row_to_payload(existing)

            # 3. Stats — unconditional.
            extended = await _compute_extended_stats(session, principal)
            stats = extended.public

            # 4. Low-data short-circuit BEFORE cap enforcement.
            if stats.finished_count == 0:
                payload = _build_low_data_payload(
                    stats,
                    extended,
                )
                await self._upsert_reader_profile(session, principal, payload)
                await self._write_profile_log(
                    session,
                    principal=principal,
                    status="hit",
                    latency_ms=0,
                    error_class=None,
                )
                # WEIGHT=0: profile_count is NOT incremented in low-data
                # mode (Critical Gap #4). This is what lets a 0-finished-
                # books user receive a stats-only response even at quota
                # cap.
                await session.commit()
                log.info(
                    "profile.refresh.low_data_short_circuit tenant=%s subject=%s",
                    principal.tenant_id,
                    principal.subject,
                )
                return payload

            # 5. Daily cap (after low-data short-circuit).
            await self._enforce_profile_daily_cap(session, principal)
            # The daily profile count is charged on success only; the hosted
            # monthly one is taken now and given back if no profile is stored.
            reservation = None
            if self._monthly_policy is not None:
                month = await self._monthly_policy.reserve(principal.subject)
                reservation = _Reservation(day=None, is_regen=False, month=month)
            try:
                return await self._generate_profile(
                    session, principal, extended, language=language, started_at=started_at
                )
            except Exception:
                await self._refund_budget(
                    session, user_id=principal.subject, reservation=reservation, roll_back=True
                )
                raise

    async def _generate_profile(
        self,
        session: AsyncSession,
        principal: _PrincipalLike,
        extended: _ReaderStatsExtended,
        *,
        language: str,
        started_at: datetime,
    ) -> ReaderProfilePayload:
        """Step 6 of ``refresh_profile``, which refunds the caller when it fails."""
        stats = extended.public
        finished = await _list_finished(session, principal, limit=50)
        abandoned = await _list_abandoned(session, principal, limit=20)
        in_progress = await _list_in_progress(session, principal, limit=10)
        themes_by_book = await _themes_by_book(session, principal)
        lib_candidates = await _build_in_library_candidates(session, principal, limit=30)
        # Permission was checked when the refresh began. This can take tens of
        # seconds, so it runs before the model slot is taken.
        dis_candidates = await _build_discovery_seed(
            session,
            principal,
            retriever_factory=self._profile_retriever_factory,
            sources_enabled=self.sources_enabled,
            authors=extended.top_author_names,
            owned=extended.owned_titles,
        )

        await session.commit()  # hold no connection while waiting for a slot
        await self._bucket.acquire()
        async with self._sem:
            await self._check_permission(session, principal.subject, "profile")
            # Read ratings after discovery and the wait for a slot, so a score
            # cleared meanwhile stays out of the model request.
            # Reuse the existing 50 + 20 + 10 history and 30 candidate limits.
            # Neither the key nor any additional titles go to the provider.
            keys = {row.content_hash for row in [*finished, *abandoned, *in_progress]}
            keys.update(candidate.content_hash for candidate in lib_candidates)
            ratings = await _profile_ratings(session, principal, keys)
            await session.commit()
            digest = _build_reading_history_digest(
                finished=finished,
                abandoned=abandoned,
                in_progress=in_progress,
                themes_by_book=themes_by_book,
                ratings=ratings,
            )

            user_prompt = _serialize_profile_user_prompt(
                stats=stats,
                digest=digest,
                lib_candidates=lib_candidates,
                dis_candidates=dis_candidates,
                ratings=ratings,
            )
            directive = profile_language_directive(language)
            if directive is not None:
                user_prompt = f"{directive}\n\n{user_prompt}"

            t0 = time.monotonic()
            try:
                llm_output: ReaderProfilePromptOutput = await asyncio.wait_for(
                    self.ai.chat_structured(
                        system=READER_PROFILE_PROMPT,
                        user=user_prompt,
                        schema=ReaderProfilePromptOutput,
                        timeout_s=self._profile_timeout_s,
                    ),
                    # Issue #102: each of the client's (up to two) attempts is
                    # bounded by the per-call budget above. This outer wait is
                    # only a backstop for a provider that trickles bytes past
                    # the per-read timeout, so it must leave room for both
                    # attempts plus a second of slack for connect and parsing.
                    # Otherwise a model that answers fast but off-schema is
                    # reported as a timeout instead of as invalid output.
                    timeout=2 * self._profile_timeout_s + 1.0,
                )
            except Exception as exc:
                await self._record_call_failure(
                    exc,
                    tenant_id=principal.tenant_id,
                    user_id=principal.subject,
                    prompt_version=READER_PROFILE_PROMPT_VERSION,
                    started=t0,
                    prompt_chars=len(user_prompt),
                    timeout_var="QUINIO_SERVER_AI_PROFILE_TIMEOUT_S",
                )
                await self._log_profile_error(session, principal, started_at, exc)
                raise ProfileGenerationError(str(exc)) from exc
        if self._health is not None:
            await self._health.record_provider_success(model_id=self.model_id)

        # Never hold the write lock during retrieval or the provider call.
        # Serialize the final check and publication with rating invalidation.
        if principal.tenant_id == "local":
            await lock_ratings(session, principal.subject)
            if await _profile_ratings(session, principal, keys) != ratings:
                changed = ProfileRatingsChanged()
                await self._log_profile_error(session, principal, started_at, changed)
                raise changed

        latency_ms = _ms_since(started_at)
        lib_map = {c.candidate_id: c for c in lib_candidates if ratings.get(c.content_hash, 3) >= 3}
        dis_map = {c.candidate_id: c for c in dis_candidates}
        in_lib_recs = _materialize_lib_recs(llm_output.in_library_recommendations, lib_map)
        discovery_recs = _materialize_discovery_recs(
            llm_output.discovery_recommendations,
            dis_map,
            owned_metadata_ids=extended.owned_metadata_ids,
            owned=extended.owned_titles,
        )
        ai_suggested_recs = _materialize_ai_suggested(
            llm_output.ai_suggested_recommendations, owned=extended.owned_titles
        )

        fingerprint = _compute_input_fingerprint(
            stats,
            library_items_count=extended.library_items_count,
            latest_progress_updated_at=extended.latest_progress_updated_at,
        )
        payload = ReaderProfilePayload(
            schema_version=1,
            stats=stats,
            narrative=llm_output.narrative,
            confidence=llm_output.confidence,
            in_library_recommendations=in_lib_recs,
            discovery_recommendations=discovery_recs,
            ai_suggested_recommendations=ai_suggested_recs,
            input_fingerprint=fingerprint,
            # With no language asked for, the English prompt gets English prose.
            language="en" if language == "auto" else language,
        )

        await self._upsert_reader_profile(session, principal, payload)
        await self._write_profile_log(
            session,
            principal=principal,
            status="miss",
            latency_ms=latency_ms,
            error_class=None,
        )
        await self._increment_profile_count(session, principal)
        await session.commit()
        logger.info(
            "profile.refresh.success tenant=%s subject=%s latency_ms=%d "
            "in_lib=%d discovery=%d ai_suggested=%d confidence=%s",
            principal.tenant_id,
            principal.subject,
            latency_ms,
            len(in_lib_recs),
            len(discovery_recs),
            len(ai_suggested_recs),
            llm_output.confidence,
        )
        return payload

    async def _log_profile_error(
        self,
        session: AsyncSession,
        principal: _PrincipalLike,
        started_at: datetime,
        exc: Exception,
    ) -> None:
        latency_ms = _ms_since(started_at)
        await self._write_profile_log(
            session,
            principal=principal,
            status="error",
            latency_ms=latency_ms,
            error_class=type(exc).__name__,
        )
        await session.commit()
        logger.warning(
            "profile.refresh.error tenant=%s subject=%s latency_ms=%d err=%s",
            principal.tenant_id,
            principal.subject,
            latency_ms,
            type(exc).__name__,
        )

    async def _write_profile_log(
        self,
        session: AsyncSession,
        *,
        principal: _PrincipalLike,
        status: str,
        latency_ms: int,
        error_class: str | None,
    ) -> None:
        await self._log_generation(
            session,
            kind="profile",
            book_insight_id=None,
            tenant_id=principal.tenant_id,
            subject=principal.subject,
            status=status,
            latency_ms=latency_ms,
            error_class=error_class,
            model_id=self.model_id,
            prompt_version=READER_PROFILE_PROMPT_VERSION,
        )

    async def _read_reader_profile(
        self,
        session: AsyncSession,
        principal: _PrincipalLike,
    ) -> ReaderProfile | None:
        return (
            await session.execute(
                select(ReaderProfile).where(
                    ReaderProfile.tenant_id == principal.tenant_id,
                    ReaderProfile.subject == principal.subject,
                )
            )
        ).scalar_one_or_none()

    async def _upsert_reader_profile(
        self,
        session: AsyncSession,
        principal: _PrincipalLike,
        payload: ReaderProfilePayload,
    ) -> None:
        """Insert or replace the reader_profiles row.

        Keys on ``(tenant_id, subject)``. The payload's ``input_fingerprint``
        is mirrored to the column so the cheap WHERE-filter / Android client
        staleness compare doesn't require unpacking the JSONB blob.
        """
        now = datetime.now(UTC)
        stmt = (
            pg_insert(ReaderProfile)
            .values(
                tenant_id=principal.tenant_id,
                subject=principal.subject,
                payload=payload.model_dump(),
                schema_version=payload.schema_version,
                model_id=self.model_id,
                prompt_version=READER_PROFILE_PROMPT_VERSION,
                input_fingerprint=payload.input_fingerprint,
                generated_at=now,
            )
            .on_conflict_do_update(
                index_elements=["tenant_id", "subject"],
                set_={
                    "payload": payload.model_dump(),
                    "schema_version": payload.schema_version,
                    "model_id": self.model_id,
                    "prompt_version": READER_PROFILE_PROMPT_VERSION,
                    "input_fingerprint": payload.input_fingerprint,
                    "generated_at": now,
                },
            )
        )
        await session.execute(stmt)

    async def _enforce_profile_daily_cap(
        self,
        session: AsyncSession,
        principal: _PrincipalLike,
    ) -> None:
        if self._profile_refresh_daily_limit <= 0:
            return
        # Book admission also creates this row. Share its transaction lock,
        # then release before profile retrieval/provider work can take time.
        await session.execute(
            text("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))"),
            {"key": "ai-daily:" + principal.subject},
        )
        today = datetime.now(UTC).date()
        usage = (
            await session.execute(
                select(AIUsageDaily).where(
                    AIUsageDaily.user_id == principal.subject,
                    AIUsageDaily.day == today,
                )
            )
        ).scalar_one_or_none()
        if usage is None:
            usage = AIUsageDaily(user_id=principal.subject, day=today)
            session.add(usage)
            await session.flush()
        if usage.profile_count >= self._profile_refresh_daily_limit:
            raise QuotaExceeded(
                used=usage.profile_count,
                limit=self._profile_refresh_daily_limit,
                resets_at=_next_utc_midnight(today),
            )
        await session.commit()

    async def _increment_profile_count(
        self,
        session: AsyncSession,
        principal: _PrincipalLike,
    ) -> None:
        # Charge successful profiles only, atomically with their persisted
        # payload. Update only this column so book/regen counts are preserved.
        # The cap may be disabled, so admission need not have created the row.
        await session.execute(
            text("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))"),
            {"key": "ai-daily:" + principal.subject},
        )
        stmt = pg_insert(AIUsageDaily).values(
            user_id=principal.subject,
            day=datetime.now(UTC).date(),
            profile_count=1,
        )
        await session.execute(
            stmt.on_conflict_do_update(
                index_elements=[AIUsageDaily.user_id, AIUsageDaily.day],
                set_={"profile_count": AIUsageDaily.profile_count + 1},
            )
        )

    # ------- private helpers ----------------------------------------------

    def _row_to_response(self, row: BookInsight) -> BookInsightResponse:
        return BookInsightResponse(
            payload=BookInsightPayload.model_validate(row.payload),
            sources=[Citation.model_validate(c) for c in row.sources],
            model_id=row.model_id,
            prompt_version=row.prompt_version,
            generated_at=row.generated_at.isoformat(),
            # Phase 0, task F-1: surface the persisted identity-hash version
            # so clients can detect rows produced under an older algorithm
            # and trigger their own recompute logic (F-2 territory).
            identity_hash_version=row.identity_hash_version,
        )


def _next_utc_midnight(today: date) -> datetime:
    return datetime.combine(today + timedelta(days=1), datetime.min.time(), tzinfo=UTC)


def _tone_of(style: AiStyle | None) -> str:
    return style.tone if style is not None else "neutral"


def _bundle_language(bundle: MetadataBundle) -> str | None:
    return _normalize_book_language(bundle.language) if bundle.language else None


def _language_of(style: AiStyle | None) -> str:
    return style.language if style is not None else "auto"


def _maybe_upgrade_identity_hash_version(row: BookInsight, ident: DocumentIdentity) -> None:
    """Phase 0, task F-1: apply `max(existing, incoming)` to the persisted
    identity-hash version on a cache-hit.

    Operates in-place on `row`. The surrounding transaction commits as
    part of the normal cache-hit log write, so we do not flush here.

    Defensive: ``ident.identity_hash_version`` is wire-side and defaults to
    `1` when the client did not supply it (pre-versioning clients). The
    `>` comparison therefore protects against accidental downgrades.
    """
    incoming = getattr(ident, "identity_hash_version", 1)
    if incoming > row.identity_hash_version:
        row.identity_hash_version = incoming


# ---------- PR2 identity-resolution helpers ---------------------------------


def _has_canonical(ident: DocumentIdentity) -> bool:
    return bool(ident.metadata_id or ident.content_hash)


def _populate_ident(ident: DocumentIdentity, canonical: CanonicalIdentity) -> DocumentIdentity:
    """Return a copy of `ident` with the canonical scheme populated.

    Does NOT clobber an already-set canonical field (caller-supplied data
    takes precedence). Preserves all alias fields.
    """
    out = ident.model_copy()
    if is_catalog_preview(out.metadata_id) and not is_catalog_preview(canonical.value):
        out.metadata_id = None  # a catalog preview key gives way to the book's real identity
    if canonical.scheme == "metadata_id" and out.metadata_id is None:
        out.metadata_id = canonical.value
    elif canonical.scheme == "content_hash" and out.content_hash is None:
        out.content_hash = canonical.value
    return out


def _canonical_rank(canonical: CanonicalIdentity) -> int:
    """Real metadata_id, then content_hash, then a Quinio Web catalog preview key."""
    if is_catalog_preview(canonical.value):
        return 2
    return 0 if canonical.scheme == "metadata_id" else 1


def _canonical_from_row(row: BookInsight) -> CanonicalIdentity:
    """Pick the strongest canonical present on a persisted insight row."""
    if row.metadata_id:
        return CanonicalIdentity(scheme="metadata_id", value=row.metadata_id)
    return CanonicalIdentity(scheme="content_hash", value=row.content_hash)


def _canonical_scheme_value(identity: DocumentIdentity) -> tuple[str, str]:
    """Return the strongest canonical (scheme, value) pair on a DocumentIdentity.

    Prefers ``metadata_id``; falls back to ``content_hash``. Raises
    ``ValueError`` if neither is present (callers must pre-resolve aliases).
    """
    if identity.metadata_id is not None:
        return ("metadata_id", identity.metadata_id)
    if identity.content_hash is not None:
        return ("content_hash", identity.content_hash)
    raise ValueError("identity has no canonical scheme")


def _synthetic_content_hash(ident: DocumentIdentity, original_hints: dict[str, str] | None) -> str:
    """Build a deterministic synthetic content_hash for catalog-preview rows.

    The schema's `content_hash NOT NULL` invariant predates PR2's alias-only
    flow. When the caller has no real content_hash (catalog preview, before
    download), we synthesize one from the strongest available alias hint so
    the row is unique and roundtrippable. The collision-detection path will
    later supersede this row when the user downloads and supplies the real
    sha256.

    Format: `synthetic:<scheme>:<value>` — readable, debuggable, and
    obviously not a real sha256.
    """
    if ident.metadata_id:
        return f"synthetic:metadata_id:{ident.metadata_id}"
    if original_hints:
        for scheme in ("opds_dc_id", "isbn", "opds_href"):
            v = original_hints.get(scheme)
            if v:
                return f"synthetic:{scheme}:{v}"
    # Last-resort: title-less, completely unidentifiable. Should be
    # impossible because IdentityUnresolvable would have fired earlier.
    raise IdentityUnresolvable("cannot synthesize content_hash without any identity hint")


# ===========================================================================
# Reader Profile — deterministic stats computation (pr-α / Bundle 3).
# ---------------------------------------------------------------------------
# `_compute_reader_stats` mirrors PR9's `pick_priority` pattern at
# `quinio_server/api/library.py:get_stats` exactly. Both call sites MUST stay
# in lockstep: the case-expression form was chosen over the spec's
# `(metadata_id IS NOT NULL) DESC` after PR9 flagged the latter as a
# tie-prone false ordering (coordinator §3.4 REJECT (e)). Any change to the
# pick-priority shape here MUST also update `get_stats` (and vice versa).
#
# pr-α is a no-op caller — `GET /ai/v1/profile` does NOT invoke this
# function (it's a cache-only read). pr-β's `POST /ai/v1/profile/refresh`
# is the first real caller.
# ===========================================================================


# ===========================================================================
# Reader Profile — module-level helpers (pr-β / Bundle 3).
# ===========================================================================


def _ms_since(t0: datetime) -> int:
    """Return whole milliseconds elapsed since ``t0`` (UTC-aware)."""
    delta = datetime.now(UTC) - t0
    return max(int(delta.total_seconds() * 1000), 0)


def _row_to_payload(row: ReaderProfile) -> ReaderProfilePayload:
    """Deserialize a persisted ``reader_profiles.payload`` blob.

    The payload column is the authoritative source for the response shape
    (the column mirrors top-level metadata for cheap WHERE filtering).
    """
    return ReaderProfilePayload.model_validate(row.payload)
