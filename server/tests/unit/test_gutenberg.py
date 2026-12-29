import asyncio
import os
import time
import xml.etree.ElementTree as ET

import pytest

from quinio_server.core import gutenberg

ATOM = "{http://www.w3.org/2005/Atom}"
HEADER = "Text#,Type,Issued,Title,Language,Authors\n"


def test_catalog_language_and_text_apply_before_pagination(tmp_path):
    source = tmp_path / "catalog.csv"
    source.write_text(
        "Text#,Type,Issued,Title,Language,Authors\n"
        "1,Text,2024-01-01,English only,en,Dante\n"
        "2,Sound,2024-01-01,Italian audio,it,Dante\n"
        "31,Text,2024-01-01,Citta del viandante,it,Other\n"
        + "".join(
            f'{n},Text,2024-01-01,"Città, libro {n}",it;la,"Dante, Alighieri"\n'
            for n in range(3, 31)
        )
    )
    books = gutenberg.read_snapshot(source)
    search = gutenberg.parse_request(
        gutenberg.ORIGIN + gutenberg.SEARCH + "?query=l.it+citta+dante"
    )
    feed = ET.fromstring(gutenberg.atom_feed(books, search))
    assert len(feed.findall(ATOM + "entry")) == 25
    assert feed.findtext(f"{ATOM}entry/{ATOM}title") == "Città, libro 30"
    next_href = feed.find(f'{ATOM}link[@rel="next"]').get("href")
    assert "query=l.it+citta+dante" in next_href
    second = ET.fromstring(gutenberg.atom_feed(books, gutenberg.parse_request(next_href)))
    assert [entry.findtext(ATOM + "title") for entry in second.findall(ATOM + "entry")] == [
        "Città, libro 5",
        "Città, libro 4",
        "Città, libro 3",
    ]
    assert second.find(f'{ATOM}link[@rel="previous"]') is not None
    assert second.find(f'{ATOM}link[@rel="next"]') is None
    assert gutenberg.parse_request("https://another.example/ebooks.opds/") is None
    assert gutenberg.parse_request(gutenberg.ORIGIN + gutenberg.SEARCH + "?start_index=-1") is None


async def renewed(catalog):
    """Wait for the download a search started behind its answer."""
    assert catalog._renewal is not None
    await catalog._renewal


async def test_cached_snapshot_survives_a_failed_refresh_and_process_restart(tmp_path, monkeypatch):
    source = tmp_path / "catalog.csv"
    source.write_text(
        "Text#,Type,Issued,Title,Language,Authors\n12,Text,2024-01-01,Test,it,Dante\n"
    )
    stale = time.time() - 172800
    os.utime(source, (stale, stale))
    refreshes = []

    async def unavailable(path):
        refreshes.append(path)
        raise OSError("Unreachable")

    monkeypatch.setattr(gutenberg, "_refresh", unavailable)
    catalog = gutenberg.Catalog(source)
    assert (await catalog.books())[0].id == 12
    await renewed(catalog)
    assert (await catalog.books())[0].id == 12
    await renewed(catalog)
    assert refreshes == [source]
    assert (await gutenberg.Catalog(source).books())[0].id == 12


async def test_the_stored_list_is_served_while_a_new_one_downloads(tmp_path, monkeypatch):
    source = tmp_path / "catalog.csv"
    source.write_text(HEADER + "12,Text,2024-01-01,Old,it,Dante\n")
    stale = time.time() - 172800
    os.utime(source, (stale, stale))
    newer = tmp_path / "newer.csv"
    newer.write_text(HEADER + "13,Text,2024-02-01,New,it,Dante\n")
    downloaded = asyncio.Event()
    refreshes = []

    async def slow(path):
        refreshes.append(path)
        await downloaded.wait()
        return gutenberg.read_snapshot(newer)

    monkeypatch.setattr(gutenberg, "_refresh", slow)
    catalog = gutenberg.Catalog(source)
    for _ in range(3):
        assert (await asyncio.wait_for(catalog.books(), 5))[0].title == "Old"
        await asyncio.sleep(0)
    assert refreshes == [source]
    downloaded.set()
    await renewed(catalog)
    assert (await catalog.books())[0].title == "New"
    # A server with no list has nothing to serve meanwhile, so it waits for one.
    assert (await gutenberg.Catalog(tmp_path / "none.csv").books())[0].title == "New"


def titles(books, url):
    search = gutenberg.parse_request(url)
    assert search is not None
    feed = ET.fromstring(gutenberg.atom_feed(books, search))
    following = feed.find(f'{ATOM}link[@rel="next"]')
    return [entry.findtext(ATOM + "title") for entry in feed.findall(ATOM + "entry")], (
        following.get("href") if following is not None else None
    )


def test_the_book_asked_for_comes_before_newer_books_about_it(tmp_path):
    source = tmp_path / "catalog.csv"
    source.write_text(
        HEADER
        + '1,Text,1998-01-01,Emma,en,"Austen, Jane, 1775-1817"\n'
        + '2,Text,2001-01-01,Letters,en,"Goldman, Emma, 1869-1940"\n'
        + "3,Text,2002-01-01,The life of Emma,en,Someone\n"
        + "".join(f"{n},Text,2020-01-01,Emma studies {n},en,Someone\n" for n in range(100, 130))
    )
    books = gutenberg.read_snapshot(source)
    search = gutenberg.ORIGIN + gutenberg.SEARCH + "?query=Emma"
    first, following = titles(books, search)
    assert first[:2] == ["Emma", "Emma studies 129"] and len(first) == 25
    second, end = titles(books, following)
    assert second == [f"Emma studies {n}" for n in range(105, 99, -1)] + [
        "The life of Emma",
        "Letters",
    ]
    assert end is None and not set(first) & set(second)
    # Asked for by date, or browsed, the newest still come first.
    assert titles(books, search + "&sort_order=release_date")[0][0] == "Emma studies 129"
    assert titles(books, gutenberg.ORIGIN + gutenberg.SEARCH)[0][0] == "Emma studies 129"


@pytest.mark.parametrize(
    ("headings", "shown"),
    [
        (
            "Dostoyevsky, Fyodor, 1821-1881; Garnett, Constance, 1861-1946 [Translator]",
            ["Fyodor Dostoyevsky"],
        ),
        ("Homer", ["Homer"]),
        ("Various", ["Various"]),
        ("Plato, 428? BCE-348? BCE", ["Plato"]),
        ("Lewis, C. S. (Clive Staples), 1898-1963", ["C. S. Lewis"]),
        ("Marcus Aurelius, Emperor of Rome, 121-180", ["Marcus Aurelius, Emperor of Rome"]),
        ("Tolstoy, Leo, graf, 1828-1910", ["Tolstoy, Leo, graf"]),
        ("Dunsany, Lord, 1878-1957", ["Dunsany, Lord"]),
        ("Thomas, à Kempis, 1380-1471", ["Thomas, à Kempis"]),
        ("Little, Brown and Company", ["Little, Brown and Company"]),
        ("Rhys, Ernest, 1859-1946 [Editor]", ["Ernest Rhys"]),
    ],
)
def test_authors_are_shown_by_name_and_found_by_heading(tmp_path, headings, shown):
    source = tmp_path / "catalog.csv"
    source.write_text(HEADER + f'1,Text,2024-01-01,A book,en,"{headings}"\n')
    books = gutenberg.read_snapshot(source)
    query = headings.split(";")[-1].split(",")[0].strip().lower().replace(" ", "+")
    search = gutenberg.parse_request(gutenberg.ORIGIN + gutenberg.SEARCH + "?query=" + query)
    assert search is not None
    feed = ET.fromstring(gutenberg.atom_feed(books, search))
    assert [n.text for n in feed.findall(f"{ATOM}entry/{ATOM}author/{ATOM}name")] == shown


@pytest.mark.parametrize(
    "suffix", ["/quinio-gutenberg/epub/001", "/quinio-gutenberg/epub/2?other=1", "/ebooks/2.epub"]
)
def test_mirror_rewrite_is_limited_to_canonical_generated_download_links(suffix):
    assert not gutenberg.mirror_downloads(gutenberg.ORIGIN + suffix)
    links = gutenberg.mirror_downloads(gutenberg.ORIGIN + "/quinio-gutenberg/epub/2")
    assert links[:2] == (
        "https://gutenberg.pglaf.org/cache/epub/2/pg2-images-3.epub",
        "https://mirror.cs.odu.edu/gutenberg-epub/2/pg2-images-3.epub",
    )
