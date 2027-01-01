from quinio_server.core import affinity
from quinio_server.core.affinity import (
    AFFINITY_VERSION,
    normalize_author,
    normalize_series,
    normalize_subject,
    score_affinity,
)


def test_normalize_subject_drops_generic_and_aliases():
    assert normalize_subject("Fiction") is None
    assert normalize_subject("Science Fiction") == "science fiction"
    assert normalize_subject("Sci-Fi") == "science fiction"
    assert normalize_subject("Detective and mystery stories") == "mystery"
    assert normalize_subject("  Historical Fiction (Genre) ") == "historical fiction"


def test_normalize_author_handles_last_first_and_diacritics():
    assert normalize_author("Le Guin, Ursula K.") == "ursula k. le guin"
    assert normalize_author("Gabriel García Márquez") == "gabriel garcia marquez"


def test_normalize_series():
    assert normalize_series("The Expanse ") == "the expanse"


def _lib(title, authors, subjects, status, series=None, language="en"):
    return {
        "authors": authors,
        "subjects": subjects,
        "series_name": series,
        "language": language,
        "status": status,
    }


def test_cold_start_returns_unknown():
    res = score_affinity(
        scanned={
            "authors": ["Jane Doe"],
            "subjects": ["mystery"],
            "series_name": None,
            "language": "en",
        },
        library=[_lib("A", ["Jane Doe"], ["mystery"], "finished")],
    )
    assert res.band == "unknown"
    assert res.score is None
    assert any(r.kind == "coldstart" for r in res.reasons)


def test_strong_author_and_theme_match():
    lib = [_lib(f"b{i}", ["Jane Doe"], ["mystery"], "finished") for i in range(4)]
    res = score_affinity(
        scanned={
            "authors": ["Jane Doe"],
            "subjects": ["mystery"],
            "series_name": None,
            "language": "en",
        },
        library=lib,
    )
    assert res.band in ("strong", "moderate")
    assert res.score is not None and res.score >= 60
    assert any(r.kind == "author" and r.polarity == "positive" for r in res.reasons)


def test_abandoned_theme_is_negative():
    lib = [_lib(f"b{i}", ["X"], ["horror"], "abandoned") for i in range(3)] + [
        _lib(f"f{i}", ["Y"], ["mystery"], "finished") for i in range(3)
    ]
    res = score_affinity(
        scanned={"authors": ["Z"], "subjects": ["horror"], "series_name": None, "language": "en"},
        library=lib,
    )
    assert any(r.kind == "theme" and r.polarity == "negative" for r in res.reasons)


def test_version_present():
    res = score_affinity(
        scanned={"authors": [], "subjects": [], "series_name": None, "language": "en"}, library=[]
    )
    assert res.version == AFFINITY_VERSION
    assert res.band == "unknown"


def test_confidence_guard_caps_score_and_band_consistently():
    # Single signal family (author only) would raw to 50+25=75 ("strong");
    # the guard must cap BOTH score and band so they never disagree.
    lib = [_lib(f"b{i}", ["Jane Doe"], ["cooking"], "finished") for i in range(4)]
    res = score_affinity(
        scanned={
            "authors": ["Jane Doe"],
            "subjects": ["astronomy"],
            "series_name": None,
            "language": None,
        },
        library=lib,
    )
    assert res.score is not None and res.score <= 74
    assert res.band == "moderate"


def test_zero_affinity_theme_emits_no_reason():
    # A theme with an exact 50/50 finish/abandon split contributes 0 points
    # and must NOT surface as a positive reason.
    lib = [_lib(f"m{i}", ["A"], ["mystery"], "finished") for i in range(3)] + [
        _lib("n1", ["B"], ["noir"], "finished"),
        _lib("n2", ["C"], ["noir"], "abandoned"),
    ]
    res = score_affinity(
        scanned={
            "authors": ["Nobody"],
            "subjects": ["noir"],
            "series_name": None,
            "language": None,
        },
        library=lib,
    )
    assert not any(r.kind == "theme" for r in res.reasons)


def test_theme_ties_and_explanations():
    def themes(groups):
        library = [
            _lib("A", [], [name], "finished" if n > 0 else "abandoned")
            for name, n in groups.items()
            for _ in range(abs(n))
        ]
        return score_affinity(scanned={"subjects": list(groups)}, library=library)

    assert themes({"history": 3, "robots": 3, "sailing": -3, "turtles": -3}).score == 60
    result = themes({"history": -3, "robots": 2, "sailing": 2})
    assert "robots" in result.reasons[0].message


def test_every_reason_carries_a_code_and_its_values():
    """Clients word these in the reader's language: codes and arg names are API."""

    def reasons(scanned, library):
        result = score_affinity(scanned=scanned, library=library)
        return {r.code: (r.message, r.args) for r in result.reasons}

    others = [_lib("O", ["Y"], [], "finished", language=None) for _ in range(3)]
    one = reasons({"authors": ["X"]}, [_lib("A", ["X"], [], "finished"), *others])
    assert one == {
        "author_finished": ("You've finished 1 book by this author.", {"finished": 1}),
    }
    three = reasons({"authors": ["Y"]}, others)
    assert three["author_finished"] == (
        "You've finished 3 books by this author.",
        {"finished": 3},
    )
    dropped = [_lib("A", ["X"], ["horror"], "abandoned", series="Saga") for _ in range(3)]
    negative = reasons(
        {"authors": ["X"], "subjects": ["horror"], "series_name": "Saga"}, [*dropped, *others]
    )
    assert {code: args for code, (_, args) in negative.items()} == {
        "theme_abandoned": {"theme": "horror", "abandoned": 3, "total": 3},
        "author_abandoned": {"abandoned": 3},
        "series_abandoned": {},
    }
    liked = [_lib("A", ["X"], ["Sci-Fi"], "finished", series="Saga", language="spa")] * 3
    positive = reasons({"subjects": ["science fiction"], "series_name": "Saga"}, liked)
    assert {code: args for code, (_, args) in positive.items()} == {
        "theme_finish": {"theme": "science fiction", "finished": 3, "abandoned": 0},
        "series_continues": {},
    }
    unread = [*others, _lib("A", [], [], "unread", series="Saga")]
    assert reasons({"series_name": "Saga"}, unread)["series_in_library"][1] == {}
    assert reasons({"authors": ["Z"], "language": "es"}, liked)["language_match"][1] == {
        "language": "es"
    }
    assert affinity._language_signal("de", liked).code == "language_mismatch"
    assert affinity._language_signal("de", liked).args == {"language": "es"}
    assert reasons({"authors": ["X"]}, [])["history_short"][1] == {"finished": 0}
    assert reasons({}, liked)["metadata_missing"][1] == {}


def test_suffix_and_language_equivalence():
    assert normalize_author("John Smith, Jr.") == normalize_author("John Smith Jr.")
    library = [_lib("A", [], [], "finished", language="spa")] * 3
    assert (
        score_affinity(scanned={"language": "es-ES", "authors": ["A"]}, library=library).score == 55
    )


def test_a_large_library_is_read_once_whatever_the_book_is_tagged_with(monkeypatch):
    """Open Library often returns dozens of subjects, and scoring runs on the
    event loop: reading every book again for each one took seconds."""
    seen = []

    def counted(raw):
        seen.append(raw)
        return normalize_subject(raw)

    monkeypatch.setattr(affinity, "normalize_subject", counted)
    themes = [f"theme {n}" for n in range(30)]
    library = [_lib(f"B{n}", ["X"], themes[:8], "finished") for n in range(50)]
    result = score_affinity(scanned={"authors": [], "subjects": themes}, library=library)
    assert result.reasons[0].message == (
        "Matches your high-finish theme 'theme 0' (50 finished, 0 abandoned)."
    )
    assert len(seen) <= 50 * 8 + 2 * len(themes)
