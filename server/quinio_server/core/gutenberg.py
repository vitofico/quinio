"""An independent OPDS snapshot of Project Gutenberg's official CSV metadata."""

from __future__ import annotations

import asyncio
import csv
import logging
import os
import re
import tempfile
import time
import unicodedata
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from datetime import date
from pathlib import Path
from urllib.parse import parse_qs, urlencode, urlsplit

import httpx

from quinio_server.core.tls import tls_context

ORIGIN = "https://www.gutenberg.org"
SEARCH = "/ebooks/search.opds/"
SNAPSHOT = "/quinio-gutenberg/search.opds/"
MIRROR = "https://gutenberg.pglaf.org/cache/epub/"
SECONDARY = "https://mirror.cs.odu.edu/gutenberg-epub/"
_METADATA = (
    SECONDARY + "feeds/pg_catalog.csv",
    ORIGIN + "/cache/epub/feeds/pg_catalog.csv",
    MIRROR + "feeds/pg_catalog.csv",
)
_MAX_BYTES = 48 * 1024 * 1024
_MIN_BOOKS = 10_000
_PAGE_SIZE = 25
_REFRESH = 24 * 60 * 60
_RETRY = 15 * 60
_ATOM = "http://www.w3.org/2005/Atom"
_DC = "http://purl.org/dc/terms/"
_DETAIL = re.compile(r"/ebooks/([1-9][0-9]{0,8})\.opds/?")
_DOWNLOAD = re.compile(r"/quinio-gutenberg/epub/([1-9][0-9]{0,8})")
_BAD_XML = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\ufffe\uffff]")
_WORD_GAP = re.compile(r"[\W_]+")
_LANG = re.compile(r"l\.([a-z]{2,3}(?:-[a-z0-9]{2,8})*)")
_LOG = logging.getLogger(__name__)


def _search_text(text: str) -> str:
    return "".join(
        c for c in unicodedata.normalize("NFKD", text.casefold()) if not unicodedata.combining(c)
    )


@dataclass(frozen=True, slots=True)
class Book:
    id: int
    title: str
    authors: tuple[str, ...]
    languages: frozenset[str]
    issued: str
    searchable: str


@dataclass(frozen=True, slots=True)
class Search:
    terms: tuple[str, ...]
    languages: frozenset[str]
    start: int
    query: str
    sort: str
    book_id: int | None = None

    def page_url(self, start: int) -> str:
        params: dict[str, str | int] = {}
        if self.query:
            params["query"] = self.query
        if self.sort:
            params["sort_order"] = self.sort
        if start > 1:
            params["start_index"] = start
        return ORIGIN + SNAPSHOT + ("?" + urlencode(params) if params else "")


def parse_request(url: str) -> Search | None:
    parts = urlsplit(url)
    if f"{parts.scheme}://{parts.netloc}" != ORIGIN:
        return None
    if detail := _DETAIL.fullmatch(parts.path):
        return Search((), frozenset(), 1, "", "", int(detail[1])) if not parts.query else None
    if parts.path.rstrip("/") not in (SEARCH.rstrip("/"), SNAPSHOT.rstrip("/"), "/ebooks.opds"):
        return None
    params = parse_qs(parts.query, keep_blank_values=True)
    if any(
        key not in {"query", "sort_order", "start_index"} or len(values) != 1
        for key, values in params.items()
    ):
        return None
    query = params.get("query", [""])[0].strip()
    start = params.get("start_index", ["1"])[0]
    sort = params.get("sort_order", [""])[0]
    if (
        len(query) > 400
        or not re.fullmatch(r"[1-9][0-9]{0,6}", start)
        or sort not in ("", "release_date", "downloads")
    ):
        return None
    terms, languages = [], set()
    for word in _search_text(query).split():
        if language := _LANG.fullmatch(word):
            languages.add(language[1])
        else:
            terms.extend(_WORD_GAP.sub(" ", word).split())
    return Search(tuple(terms), frozenset(languages), int(start), query, sort)


def mirror_downloads(url: str) -> tuple[str, ...]:
    parts = urlsplit(url)
    match = _DOWNLOAD.fullmatch(parts.path)
    if not match or parts.query or f"{parts.scheme}://{parts.netloc}" != ORIGIN:
        return ()
    book_id = match[1]
    return tuple(
        f"{mirror}{book_id}/pg{book_id}-{edition}.epub"
        for edition in ("images-3", "images", "noimages")
        for mirror in (MIRROR, SECONDARY)
    )


def read_snapshot(path: Path) -> list[Book]:
    with path.open(encoding="utf-8-sig", newline="") as stream:
        rows = csv.DictReader(stream)
        if not {"Text#", "Type", "Issued", "Title", "Language", "Authors"}.issubset(
            rows.fieldnames or ()
        ):
            raise ValueError("Invalid Gutenberg CSV header")
        books = []
        for row in rows:
            number = row["Text#"]
            title = " ".join((row["Title"] or "").split())
            if (
                row["Type"] != "Text"
                or not number
                or not re.fullmatch(r"[1-9][0-9]{0,8}", number)
                or not title
            ):
                continue
            authors = tuple(
                author.strip() for author in (row["Authors"] or "").split(";") if author.strip()
            )
            languages = frozenset(
                lang.strip().lower() for lang in (row["Language"] or "").split(";") if lang.strip()
            )
            try:
                issued = date.fromisoformat(row["Issued"] or "").isoformat()
            except ValueError:
                issued = "1971-01-01"
            book = Book(
                int(number),
                title,
                authors,
                languages,
                issued,
                " " + _WORD_GAP.sub(" ", _search_text(" ".join((title, *authors)))) + " ",
            )
            books.append(book)
        if not books:
            raise ValueError("Empty Gutenberg CSV")
        return sorted(books, key=lambda book: (book.issued, book.id), reverse=True)


async def _refresh(path: Path) -> list[Book]:
    path.parent.mkdir(parents=True, exist_ok=True)
    for url in _METADATA:
        tmp = None
        try:
            async with (
                asyncio.timeout(20),
                httpx.AsyncClient(
                    trust_env=False, verify=tls_context(trust_env=False), timeout=10
                ) as client,
            ):
                async with client.stream("GET", url) as response:
                    response.raise_for_status()
                    size = 0
                    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as output:
                        tmp = Path(output.name)
                        async for chunk in response.aiter_bytes():
                            size += len(chunk)
                            if size > _MAX_BYTES:
                                raise ValueError("Oversize Gutenberg CSV")
                            output.write(chunk)
            books = await asyncio.to_thread(read_snapshot, tmp)
            if len(books) < _MIN_BOOKS:
                raise ValueError("Incomplete Gutenberg CSV")
            os.replace(tmp, path)
            return books
        except (OSError, ValueError, TimeoutError, csv.Error, httpx.HTTPError):
            _LOG.info("Gutenberg catalog snapshot unavailable from %s", urlsplit(url).hostname)
        finally:
            if tmp is not None:
                tmp.unlink(missing_ok=True)
    raise OSError("No Gutenberg metadata mirror responded")


class Catalog:
    def __init__(self, path: Path):
        self.path = path
        self._lock = asyncio.Lock()
        self._books: list[Book] | None = None
        self._check_at = 0.0

    async def books(self) -> list[Book]:
        async with self._lock:
            now = time.time()
            if now >= self._check_at:
                if self._books is None:
                    try:
                        self._books = await asyncio.to_thread(read_snapshot, self.path)
                        self._check_at = self.path.stat().st_mtime + _REFRESH
                    except (OSError, ValueError, csv.Error):
                        pass
                if now >= self._check_at:
                    try:
                        self._books = await _refresh(self.path)
                        self._check_at = now + _REFRESH
                    except OSError:
                        self._check_at = now + _RETRY
            if self._books is None:
                raise OSError("No Gutenberg catalog snapshot available")
            return self._books

    async def feed(self, search: Search) -> bytes:
        books = await self.books()
        return await asyncio.to_thread(atom_feed, books, search)


def atom_feed(books: list[Book], search: Search) -> bytes:
    feed = ET.Element("feed", {"xmlns": _ATOM, "xmlns:dcterms": _DC})
    ET.SubElement(feed, "id").text = (
        f"{ORIGIN}/ebooks/{search.book_id}.opds"
        if search.book_id
        else search.page_url(search.start)
    )
    ET.SubElement(feed, "title").text = "Project Gutenberg (mirror)"
    ET.SubElement(feed, "updated").text = books[0].issued + "T00:00:00Z"
    start = search.start - 1
    matches = [
        book
        for book in books
        if (search.book_id is None or book.id == search.book_id)
        and (not search.languages or bool(search.languages & book.languages))
        and all(f" {term} " in book.searchable for term in search.terms)
    ]
    if start:
        ET.SubElement(
            feed, "link", rel="previous", href=search.page_url(max(1, search.start - _PAGE_SIZE))
        )
    if start + _PAGE_SIZE < len(matches):
        ET.SubElement(feed, "link", rel="next", href=search.page_url(search.start + _PAGE_SIZE))
    for book in matches[start : start + _PAGE_SIZE]:
        link = f"{ORIGIN}/ebooks/{book.id}"
        entry = ET.SubElement(feed, "entry")
        ET.SubElement(entry, "id").text = link
        ET.SubElement(entry, "title").text = _BAD_XML.sub("", book.title)
        ET.SubElement(entry, "updated").text = book.issued + "T00:00:00Z"
        for author in book.authors:
            ET.SubElement(ET.SubElement(entry, "author"), "name").text = _BAD_XML.sub("", author)
        for language in sorted(book.languages):
            ET.SubElement(entry, "dcterms:language").text = _BAD_XML.sub("", language)
        ET.SubElement(entry, "link", rel="alternate", type="text/html", href=link)
        ET.SubElement(
            entry,
            "link",
            rel="http://opds-spec.org/acquisition/open-access",
            type="application/epub+zip",
            href=f"{ORIGIN}/quinio-gutenberg/epub/{book.id}",
        )
    return ET.tostring(feed, encoding="utf-8", xml_declaration=True)
