"""Reader-profile inputs and deterministic recommendation selection.

Generation, billing, and synchronization stay in the insight orchestrator.
"""

from __future__ import annotations

import hashlib
import logging
from dataclasses import dataclass, field
from datetime import datetime
from typing import TYPE_CHECKING, Protocol

from sqlalchemy import Integer, and_, case, func, or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.api.ai_schemas import (
    AuthorCount,
    BookRec,
    Citation,
    DocumentIdentity,
    ReaderProfilePayload,
    ReaderStats,
    _LLMRec,
)
from quinio_server.core.ai.matching import (
    _formats,
    _match_form,
    _same_author,
    _title_candidates,
    _volume_number,
)
from quinio_server.core.library_stats import library_counts, picked_insight, top_authors
from quinio_server.db.models import (
    BookInsight,
    BookRating,
    BookTheme,
    Document,
    LibraryItem,
    Progress,
)

if TYPE_CHECKING:
    from quinio_server.core.ai.retrieval import BookRef

logger = logging.getLogger(__name__)
# What a title names: its match form, its volume and its format words.
_TitleKey = tuple[str, float, frozenset[str]]

# Discovery candidates offered to the model.
_MAX_DISCOVERY = 25


@dataclass(slots=True)
class _OwnedTitles:
    """The reader's own books by title, to keep them out of the suggestions.

    ``whole`` holds full titles and ``main`` the part before a subtitle, each
    with the authors credited. "Dune" and "Dune: A Novel" are one book, while
    two subtitles under one name are not: owning "Mistborn: The Final Empire"
    says nothing about "Mistborn: The Well of Ascension".
    """

    whole: dict[_TitleKey, list[str]] = field(default_factory=dict)
    main: dict[_TitleKey, list[str]] = field(default_factory=dict)

    @staticmethod
    def _keys(title: str) -> list[_TitleKey]:
        volume, formats = _volume_number(title) or 1.0, frozenset(_formats(title))
        return [(_match_form(name), volume, formats) for name in _title_candidates(title)]

    def add(self, title: str, authors: list[str]) -> None:
        for index, key in zip((self.whole, self.main), self._keys(title), strict=False):
            index.setdefault(key, []).extend(authors)

    def has(self, title: str, author: str) -> bool:
        keys = self._keys(title)
        found = [self.whole.get(key) for key in keys] + [self.main.get(key) for key in keys[:1]]
        return any(_same_author(author, credited) for credited in found if credited)


@dataclass(slots=True)
class _LibCandidate:
    """One owned-but-not-finished library item, slotted with a ``lib-NNN`` id.

    Materialized server-side from ``library_items`` (filtered against the
    user's finished set). The LLM receives ``candidate_id`` + minimal hints
    only; the server reconstructs trusted ``BookRec`` fields from this row
    when materializing the response.
    """

    candidate_id: str
    metadata_id: str | None
    content_hash: str
    title: str
    author: str
    identity: DocumentIdentity


@dataclass(slots=True)
class _DiscoveryCandidate:
    """One OpenLibrary-seeded discovery candidate, slotted with a ``dis-NNN`` id.

    ``metadata_id`` is set when a normalized (title, author) match is found in
    ``library_items`` for the same user — used for the belt-and-suspenders
    owner-exclusion check at materialize time.
    """

    candidate_id: str
    title: str
    author: str
    work_key: str
    source_url: str
    metadata_id: str | None


@dataclass(slots=True)
class _ProgressRow:
    """Compact projection used by the reading-history digest helpers."""

    metadata_id: str | None
    content_hash: str
    title: str
    author: str
    finished_at: datetime | None = None
    abandoned_at: datetime | None = None
    last_read_at: datetime | None = None


@dataclass(slots=True)
class _ReaderStatsExtended:
    """Server-side companion to the public ``ReaderStats`` payload.

    Carries the data the orchestrator needs for owner exclusion (the
    metadata_id set and the owned titles), the latest-progress
    timestamp used by the input_fingerprint, and the total library_items
    count — none of which are surfaced in the API but all of which the
    refresh path needs in-memory between stats compute and payload build.
    """

    public: ReaderStats
    library_items_count: int
    latest_progress_updated_at: datetime | None
    owned_metadata_ids: set[str] = field(default_factory=set)
    owned_titles: _OwnedTitles = field(default_factory=_OwnedTitles)
    top_author_names: list[str] = field(default_factory=list)


class _PrincipalLike(Protocol):
    """Minimal contract for the ``principal`` argument to ``refresh_profile``.

    Mirrors ``quinio_server.api.ai_auth.AiPrincipal`` without taking the
    runtime import dependency (which would create a service → api cycle).
    """

    @property
    def subject(self) -> str: ...

    @property
    def tenant_id(self) -> str: ...


async def _compute_extended_stats(
    session: AsyncSession,
    principal: _PrincipalLike,
) -> _ReaderStatsExtended:
    """Compute the public ``ReaderStats`` plus the in-memory extras.

    ``books_with_themes_count`` is now populated by
    ``_compute_reader_stats`` (pr-β, per Lock #15) so this method just
    layers the orchestrator-only sets on top.
    """
    public = await _compute_reader_stats(session, principal.subject)

    # What the reader owns, kept out of the discovery and AI suggestions.
    owned_rows = (
        await session.execute(
            select(LibraryItem.metadata_id, LibraryItem.title, LibraryItem.authors).where(
                LibraryItem.user_id == principal.subject,
                LibraryItem.deleted_at.is_(None),
            )
        )
    ).all()
    owned_metadata_ids = {row.metadata_id for row in owned_rows if row.metadata_id}
    owned_titles = _OwnedTitles()
    for row in owned_rows:
        names = [a for a in row.authors or [] if isinstance(a, str) and a]
        if row.title and names:
            owned_titles.add(row.title, names)

    # The public total already applies the alive-library rule.
    library_items_count = public.total_books

    # latest_progress_updated_at — fingerprint input.
    latest_dt = await session.scalar(
        select(func.max(Progress.client_updated_at))
        .select_from(Progress)
        .join(Document, Document.pk == Progress.document_pk)
        .where(Document.user_id == principal.subject)
    )

    # Discovery follows the authors the reader finishes. Owned books only fill
    # the list up while there are fewer than five of those.
    finished_authors = await top_authors(session, principal.subject, finished_only=True)
    author_names = dict.fromkeys(a.name for a in [*finished_authors, *public.most_read_authors])

    return _ReaderStatsExtended(
        public=public,
        library_items_count=int(library_items_count),
        latest_progress_updated_at=latest_dt,
        owned_metadata_ids=owned_metadata_ids,
        owned_titles=owned_titles,
        top_author_names=list(author_names)[:5],
    )


async def _list_finished(
    session: AsyncSession,
    principal: _PrincipalLike,
    *,
    limit: int,
) -> list[_ProgressRow]:
    rows = (
        await session.execute(
            select(
                LibraryItem.metadata_id,
                LibraryItem.content_hash,
                LibraryItem.title,
                LibraryItem.authors,
                Progress.finished_at,
            )
            .select_from(LibraryItem)
            .join(
                Document,
                and_(
                    Document.user_id == LibraryItem.user_id,
                    Document.content_hash == LibraryItem.content_hash,
                ),
            )
            .join(Progress, Progress.document_pk == Document.pk)
            .where(
                LibraryItem.user_id == principal.subject,
                LibraryItem.deleted_at.is_(None),
                Progress.finished_at.is_not(None),
            )
            .order_by(Progress.finished_at.desc(), LibraryItem.content_hash.asc())
            .limit(limit)
        )
    ).all()
    return [
        _ProgressRow(
            metadata_id=r.metadata_id,
            content_hash=r.content_hash,
            title=r.title,
            author=_first_author(r.authors),
            finished_at=r.finished_at,
        )
        for r in rows
    ]


async def _list_abandoned(
    session: AsyncSession,
    principal: _PrincipalLike,
    *,
    limit: int,
) -> list[_ProgressRow]:
    rows = (
        await session.execute(
            select(
                LibraryItem.metadata_id,
                LibraryItem.content_hash,
                LibraryItem.title,
                LibraryItem.authors,
                Progress.abandoned_at,
            )
            .select_from(LibraryItem)
            .join(
                Document,
                and_(
                    Document.user_id == LibraryItem.user_id,
                    Document.content_hash == LibraryItem.content_hash,
                ),
            )
            .join(Progress, Progress.document_pk == Document.pk)
            .where(
                LibraryItem.user_id == principal.subject,
                LibraryItem.deleted_at.is_(None),
                Progress.finished_at.is_(None),
                Progress.abandoned_at.is_not(None),
            )
            .order_by(Progress.abandoned_at.desc(), LibraryItem.content_hash.asc())
            .limit(limit)
        )
    ).all()
    return [
        _ProgressRow(
            metadata_id=r.metadata_id,
            content_hash=r.content_hash,
            title=r.title,
            author=_first_author(r.authors),
            abandoned_at=r.abandoned_at,
        )
        for r in rows
    ]


async def _list_in_progress(
    session: AsyncSession,
    principal: _PrincipalLike,
    *,
    limit: int,
) -> list[_ProgressRow]:
    rows = (
        await session.execute(
            select(
                LibraryItem.metadata_id,
                LibraryItem.content_hash,
                LibraryItem.title,
                LibraryItem.authors,
                Progress.client_updated_at,
            )
            .select_from(LibraryItem)
            .join(
                Document,
                and_(
                    Document.user_id == LibraryItem.user_id,
                    Document.content_hash == LibraryItem.content_hash,
                ),
            )
            .join(Progress, Progress.document_pk == Document.pk)
            .where(
                LibraryItem.user_id == principal.subject,
                LibraryItem.deleted_at.is_(None),
                Progress.finished_at.is_(None),
                Progress.abandoned_at.is_(None),
                Progress.percent > 0,
            )
            .order_by(Progress.client_updated_at.desc(), LibraryItem.content_hash.asc())
            .limit(limit)
        )
    ).all()
    return [
        _ProgressRow(
            metadata_id=r.metadata_id,
            content_hash=r.content_hash,
            title=r.title,
            author=_first_author(r.authors),
            last_read_at=r.client_updated_at,
        )
        for r in rows
    ]


async def _themes_by_book(
    session: AsyncSession,
    principal: _PrincipalLike,
) -> dict[str, list[str]]:
    """Map ``content_hash`` → up to 5 themes (confidence >= 0.5), surest first.

    Skips legacy v3-and-below BookInsight rows by filtering on
    ``schema_version >= 4``. Every library row has a content_hash, so the
    digest helpers find the themes of books without a metadata_id too.
    """
    rows = (
        await session.execute(
            select(LibraryItem.content_hash, BookTheme.theme)
            .select_from(LibraryItem)
            .join(
                BookInsight,
                and_(
                    BookInsight.superseded_at.is_(None),
                    func.cast(
                        func.json_extract_path_text(BookInsight.payload, "schema_version"),
                        Integer,
                    )
                    >= 4,
                    or_(
                        and_(
                            BookInsight.metadata_id.is_not(None),
                            BookInsight.metadata_id == LibraryItem.metadata_id,
                        ),
                        BookInsight.content_hash == LibraryItem.content_hash,
                    ),
                ),
            )
            .join(BookTheme, BookTheme.book_insight_id == BookInsight.id)
            .where(
                LibraryItem.user_id == principal.subject,
                LibraryItem.deleted_at.is_(None),
                BookTheme.confidence >= 0.5,
            )
            .order_by(BookTheme.confidence.desc(), BookTheme.theme.asc())
        )
    ).all()
    out: dict[str, list[str]] = {}
    for content_hash, theme in rows:
        bucket = out.setdefault(content_hash, [])
        if theme not in bucket and len(bucket) < 5:
            bucket.append(theme)
    return out


async def _build_in_library_candidates(
    session: AsyncSession,
    principal: _PrincipalLike,
    *,
    limit: int,
) -> list[_LibCandidate]:
    """Owned library items the reader neither finished nor gave up on, ordered
    for stable IDs.

    Deterministic tie-breaker (architect Finding #3): primary order by
    ``created_at DESC`` (a proxy for the spec's ``acquired_at`` — the
    existing schema lacks an explicit acquired-at column), secondary by
    ``content_hash ASC`` so duplicate timestamps don't cause
    candidate_id drift across reruns.
    """
    rows = (
        await session.execute(
            select(
                LibraryItem.metadata_id,
                LibraryItem.content_hash,
                LibraryItem.title,
                LibraryItem.authors,
            )
            .select_from(LibraryItem)
            .join(
                Document,
                and_(
                    Document.user_id == LibraryItem.user_id,
                    Document.content_hash == LibraryItem.content_hash,
                ),
                isouter=True,
            )
            .join(Progress, Progress.document_pk == Document.pk, isouter=True)
            .where(
                LibraryItem.user_id == principal.subject,
                LibraryItem.deleted_at.is_(None),
                Progress.finished_at.is_(None),
                Progress.abandoned_at.is_(None),
            )
            .order_by(LibraryItem.created_at.desc(), LibraryItem.content_hash.asc())
            .limit(limit)
        )
    ).all()
    return [
        _LibCandidate(
            candidate_id=f"lib-{idx:03d}",
            metadata_id=r.metadata_id,
            content_hash=r.content_hash,
            title=r.title,
            author=_first_author(r.authors),
            identity=DocumentIdentity(metadata_id=r.metadata_id, content_hash=r.content_hash),
        )
        for idx, r in enumerate(rows, 1)
    ]


async def _build_discovery_seed(
    session: AsyncSession,
    principal: _PrincipalLike,
    *,
    retriever_factory,
    sources_enabled: tuple[str, ...],
    authors: list[str],
    owned: _OwnedTitles,
) -> list[_DiscoveryCandidate]:
    """Sequential per-author OpenLibrary fetches → up to 25 discovery candidates.

    Every author gets an equal share of the list; what one author leaves free
    goes to the others in order. Sequential by design (architect Finding #4
    closes OQ 11.3): it avoids fan-out load on OpenLibrary's free tier, and
    the retriever bounds the time of each lookup. Skipped when
    ``openlibrary`` is not among the enabled sources, the same switch that
    keeps card retrieval off Open Library.
    """
    if retriever_factory is None or "openlibrary" not in sources_enabled:
        return []
    seen_work_keys: set[str] = set()
    by_author: list[list[BookRef]] = []
    retriever = retriever_factory(session)
    for author in authors:
        if not author:
            continue
        try:
            books = await retriever.author_bibliography(author)
        except Exception as exc:  # noqa: BLE001 — never let one author bring down the refresh
            logger.info(
                "profile.refresh.author_bibliography_failed author=%s err=%s",
                author,
                type(exc).__name__,
            )
            continue
        works = []
        for book in books:
            if book.work_key in seen_work_keys:
                continue
            seen_work_keys.add(book.work_key)
            # A book the reader owns would waste a candidate slot. The check
            # when the answer is materialized stays as belt-and-suspenders.
            if not owned.has(book.title, book.author):
                works.append(book)
        by_author.append(works)
    if not by_author:
        return []
    share = _MAX_DISCOVERY // len(by_author)
    picked = [book for works in by_author for book in works[:share]]
    picked += [book for works in by_author for book in works[share:]]
    return [
        _DiscoveryCandidate(
            candidate_id=f"dis-{idx:03d}",
            title=book.title,
            author=book.author,
            work_key=book.work_key,
            source_url=book.source_url,
            metadata_id=None,
        )
        for idx, book in enumerate(picked[:_MAX_DISCOVERY], 1)
    ]


def _materialize_lib_recs(
    llm_recs: list[_LLMRec],
    lib_map: dict[str, _LibCandidate],
) -> list[BookRec]:
    out: list[BookRec] = []
    for rec in llm_recs:
        cand = lib_map.get(rec.candidate_id or "")
        if cand is None:
            logger.info(
                "profile.refresh.dropped_unknown_lib_candidate cid=%s",
                rec.candidate_id,
            )
            continue
        out.append(
            BookRec(
                candidate_id=cand.candidate_id,
                title=cand.title,
                author=cand.author,
                identity=cand.identity,
                source_type="in_library",
                source_url=None,
                owned_state="owned_unread",
                rationale=(rec.rationale or "").strip(),
                sources=None,
            )
        )
    return out


def _materialize_discovery_recs(
    llm_recs: list[_LLMRec],
    dis_map: dict[str, _DiscoveryCandidate],
    *,
    owned_metadata_ids: set[str],
    owned: _OwnedTitles,
) -> list[BookRec]:
    out: list[BookRec] = []
    for rec in llm_recs:
        cand = dis_map.get(rec.candidate_id or "")
        if cand is None:
            logger.info(
                "profile.refresh.dropped_unknown_dis_candidate cid=%s",
                rec.candidate_id,
            )
            continue
        if (cand.metadata_id is not None and cand.metadata_id in owned_metadata_ids) or owned.has(
            cand.title, cand.author
        ):
            logger.info(
                "profile.refresh.dropped_owned_discovery cid=%s title=%s",
                rec.candidate_id,
                cand.title,
            )
            continue
        out.append(
            BookRec(
                candidate_id=cand.candidate_id,
                title=cand.title,
                author=cand.author,
                identity=None,
                source_type="discovery_openlibrary",
                source_url=cand.source_url,
                owned_state="not_owned",
                rationale=(rec.rationale or "").strip(),
                sources=[
                    Citation(
                        kind="openlibrary",
                        title=cand.title,
                        url=cand.source_url,
                    )
                ],
            )
        )
    return out


def _materialize_ai_suggested(llm_recs: list[_LLMRec], *, owned: _OwnedTitles) -> list[BookRec]:
    out: list[BookRec] = []
    for rec in llm_recs:
        title = (rec.title or "").strip()
        author = (rec.author or "").strip()
        if not title or not author:
            logger.info("profile.refresh.dropped_ai_suggested_missing_fields")
            continue
        # The model sees only part of a large library.
        if owned.has(title, author):
            logger.info("profile.refresh.dropped_owned_ai_suggested title=%s", title)
            continue
        out.append(
            BookRec(
                candidate_id=None,
                title=title,
                author=author,
                identity=None,
                source_type="ai_suggested",
                source_url=None,
                owned_state="not_owned",
                rationale=(rec.rationale or "").strip(),
                sources=None,
            )
        )
    return out


async def _compute_reader_stats(session: AsyncSession, user_id: str) -> ReaderStats:
    """Deterministic per-user library statistics for the Reader Profile.

    Mirrors PR9's `pick_priority` pattern at `library.py:get_stats` for the
    `finish_rate_by_theme` sub-query (REJECT (e) regression site). Other
    counts ride on top of the same `library_items LEFT JOIN documents JOIN
    progress` bridge that PR9 uses.

    The terminal-state invariant (coordinator §3.10) is honored on read:
    `finished_at IS NOT NULL` → counts as finished; `abandoned_at IS NOT
    NULL AND finished_at IS NULL` → counts as abandoned; everything else
    (including the corrupt-row case where both are set, which the DB
    constraint forbids on new writes) → ride finish_count.
    """

    counts = await library_counts(session, user_id)
    total_books, finished_count = counts.total_books, counts.finished_count
    in_progress_count, abandoned_count = counts.in_progress_count, counts.abandoned_count
    most_read_authors = [
        AuthorCount(name=author.name, count=author.count) for author in counts.top_authors
    ]

    picked = picked_insight(user_id)
    # For each picked (library_item, theme): is the book finished?
    # The picked CTE already carries user_id+content_hash so the JOIN to
    # documents stays user-scoped.
    finished_expr = case(
        (Progress.finished_at.is_not(None), 1),
        else_=0,
    )
    count_total = func.count(func.distinct(picked.c.library_item_pk))
    count_finished = func.sum(finished_expr)
    theme_rows = (
        await session.execute(
            select(
                BookTheme.theme.label("theme"),
                count_total.label("total"),
                count_finished.label("finished"),
            )
            .select_from(picked)
            .join(BookTheme, BookTheme.book_insight_id == picked.c.book_insight_id)
            .join(
                Document,
                and_(
                    Document.user_id == picked.c.library_item_user_id,
                    Document.content_hash == picked.c.library_item_content_hash,
                ),
                isouter=True,
            )
            .join(Progress, Progress.document_pk == Document.pk, isouter=True)
            .where(BookTheme.confidence >= 1.0)
            .group_by(BookTheme.theme)
            .order_by(count_total.desc(), BookTheme.theme.asc())
            .limit(10)
        )
    ).all()
    finish_rate_by_theme: dict[str, float] = {}
    for row in theme_rows:
        total = int(row.total or 0)
        finished = int(row.finished or 0)
        if total == 0:
            continue
        finish_rate_by_theme[row.theme] = finished / total

    # --------------------------------------------------------------
    # 5. books_with_themes_count (Lock #15 / coordinator §3.6).
    # --------------------------------------------------------------
    # Count of LibraryItem rows for this user with at least one BookInsight
    # at schema_version >= 4 AND superseded_at IS NULL. pr-α shipped this
    # at 0; pr-β populates it via the JSONB schema_version cast. The JOIN
    # mirrors PR9's alias-aware pattern (metadata-id first, content-hash
    # fallback). Used by pr-β's input_fingerprint and pr-γ's coverage
    # meter ("themes available for N of M books").
    books_with_themes_count = (
        await session.scalar(
            select(func.count(func.distinct(LibraryItem.pk)))
            .select_from(LibraryItem)
            .join(
                BookInsight,
                and_(
                    BookInsight.superseded_at.is_(None),
                    or_(
                        and_(
                            BookInsight.metadata_id.is_not(None),
                            BookInsight.metadata_id == LibraryItem.metadata_id,
                        ),
                        BookInsight.content_hash == LibraryItem.content_hash,
                    ),
                ),
            )
            .where(
                LibraryItem.user_id == user_id,
                LibraryItem.deleted_at.is_(None),
                func.cast(
                    func.json_extract_path_text(BookInsight.payload, "schema_version"),
                    Integer,
                )
                >= 4,
            )
        )
    ) or 0

    return ReaderStats(
        total_books=int(total_books),
        finished_count=int(finished_count),
        in_progress_count=int(in_progress_count),
        abandoned_count=int(abandoned_count),
        avg_session_minutes=None,
        finish_rate_by_theme=finish_rate_by_theme,
        most_read_authors=most_read_authors,
        books_with_themes_count=books_with_themes_count,
    )


def _first_author(authors) -> str:
    """Pick the first author name from a JSONB list. Empty string when absent."""
    if isinstance(authors, list) and authors:
        first = authors[0]
        if isinstance(first, str):
            return first
    return ""


def _compute_input_fingerprint(
    stats: ReaderStats,
    *,
    library_items_count: int,
    latest_progress_updated_at: datetime | None,
) -> str:
    """Soft staleness hint (Lock #12, coordinator §3.6). NOT a security primitive.

    16-hex-char SHA-256 prefix over the deterministic stats blob. Per-user
    only; collision risk is acknowledged as acceptable freshness metadata.
    Inputs MUST include ``books_with_themes_count`` (Lock #15 — pr-γ uses
    the fingerprint to detect when v4+ theme coverage shifted under the
    profile).

    Canonical representation contract (server + Android MUST agree):

      * ``latest_progress_updated_at`` is serialized as epoch milliseconds
        when present, or the literal string ``"none"`` when absent. This
        avoids ISO-8601 trailing-offset divergence (``+00:00`` on the
        server vs ``Z`` from ``java.time.Instant.toString()``) which
        previously caused gratuitous staleness banners.
    """
    if latest_progress_updated_at is None:
        progress_token = "none"
    else:
        progress_token = str(int(latest_progress_updated_at.timestamp() * 1000))
    raw = (
        f"{stats.finished_count}|{stats.in_progress_count}|{stats.abandoned_count}|"
        f"{progress_token}|"
        f"{library_items_count}|{stats.books_with_themes_count}"
    )
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:16]


def _build_low_data_payload(
    stats: ReaderStats,
    extended: _ReaderStatsExtended,
) -> ReaderProfilePayload:
    """Stats-only payload for the low-data short-circuit (NTH #6).

    No narrative, no recs, ``confidence='low'``. ``input_fingerprint`` is
    still computed so pr-γ's freshness compare works even from a low-data
    user's first refresh.
    """
    return ReaderProfilePayload(
        schema_version=1,
        stats=stats,
        narrative=None,
        in_library_recommendations=[],
        discovery_recommendations=[],
        ai_suggested_recommendations=[],
        confidence="low",
        input_fingerprint=_compute_input_fingerprint(
            stats,
            library_items_count=extended.library_items_count,
            latest_progress_updated_at=extended.latest_progress_updated_at,
        ),
    )


async def _profile_ratings(
    session: AsyncSession, principal: _PrincipalLike, keys: set[str]
) -> dict[str, int]:
    """Only existing, bounded profile inputs can acquire a star value, never arbitrary keys."""
    if (
        not keys
        or principal.tenant_id != "local"
        or getattr(principal, "auth_mode", None) not in ("basic", "native")
    ):
        return {}
    rows = await session.execute(
        select(BookRating.book_key, BookRating.stars).where(
            BookRating.user_id == principal.subject,
            BookRating.book_key.in_(keys),
        )
    )
    return {key: stars for key, stars in rows if stars is not None}


def _build_reading_history_digest(
    *,
    finished: list[_ProgressRow],
    abandoned: list[_ProgressRow],
    in_progress: list[_ProgressRow],
    themes_by_book: dict[str, list[str]],
    ratings: dict[str, int] | None = None,
) -> dict:
    """Flatten three pre-ordered progress lists into the prompt's digest shape.

    Themes are attached from the ``content_hash`` map (top 5 already capped
    upstream). Books with no themed insight surface ``themes=[]``.
    """

    def _row(p: _ProgressRow, status: str) -> dict:
        return {
            "title": p.title,
            "author": p.author,
            "themes": themes_by_book.get(p.content_hash, [])[:5],
            "status": status,
            **(
                {"manual_stars": ratings[p.content_hash]}
                if ratings and p.content_hash in ratings
                else {}
            ),
        }

    return {
        "finished": [_row(p, "finished") for p in finished],
        "abandoned": [_row(p, "abandoned") for p in abandoned],
        "in_progress": [_row(p, "in_progress") for p in in_progress],
    }


def _serialize_profile_user_prompt(
    *,
    stats: ReaderStats,
    digest: dict,
    lib_candidates: list[_LibCandidate],
    dis_candidates: list[_DiscoveryCandidate],
    ratings: dict[str, int],
) -> str:
    """Render the JSON-ish user prompt the profile system prompt expects.

    The model expects sections labeled `stats`, `reading_history`,
    `in_library_candidates`, `discovery_candidates`. We emit them as
    indented JSON so the model's structured-output decoder doesn't have
    to parse free-form text.
    """
    import json as _json

    stats_block = {
        "total_books": stats.total_books,
        "finished_count": stats.finished_count,
        "in_progress_count": stats.in_progress_count,
        "abandoned_count": stats.abandoned_count,
        "books_with_themes_count": stats.books_with_themes_count,
        "top_authors": [{"name": a.name, "count": a.count} for a in stats.most_read_authors],
        "top_themes_finish_rate": stats.finish_rate_by_theme,
    }
    lib_block = [
        {
            "candidate_id": c.candidate_id,
            "title": c.title,
            "author": c.author,
            **({"manual_stars": ratings[c.content_hash]} if c.content_hash in ratings else {}),
        }
        for c in lib_candidates
    ]
    dis_block = [
        {
            "candidate_id": c.candidate_id,
            "title": c.title,
            "author": c.author,
            "source_url": c.source_url,
        }
        for c in dis_candidates
    ]
    body = {
        "stats": stats_block,
        "reading_history": digest,
        "in_library_candidates": lib_block,
        "discovery_candidates": dis_block,
    }
    return _json.dumps(body, indent=2, ensure_ascii=False)
