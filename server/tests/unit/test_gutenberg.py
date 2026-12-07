import os
import time
import xml.etree.ElementTree as ET

import pytest

from quinio_server.core import gutenberg

ATOM = "{http://www.w3.org/2005/Atom}"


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
    assert (await catalog.books())[0].id == 12
    assert refreshes == [source]
    assert (await gutenberg.Catalog(source).books())[0].id == 12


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
