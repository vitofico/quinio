"""Deterministic retrieval from Wikipedia + OpenLibrary, cached in Postgres.

Each public lookup function:
  1. Computes a normalized cache key.
  2. Reads `external_source_cache`. Returns immediately if found and fresh.
  3. Otherwise issues its HTTP calls (each with a strict timeout, and the
     title lookups with a time budget for all of them). On any failure
     returns []; the caller falls through to the AI without retrieval
     grounding. Failures are logged at info: they are not bugs, they are
     normal degraded behavior.
  4. Persists the result and returns. A failure that may pass (network
     error, a status other than 200, 400 or 404, a body that is not JSON,
     running out of time) is not persisted, so the next attempt retries;
     "no such page" and "no matching book" are.

URL choices:
  - Wikipedia REST: /api/rest_v1/page/summary/{title}, then
    /w/rest.php/v1/search/page?q=... when the title has no page of its own
  - OpenLibrary: /search.json?isbn=... or ?title=...&author=..., then
    /works/OL...W.json for the matched work's description
"""

from __future__ import annotations

import asyncio
import contextlib
import logging
import re
from collections.abc import AsyncIterator, Callable
from dataclasses import asdict, dataclass
from datetime import UTC, datetime, timedelta
from typing import Literal
from urllib.parse import quote

import httpx
from sqlalchemy import delete, select, tuple_
from sqlalchemy.dialects.postgresql import insert as pg_insert
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from quinio_server.api.ai_schemas import Citation
from quinio_server.core.ai.health_state import AiHealthState

# Retain the helper imports used by metadata guards and existing fixtures.
from quinio_server.core.ai.matching import (  # noqa: F401
    _by_someone_else,
    _direct_page_is_another_work,
    _formats,
    _is_same_person,
    _is_set_index,
    _latin,
    _marker_volume,
    _match_form,
    _matching_openlibrary_doc,
    _matching_wikipedia_pages,
    _name_words,
    _names_another_medium,
    _one_letter_off,
    _same_author,
    _strip_markers,
    _surname,
    _tidy_title,
    _title_candidates,
    _volume_number,
)
from quinio_server.core.tls import tls_context
from quinio_server.db.models import ExternalSourceCacheEntry

logger = logging.getLogger(__name__)

_TTL = timedelta(days=30)
_WIKI_BASE = "https://en.wikipedia.org/api/rest_v1"
_WIKI_SEARCH = "https://en.wikipedia.org/w/rest.php/v1/search/page"
_OL_BASE = "https://openlibrary.org"
_USER_AGENT = "quinio-server/ai-retrieval (+https://github.com/vitofico/quinio)"
# Prefix of the wikipedia title keys, the openlibrary keys and the author
# bibliographies. Bump it when the
# lookup strategy changes: an empty result cached by the old strategy would
# otherwise keep a book ungrounded for the rest of its 30 days.
_LOOKUP_KEY_VERSION = "v3"
_SNIPPET_CAP = 1200
# Search hits whose summary is fetched before the lookup gives up.
_MAX_HIT_SUMMARIES = 2
_OL_SEARCH_FIELDS = "key,title,author_name,first_publish_year,cover_i"
_OL_COVERS = "https://covers.openlibrary.org/b/id"
# pr-β author-bibliography cache TTLs (coordinator §3.7).
_BIBLIO_TTL = timedelta(days=30)
_BIBLIO_NEG_TTL = timedelta(hours=24)
_BIBLIO_429_CAP = timedelta(hours=6)
# Rows this old are long past every TTL above. They stay that long because a
# bibliography is served stale while Open Library is down.
_PRUNE_AFTER = timedelta(days=90)
_PRUNE_BATCH = 1000
_PRUNE_EVERY_S = 24 * 3600


@dataclass(frozen=True)
class _OpenLibraryMatch:
    doc: dict
    work: dict | None
    basis: Literal["isbn_search", "title_author_hint", "title_only"]


@dataclass(frozen=True)
class OpenLibraryBook:
    """The facts Open Library holds about the work a book matched."""

    url: str
    title: str
    authors: list[str]
    first_publish_year: int | None
    cover_url: str | None
    description: str | None
    subjects: list[str]


@dataclass(frozen=True)
class BookRef:
    """One row of an OpenLibrary author bibliography (pr-β)."""

    title: str
    author: str
    work_key: str  # e.g. "/works/OL12345W" — stable across reissues
    source_url: str  # f"https://openlibrary.org{work_key}"


def _normalize_key(s: str) -> str:
    return re.sub(r"\s+", " ", s.strip().lower())


def _lookup_key(title: str, **bits: str | None) -> str:
    """Cache key of a title lookup. The author and the series decide which
    pages are accepted, so they are part of it."""
    parts = [f"title:{_normalize_key(title)}"]
    parts += [f"{name}:{_normalize_key(value)}" for name, value in bits.items() if value]
    return f"{_LOOKUP_KEY_VERSION}:" + "|".join(parts)


class _SourceDown(Exception):
    """A lookup request failed in transit, got a status other than 200, 400 or
    404, or got a body that is not JSON, or the lookup ran out of time. The
    lookup stops and caches nothing, so the next attempt retries instead of
    remembering an outage for 30 days."""


class _RateLimited(Exception):
    """Open Library answered 429, naming how long to wait or not."""

    def __init__(self, retry_after: str | None) -> None:
        self.retry_after = retry_after


def _work_description(work: dict | None) -> str | None:
    """A work's description as plain text. Open Library descriptions are
    Markdown: a rule of dashes starts a list of other editions ("Also
    contained in:"), and the text ends with link references ("([source][1])",
    "[1]: https://..."). All of that is dropped, and so are HTML tags."""
    description = (work or {}).get("description")
    if isinstance(description, dict):
        description = description.get("value")
    if not isinstance(description, str):
        return None
    text = re.split(r"^\s*-{3,}\s*$", description, maxsplit=1, flags=re.MULTILINE)[0]
    return plain_text(text) or None


def plain_text(text: str, *, drop_addresses: bool = True) -> str:
    """Markdown and HTML reduced to plain text on one line: link references
    ("([source][1])", "[1]: https://..."), links unwrapped to their words,
    tags and emphasis marks removed, and bare addresses too unless
    ``drop_addresses`` is false."""
    text = re.sub(r"^\s*\[\d+\]:\s*\S+\s*$", "", text, flags=re.MULTILINE)
    text = re.sub(r"\(\s*\[[^\]]*\]\s*\[\d+\]\s*\)", "", text)
    text = re.sub(r"!?\[([^\]]*)\]\([^)]*\)", r"\1", text)
    if drop_addresses:
        text = re.sub(r"(?:https?://|www\.)\S+", "", text, flags=re.I)
    # Block tags part words; inline ones such as <b> sit inside a sentence.
    text = re.sub(r"<(?:br|/?p|/?div|/?li|/?ul|/?ol)\b[^>]*>", " ", text, flags=re.I)
    text = re.sub(r"<[a-zA-Z/!][^>]*(?:>|$)", "", text)
    text = re.sub(r"(\*{1,3}|_{2,3})(\S(?:.*?\S)?)\1", r"\2", text)
    # One underscore marks emphasis only outside a word, never in snake_case.
    text = re.sub(r"(?<!\w)_(\S(?:.*?\S)?)_(?!\w)", r"\1", text)
    return " ".join(text.split())


def _work_subjects(work: dict | None) -> list[str]:
    # Subjects like "nyt:manga=2010-05-09" or "series:Twilight" are bookkeeping.
    return [
        s
        for s in (work or {}).get("subjects") or []
        if isinstance(s, str) and ":" not in s and "=" not in s
    ]


def _openlibrary_snippet(doc: dict, work: dict | None) -> str:
    """Who wrote it and when, then the work's description and a few subjects."""
    parts = [doc.get("title") or ""]
    authors = doc.get("author_name") or []
    if authors:
        parts.append(f"by {', '.join(authors[:3])}")
    if doc.get("first_publish_year"):
        parts.append(f"({doc['first_publish_year']})")
    snippet = " ".join(parts) + "."
    if description := _work_description(work):
        snippet += f" {description}"
    subjects = _work_subjects(work)
    if subjects:
        snippet += f" Subjects: {', '.join(subjects[:5])}."
    return snippet[:_SNIPPET_CAP]


def _parse_openlibrary_works(entries: list[dict], *, default_author: str) -> list[BookRef]:
    """Convert OpenLibrary ``/authors/<key>/works.json`` entries to ``BookRef``.

    ``default_author`` is used when an entry lacks ``authors`` (the works
    endpoint sometimes omits them because the parent author is implicit).
    """
    out: list[BookRef] = []
    for entry in entries:
        title = (entry.get("title") or "").strip()
        work_key = entry.get("key") or ""
        if not title or not work_key.startswith("/works/"):
            continue
        # OpenLibrary may name `authors` as a list of {"author": {"key": ...}}
        # objects; if present and non-empty we leave the name resolution to
        # the OL details endpoint (out of scope here) and just fall back to
        # the queried author. The default is correct for the bibliography
        # use case — we're listing the author's own works.
        author = default_author
        out.append(
            BookRef(
                title=title,
                author=author,
                work_key=work_key,
                source_url=f"{_OL_BASE}{work_key}",
            )
        )
    return out


def _parse_openlibrary_language(payload: dict, bibkey: str) -> str | None:
    """Pull the first edition language code from a Books-API ``jscmd=details``
    response.

    Shape: ``{<bibkey>: {"details": {"languages": [{"key":
    "/languages/fre"}]}}}``. Returns the bare code (``"fre"``) or ``None`` when
    the record, the details block, or the languages array is missing/empty.
    """
    rec = payload.get(bibkey) if isinstance(payload, dict) else None
    if not isinstance(rec, dict):
        return None
    details = rec.get("details")
    if not isinstance(details, dict):
        return None
    languages = details.get("languages")
    if not isinstance(languages, list) or not languages:
        return None
    first = languages[0]
    if not isinstance(first, dict):
        return None
    code = (first.get("key") or "").rsplit("/", 1)[-1].strip().lower()
    return code or None


def _serialize_book_ref(b: BookRef) -> dict:
    return {
        "title": b.title,
        "author": b.author,
        "work_key": b.work_key,
        "source_url": b.source_url,
    }


def _deserialize_book_refs(items: list[dict]) -> list[BookRef]:
    out: list[BookRef] = []
    for it in items or []:
        try:
            out.append(
                BookRef(
                    title=it["title"],
                    author=it["author"],
                    work_key=it["work_key"],
                    source_url=it["source_url"],
                )
            )
        except KeyError:
            continue
    return out


class Retriever:
    def __init__(
        self,
        *,
        session: AsyncSession,
        transport: httpx.AsyncBaseTransport | None = None,
        timeout_s: float = 8.0,
        health_state: AiHealthState | None = None,
    ) -> None:
        self._session = session
        self._transport = transport
        self._timeout_s = timeout_s
        # A title lookup makes a few requests in a row. Together they get twice
        # the per-request timeout, so a source that answers every request, only
        # slowly, cannot hold a generation for long.
        self._budget_s = 2 * timeout_s
        # When None, retrieval reachability updates are no-ops. Cache hits
        # never touch health regardless — the network wasn't called.
        self._health = health_state

    async def _record_retrieval(self, *, name: str, success: bool) -> None:
        if self._health is not None:
            await self._health.record_retrieval(name=name, success=success)

    @contextlib.asynccontextmanager
    async def _within(self, deadline: float, source: str) -> AsyncIterator[None]:
        """Run the network part of a lookup until ``deadline`` (event-loop
        time). Running out of time is a ``_SourceDown``: nothing is cached."""
        try:
            async with asyncio.timeout_at(deadline):
                yield
        except TimeoutError as e:
            logger.info("ai.retrieval.%s.over_budget budget_s=%s", source, self._budget_s)
            raise _SourceDown from e

    # ------------------------------------------------------------------
    # pr-β author-bibliography (OpenLibrary)
    # ------------------------------------------------------------------

    async def author_bibliography(self, name: str) -> list[BookRef]:
        """Return up to 50 published works for ``name`` from OpenLibrary.

        Resilience contract (coordinator §3.7, plan §4.5(c)):

          * Positive cache TTL 30d; on hit, deserialize and return.
          * 404 / no author of that name → write negative-cache row (24h) and
            return [].
          * 429 → respect ``Retry-After`` capped at 6h; negative-cache the
            outcome for that window; return [] without raising.
          * 5xx / timeout / network exception / a body that is not JSON / both
            requests together over the time budget → serve the positive-cache
            row whatever its age (emit ``retrieval.stale_serve``), otherwise
            return [].

        Empty list on any unrecoverable failure; never raises. Callers
        invoke sequentially per refresh (closes OQ 11.3 by design).
        """
        key = f"{_LOOKUP_KEY_VERSION}:{_normalize_key(name)}"
        positive_source = "openlibrary_bibliography"
        negative_source = "openlibrary_bibliography_negative"
        now = datetime.now(UTC)

        cached = await self._read_cache(positive_source, key, ttl=_BIBLIO_TTL)
        if cached is not None:
            return _deserialize_book_refs(cached.get("books", []))
        if await self._read_cache(negative_source, key, ttl=_BIBLIO_NEG_TTL) is not None:
            return []

        deadline = asyncio.get_running_loop().time() + self._budget_s
        try:
            async with self._http() as http, self._within(deadline, "openlibrary"):
                refs = await self._fetch_bibliography(http, name)
        except _RateLimited as e:
            await self._biblio_negative_cache_429(negative_source, key, e.retry_after, now)
            logger.info("retrieval.openlibrary_429 author=%s retry_after=%s", name, e.retry_after)
            return []
        except (_SourceDown, httpx.HTTPError) as e:
            logger.info("retrieval.openlibrary_error author=%s err=%s", name, type(e).__name__)
            return await self._biblio_stale_or_empty(positive_source, key, name)

        if refs is None:
            await self._write_cache(negative_source, key, {"reason": "no_match"})
        else:
            await self._write_cache(
                positive_source, key, {"books": [_serialize_book_ref(b) for b in refs]}
            )
        await self._record_retrieval(name="openlibrary", success=True)
        return refs or []

    async def _fetch_bibliography(self, http: httpx.AsyncClient, name: str) -> list[BookRef] | None:
        """The author's works, or None when Open Library knows no such author."""
        found = await self._biblio_json(http, "/search/authors.json", {"q": name})
        for doc in (found or {}).get("docs") or []:
            names = [doc.get("name"), *(doc.get("alternate_names") or [])]
            if _is_same_person(name, [n for n in names if isinstance(n, str)]):
                break
        else:
            return None
        # The search returns "OL...A" or "/authors/OL...A" depending on the release.
        author_key = (doc.get("key") or "").removeprefix("/authors/")
        if not author_key:
            return None
        works = await self._biblio_json(http, f"/authors/{author_key}/works.json", {"limit": "50"})
        if works is None:
            return None
        return _parse_openlibrary_works(works.get("entries") or [], default_author=name)

    async def _biblio_json(
        self, http: httpx.AsyncClient, path: str, params: dict[str, str]
    ) -> dict | None:
        """GET one JSON object; None for a 4xx other than 429, "no such author"."""
        r = await http.get(f"{_OL_BASE}{path}", params=params)
        if r.status_code == 429:
            raise _RateLimited(r.headers.get("Retry-After"))
        if r.status_code >= 500:
            raise _SourceDown
        if r.status_code != 200:
            return None
        try:
            data = r.json()
        except ValueError as e:
            raise _SourceDown from e
        return data if isinstance(data, dict) else None

    async def _biblio_negative_cache_429(
        self,
        negative_source: str,
        key: str,
        raw: str | None,
        now: datetime,
    ) -> None:
        """Write a negative-cache row that expires at ``now + retry_after``.

        ``raw`` is the ``Retry-After`` header. It may be numeric seconds or an HTTP-date. Cap at 6h
        per coordinator §3.7. We don't update health here — 429 means
        OpenLibrary is degraded (rate-limited), not down.
        """
        retry_after: timedelta
        if raw is None:
            retry_after = _BIBLIO_429_CAP
        else:
            try:
                retry_after = timedelta(seconds=int(raw))
            except ValueError:
                # HTTP-date format — be conservative and use the cap.
                retry_after = _BIBLIO_429_CAP
        if retry_after > _BIBLIO_429_CAP:
            retry_after = _BIBLIO_429_CAP
        # Bias the row's fetched_at into the past so the row naturally
        # expires after `retry_after` rather than the default 24h.
        fake_fetched_at = now - (_BIBLIO_NEG_TTL - retry_after)
        stmt = (
            pg_insert(ExternalSourceCacheEntry)
            .values(
                source=negative_source,
                key=key,
                payload={"reason": "rate_limited"},
                fetched_at=fake_fetched_at,
            )
            .on_conflict_do_update(
                index_elements=["source", "key"],
                set_={
                    "payload": {"reason": "rate_limited"},
                    "fetched_at": fake_fetched_at,
                },
            )
        )
        await self._session.execute(stmt)
        await self._session.commit()

    async def _biblio_stale_or_empty(
        self,
        positive_source: str,
        key: str,
        author: str,
    ) -> list[BookRef]:
        """Stale-if-error branch: serve a stale positive-cache row when
        present, otherwise return [] and record the retrieval failure.
        """
        row = await self._read_cache_row(positive_source, key)
        if row is not None:
            logger.info(
                "retrieval.stale_serve source=%s author=%s",
                positive_source,
                author,
            )
            return _deserialize_book_refs((row.payload or {}).get("books", []))
        await self._record_retrieval(name="openlibrary", success=False)
        return []

    async def lookup_wikipedia(
        self, *, author: str | None, title: str, series: str | None = None
    ) -> list[Citation]:
        key = _lookup_key(title, author=author, series=series)
        cached = await self._read_cache("wikipedia", key)
        if cached is not None:
            return [Citation.model_validate(c) for c in cached.get("citations", [])]

        deadline = asyncio.get_running_loop().time() + self._budget_s
        try:
            async with self._http() as http:
                async with self._within(deadline, "wikipedia"):
                    found = await self._wikipedia_for_title(
                        http, title, author=author, series=series
                    )
                citations = [found] if found is not None else []
                # Fallback to author summary if title returned nothing and we have an author.
                if not citations and author:
                    author_key = f"author:{_normalize_key(author)}"
                    cached_author = await self._read_cache("wikipedia", author_key)
                    if cached_author is not None:
                        citations = [
                            Citation.model_validate(c) for c in cached_author.get("citations", [])
                        ]
                    else:
                        async with self._within(deadline, "wikipedia"):
                            found = await self._wikipedia_summary(http, author)
                        citations = (
                            [
                                found.model_copy(
                                    update={
                                        "match_scope": "author",
                                        "match_basis": "author_name",
                                    }
                                )
                            ]
                            if found is not None
                            else []
                        )
                        await self._write_cache(
                            "wikipedia",
                            author_key,
                            {"citations": [c.model_dump() for c in citations]},
                        )
        except _SourceDown:
            return []

        await self._write_cache(
            "wikipedia",
            key,
            {"citations": [c.model_dump() for c in citations]},
        )
        return citations

    async def lookup_openlibrary(
        self, *, author: str | None, title: str, isbn: str | None, series: str | None = None
    ) -> list[Citation]:
        key = _lookup_key(title, author=author, isbn=isbn, series=series)

        cached = await self._read_cache("openlibrary", key)
        if cached is not None:
            return [Citation.model_validate(c) for c in cached.get("citations", [])]

        try:
            found = await self._openlibrary_work(
                author=author, title=title, isbn=isbn, series=series
            )
        except _SourceDown:
            return []
        citations = []
        if found is not None:
            doc, work = found.doc, found.work
            citations = [
                Citation(
                    kind="openlibrary",
                    title=doc.get("title") or title,
                    url=f"{_OL_BASE}{doc['key']}",
                    snippet=_openlibrary_snippet(doc, work),
                    match_scope="work",
                    match_basis=found.basis,
                    matched_authors=[a for a in doc.get("author_name") or [] if isinstance(a, str)],
                )
            ]

        await self._write_cache(
            "openlibrary",
            key,
            {"citations": [c.model_dump() for c in citations]},
        )
        return citations

    async def lookup_openlibrary_book(
        self, *, author: str | None, title: str, isbn: str | None
    ) -> OpenLibraryBook | None:
        """The facts of the Open Library work this book is, found and checked
        as ``lookup_openlibrary`` does, or None. Cached on its own key, since
        it keeps more of the answer than the citation does."""
        key = _lookup_key(title, author=author, isbn=isbn)
        cached = await self._read_cache("openlibrary_book", key)
        if cached is not None:
            return OpenLibraryBook(**cached["book"]) if cached.get("book") else None

        try:
            found = await self._openlibrary_work(author=author, title=title, isbn=isbn)
        except _SourceDown:
            return None
        book = None
        if found is not None:
            doc, work = found.doc, found.work
            cover = doc.get("cover_i")
            year = doc.get("first_publish_year")
            book = OpenLibraryBook(
                url=f"{_OL_BASE}{doc['key']}",
                title=doc.get("title") or title,
                authors=[a for a in doc.get("author_name") or [] if isinstance(a, str)][:5],
                first_publish_year=year if isinstance(year, int) else None,
                cover_url=f"{_OL_COVERS}/{cover}-L.jpg" if isinstance(cover, int) else None,
                description=_work_description(work),
                subjects=_work_subjects(work)[:10],
            )
        await self._write_cache("openlibrary_book", key, {"book": asdict(book) if book else None})
        return book

    async def _openlibrary_work(
        self, *, author: str | None, title: str, isbn: str | None, series: str | None = None
    ) -> _OpenLibraryMatch | None:
        """The search result that is this book and its work record, or None.

        The ISBN names the edition exactly; the title searches catch the
        books whose ISBN Open Library does not know. A title search needs
        every word to match, so a subtitle Open Library does not store hides
        the book until the main title is tried on its own. Raises
        ``_SourceDown`` when Open Library cannot answer.
        """
        candidates = _title_candidates(title, series=series)
        searches: list[dict[str, str]] = []
        if isbn:
            searches.append({"isbn": isbn})
        for candidate in candidates:
            by_title = {"title": candidate}
            if author:
                by_title["author"] = author
            searches.append(by_title)

        deadline = asyncio.get_running_loop().time() + self._budget_s
        async with self._http() as http, self._within(deadline, "openlibrary"):
            for params in searches:
                data = await self._get_json(
                    http,
                    "openlibrary",
                    f"{_OL_BASE}/search.json",
                    params={**params, "limit": "5", "fields": _OL_SEARCH_FIELDS},
                )
                docs = (data or {}).get("docs") or []
                doc = _matching_openlibrary_doc(
                    docs, title, candidates, by_isbn="isbn" in params, author=author
                )
                if doc is not None:
                    work = await self._get_json(http, "openlibrary", f"{_OL_BASE}{doc['key']}.json")
                    basis = (
                        "isbn_search"
                        if "isbn" in params
                        else ("title_author_hint" if author else "title_only")
                    )
                    return _OpenLibraryMatch(doc, work, basis)
        return None

    async def work_exists(self, *, title: str, author: str) -> bool | None:
        """Whether Open Library lists a work with this title by this author.

        Checks a comparative anchor the model named from memory. The author is
        matched on surname alone, so "Frank Herbert Jr." still finds Dune, and
        the title goes in the general query, which also searches edition
        titles, so a translation such as "Cent'anni di solitudine" is found. A
        title credited to the wrong author, or an invented one, finds nothing.
        None means Open Library could not be reached, which is not cached.
        """
        surname = _surname(author)
        if surname is None:
            return False
        key = "exists:" + _lookup_key(title, author=surname)
        cached = await self._read_cache("openlibrary", key)
        if cached is not None:
            return bool(cached.get("exists"))

        deadline = asyncio.get_running_loop().time() + self._budget_s
        try:
            async with self._http() as http, self._within(deadline, "openlibrary"):
                data = await self._get_json(
                    http,
                    "openlibrary",
                    f"{_OL_BASE}/search.json",
                    params={"q": title, "author": surname, "limit": "1", "fields": "key"},
                )
        except _SourceDown:
            return None

        exists = bool((data or {}).get("numFound"))
        await self._write_cache("openlibrary", key, {"exists": exists})
        return exists

    async def lookup_book_language(self, isbn: str) -> str | None:
        """Best-effort edition-level language for an ISBN as an OpenLibrary
        language code (e.g. ``"eng"``, ``"fre"``), or ``None``.

        Uses the Books API ``jscmd=details`` view, whose ``details.languages``
        is edition-specific. We deliberately do NOT reuse ``/search.json``'s
        ``language`` field for this: that one is work-level and aggregates
        every translation a work was ever published in (a French novel comes
        back tagged ger/eng/ita/…/fre), so it can't identify the scanned
        edition. Cached positively AND negatively in ``external_source_cache``
        like the other lookups; never raises.
        """
        norm_isbn = _normalize_key(isbn)
        if not norm_isbn:
            return None
        key = f"isbn:{norm_isbn}"
        cached = await self._read_cache("openlibrary_language", key)
        if cached is not None:
            return cached.get("language")

        bibkey = f"ISBN:{norm_isbn}"
        try:
            async with self._http() as http:
                # /api/books.json, not /api/books: Open Library now answers
                # 404 to every query on the bare path.
                r = await http.get(
                    f"{_OL_BASE}/api/books.json",
                    params={"bibkeys": bibkey, "jscmd": "details"},
                )
                # OpenLibrary responded — reachable regardless of status code.
                await self._record_retrieval(name="openlibrary", success=True)
                if r.status_code != 200:
                    # Transient (429 / 5xx) or unexpected status. Do NOT cache:
                    # pinning a null here would suppress backfill for the full
                    # TTL after a temporary OL outage or rate-limit. Return None
                    # and let the next attempt retry.
                    logger.info("ai.retrieval.openlibrary_language.status status=%s", r.status_code)
                    return None
                language = _parse_openlibrary_language(r.json(), bibkey)
        except (httpx.HTTPError, ValueError) as e:
            logger.info("ai.retrieval.openlibrary_language.fail err=%s", e)
            await self._record_retrieval(name="openlibrary", success=False)
            # Don't cache a network failure or a body that is not JSON: let the
            # next attempt retry.
            return None

        # Only confirmed 200 responses reach here — cache the positive code or
        # the confirmed "edition has no language" (null) result.
        await self._write_cache("openlibrary_language", key, {"language": language})
        return language

    async def _wikipedia_for_title(
        self, http: httpx.AsyncClient, title: str, *, author: str | None, series: str | None
    ) -> Citation | None:
        """The page for this book: the direct summary of the cleaned title unless
        it is about another work, else a search hit that names the same work
        (see ``_matching_wikipedia_pages``)."""
        candidates = _title_candidates(title, series=series)
        if not candidates:
            return None
        surname = _surname(author) if author else None
        found = await self._wikipedia_summary(
            http,
            candidates[0],
            rejects=lambda page: _direct_page_is_another_work(page, surname),
        )
        if found is not None:
            return found.model_copy(
                update={
                    "match_scope": "work",
                    "match_basis": "title_author_hint" if author else "title_only",
                }
            )
        data = await self._get_json(
            http, "wikipedia", _WIKI_SEARCH, params={"q": candidates[0], "limit": "5"}
        )
        pages = (data or {}).get("pages") or []
        matches = _matching_wikipedia_pages(pages, candidates, tried=candidates[0], author=author)
        for page in matches[:_MAX_HIT_SUMMARIES]:
            found = await self._wikipedia_summary(http, page)
            if found is not None:
                return found.model_copy(
                    update={
                        "match_scope": "work",
                        "match_basis": "title_author_hint" if author else "title_only",
                    }
                )
        return None

    async def _wikipedia_summary(
        self,
        http: httpx.AsyncClient,
        page: str,
        *,
        rejects: Callable[[dict], bool] | None = None,
    ) -> Citation | None:
        # Wikipedia's REST API takes a slug; URL-encode + replace spaces.
        slug = quote(page.strip().replace(" ", "_"), safe="")
        data = await self._get_json(http, "wikipedia", f"{_WIKI_BASE}/page/summary/{slug}")
        if data is None or data.get("type") == "disambiguation" or _is_set_index(data):
            return None  # skip ambiguous results to avoid grounding on the wrong entity
        if rejects is not None and rejects(data):
            return None
        extract = data.get("extract") or ""
        if not extract:
            return None
        url = data.get("content_urls", {}).get("desktop", {}).get("page")
        return Citation(
            kind="wikipedia",
            title=data.get("title") or page,
            url=url,
            snippet=extract[:_SNIPPET_CAP],
        )

    async def _get_json(
        self,
        http: httpx.AsyncClient,
        source: str,
        url: str,
        *,
        params: dict[str, str] | None = None,
    ) -> dict | None:
        """GET one JSON object from a lookup source.

        None means there is nothing there: a 404, or a 400, which Wikipedia
        returns for a title no page can have. Any other status may change on
        the next attempt (a 429, a 5xx, a 403 while the client is blocked), so
        it raises ``_SourceDown`` and nothing is cached.
        """
        try:
            r = await http.get(url, params=params)
        except httpx.HTTPError as e:
            logger.info("ai.retrieval.%s.fail err=%s url=%s", source, e, url)
            await self._record_retrieval(name=source, success=False)
            raise _SourceDown from e
        # We reached the source and got a response, so it is reachable whatever
        # the status (404 for an unknown title is normal). The reachability
        # signal is "did the network call complete?".
        await self._record_retrieval(name=source, success=True)
        if r.status_code in (400, 404):
            return None
        if r.status_code != 200:
            logger.info("ai.retrieval.%s.status status=%s url=%s", source, r.status_code, url)
            raise _SourceDown
        try:
            data = r.json()
        except ValueError as e:
            logger.info("ai.retrieval.%s.not_json url=%s", source, url)
            raise _SourceDown from e
        return data if isinstance(data, dict) else None

    def _http(self) -> httpx.AsyncClient:
        kwargs: dict = {
            "timeout": httpx.Timeout(self._timeout_s, connect=min(self._timeout_s, 5.0)),
            # Wikimedia rate-limits clients that give no contact far sooner.
            "headers": {"User-Agent": _USER_AGENT},
            "verify": tls_context(),
        }
        if self._transport is not None:
            kwargs["transport"] = self._transport
        return httpx.AsyncClient(**kwargs)

    async def _read_cache(
        self,
        source: str,
        key: str,
        *,
        ttl: timedelta = _TTL,
    ) -> dict | None:
        """Return the cached payload, or None when no row younger than ``ttl``
        exists. The caller then asks the network, so the read transaction ends
        here and its connection goes back to the pool for that wait."""
        row = await self._read_cache_row(source, key)
        if row is None or row.fetched_at < datetime.now(UTC) - ttl:
            await self._session.commit()
            return None
        return row.payload

    async def _read_cache_row(
        self,
        source: str,
        key: str,
    ) -> ExternalSourceCacheEntry | None:
        """Return the raw cache row regardless of TTL (or None if absent).

        ``author_bibliography`` serves a stale one when Open Library fails.
        """
        return (
            await self._session.execute(
                select(ExternalSourceCacheEntry).where(
                    ExternalSourceCacheEntry.source == source,
                    ExternalSourceCacheEntry.key == key,
                )
            )
        ).scalar_one_or_none()

    async def _write_cache(self, source: str, key: str, payload: dict) -> None:
        stmt = (
            pg_insert(ExternalSourceCacheEntry)
            .values(
                source=source,
                key=key,
                payload=payload,
                fetched_at=datetime.now(UTC),
            )
            .on_conflict_do_update(
                index_elements=["source", "key"],
                set_={"payload": payload, "fetched_at": datetime.now(UTC)},
            )
        )
        await self._session.execute(stmt)
        await self._session.commit()


async def prune_source_cache(factory: async_sessionmaker[AsyncSession]) -> int:
    """Delete cache rows no lookup would use again; how many went."""
    expired = (
        select(ExternalSourceCacheEntry.source, ExternalSourceCacheEntry.key)
        .where(ExternalSourceCacheEntry.fetched_at < datetime.now(UTC) - _PRUNE_AFTER)
        .limit(_PRUNE_BATCH)
    )
    entry = tuple_(ExternalSourceCacheEntry.source, ExternalSourceCacheEntry.key)
    removed = 0
    while True:
        async with factory() as session, session.begin():
            result = await session.execute(
                delete(ExternalSourceCacheEntry)
                .where(entry.in_(expired))
                .returning(ExternalSourceCacheEntry.source)
            )
            batch = len(result.all())
        removed += batch
        if batch < _PRUNE_BATCH:
            return removed


async def run_source_cache_prunes(factory: async_sessionmaker[AsyncSession]) -> None:
    """The server's daily pass; one that fails is logged and the next one runs."""
    while True:
        try:
            if removed := await prune_source_cache(factory):
                logger.info("event=ai.source_cache.pruned rows=%d", removed)
        except Exception as exc:  # noqa: BLE001 - the loop must outlive one bad pass
            logger.warning("event=ai.source_cache.prune_failed error=%s", type(exc).__name__)
        await asyncio.sleep(_PRUNE_EVERY_S)
