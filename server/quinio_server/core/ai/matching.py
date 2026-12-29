"""Pure source-candidate matching, independent of transport and caches."""

import re
import unicodedata

_WORK_KEY = re.compile(r"/works/OL\d+W")

# Title cleanup (issue #102). Ebook titles carry volume, edition and exam text
# that no encyclopedia or catalogue entry has: "Spice and Wolf, Vol. 1". A
# marker only counts where it cannot be part of the name itself: as a whole
# segment of the title (after a comma, colon or spaced dash) or, for the
# unambiguous "Vol. 2" and "#2", at the very end. "The Jungle Book 2", "The
# New Edition" and "The Special Ed Teacher" stay whole. A trailing bracket is
# dropped whole.
_ORDINAL = (
    r"(?:\d+(?:st|nd|rd|th)|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth"
    r"|tenth|eleventh|twelfth|thirteenth|fourteenth|fifteenth|sixteenth|seventeenth"
    r"|eighteenth|nineteenth|twentieth)"
)
_EDITION_WORD = (
    r"(?:revised|updated|expanded|anniversary|illustrated|annotated|special|deluxe"
    r"|international|definitive|collector'?s|new)"
)
_EDITION = rf"\b(?:(?:{_ORDINAL}|{_EDITION_WORD})\s+)+(?:edition\b|ed\b\.?)"
_NUMBER_WORDS: tuple[str, ...] = tuple(
    "one two three four five six seven eight nine ten eleven twelve".split()
)
_VOLUME_NUMBER = rf"(?:\s*(?P<d>\d+(?:\.\d+)?)|\s+(?P<w>[ivx]+|{'|'.join(_NUMBER_WORDS)})\b)"
_VOLUME_HASH = r"#\s*(?P<h>\d+(?:\.\d+)?)"
_VOLUME = rf"(?:\b(?:vol(?:ume)?\.?|book|part){_VOLUME_NUMBER}|{_VOLUME_HASH})"
# Segments are separated by a comma, a semicolon, a colon or a spaced dash.
_SEGMENT_SEP = r"(?:[,;]|:(?=\s)|\s[-\u2013\u2014](?=\s))"
_SEGMENT_END = r"(?=\s*(?:$|[,;(\[{]|:\s|[-\u2013\u2014]\s))"
# ", Vol. 1", ": 11th Edition", "Volume 2: ..."
_MARKER_SEGMENT = re.compile(
    rf"(?:^|{_SEGMENT_SEP})\s*(?:{_EDITION}|{_VOLUME}){_SEGMENT_END}", re.IGNORECASE
)
# ": Book One of the Stormlight Archive" names the volume, not the work.
_VOLUME_SUBTITLE = re.compile(
    rf"{_SEGMENT_SEP}\s*{_VOLUME}" r"\s+[^\s,;:()\[\]{}][^,;:()\[\]{}]*", re.IGNORECASE
)
_TRAILING_VOLUME = re.compile(
    rf"\s(?:\bvol(?:ume)?\.?{_VOLUME_NUMBER}|{_VOLUME_HASH})\s*$", re.IGNORECASE
)
_TRAILING_BRACKET = re.compile(r"[(\[{][^()\[\]{}]*[)\]}]\s*$")
_SUBTITLE_SEP = re.compile(r":\s|\s[-\u2013\u2014]\s")
_ROMAN = {"i": 1, "v": 5, "x": 10}
_STOPWORDS = frozenset("a an and at by for from in of on or the to with".split())


def _tidy_title(s: str) -> str:
    s = re.sub(r"\s+", " ", s)
    s = re.sub(r" ([,;:])", r"\1", s)
    s = re.sub(r"([,;:])(?:\s*[,;:])+", r"\1", s)
    return s.strip(" ,;:/-\u2013\u2014")


def _marker_volume(m: re.Match[str]) -> float | None:
    raw = m.group("d") or m.group("h")
    if raw:
        return float(raw)
    word = (m.group("w") or "").lower()
    if not word:
        return None  # an edition phrase
    if word in _NUMBER_WORDS:
        return float(_NUMBER_WORDS.index(word) + 1)
    values = [_ROMAN[c] for c in word]
    return float(sum(-v if v < nxt else v for v, nxt in zip(values, [*values[1:], 0], strict=True)))


def _strip_markers(title: str) -> tuple[str, float | None]:
    """The title without edition and volume markers or trailing brackets, and
    the volume those markers named ("Vol. 3", "Book Two", "#4"), if any. A
    number in a trailing bracket is not read: "(The Hunger Games, #2)" is the
    book's place in its series, not a volume of this work."""
    volumes: list[float] = []

    def drop(m: re.Match[str]) -> str:
        if (volume := _marker_volume(m)) is not None:
            volumes.append(volume)
        return ""

    s = title
    while True:
        before = s
        s = _MARKER_SEGMENT.sub(drop, s)
        s = _VOLUME_SUBTITLE.sub(drop, s)
        s = _TRAILING_VOLUME.sub(drop, s)
        s = _TRAILING_BRACKET.sub("", s).rstrip()
        if s == before:
            return _tidy_title(s), (volumes[0] if volumes else None)


def _title_candidates(title: str, *, series: str | None = None) -> list[str]:
    """Titles to look a book up under, strongest first.

    The first is the title without edition and volume markers. The second,
    when there is one, is the part before a subtitle separator (": " or
    " - "): a weaker guess that names the main work. It is dropped when it is
    the book's own series name, because a page about the series, or about its
    first book, is not a page about this book. A candidate made only of words
    like "The" is never used.
    """
    cleaned, _ = _strip_markers(title)
    out = [cleaned]
    main = _tidy_title(_SUBTITLE_SEP.split(cleaned, maxsplit=1)[0])
    if main != cleaned and not (series and _match_form(main) == _match_form(series)):
        out.append(main)
    return [c for c in out if not set(_match_form(c).split()) <= _STOPWORDS]


def _volume_number(title: str) -> float | None:
    """The volume a title names ("Vol. 3", "Book Two", "Part IV", "#4"), or None."""
    return _strip_markers(title)[1]


def _match_form(s: str) -> str:
    """Compare titles on letters, digits, "+" and "#": case, accents, other
    punctuation and "&" versus "and" never decide whether two titles are the
    same, but "C" and "C++" are different books."""
    s = unicodedata.normalize("NFKD", s)
    s = "".join(c for c in s if not unicodedata.combining(c))
    s = s.casefold().replace("&", " and ")
    return " ".join(re.sub(r"(?:[^\w+#]|_)+", " ", s).split())


# A trailing "(novel)", "(1965 novel)", "(light novel)", "(Asimov novel)" and
# the like. Wikipedia adds one only when the bare name already belongs to
# another topic; "(film)" or "(TV series)" never qualifies.
_WORK_QUALIFIER = re.compile(
    r"\s*\((?P<extra>[^()]*?)\s*\b(?:light novel|(?:novel|book) series|short story|novels?"
    r"|novella|books?|manga|memoir|poem)\)$",
    re.IGNORECASE,
)
# A page's short description that names another medium: "Sandbox video game",
# "2012 film", "American television series", "Media franchise".
_OTHER_MEDIUM = re.compile(
    r"\b(?:video game|board game|card game|films?|movie|television|tv|franchise|album|song"
    r"|musical|anime|band|podcast)\b",
    re.IGNORECASE,
)
_WRITTEN_FORM = re.compile(
    r"\b(?:novels?|novellas?|novelettes?|books?|manga|short stor(?:y|ies)|memoirs?|poems?"
    r"|comics|comic (?:books?|strips?|series))\b",
    re.IGNORECASE,
)
_YEAR = re.compile(r"\d{4}")
_NAME_SUFFIXES = frozenset({"jr", "sr", "ii", "iii"})


def _surname(author: str) -> str | None:
    """The first author's family name in match form: "asimov" for "Isaac
    Asimov", "Asimov, Isaac" and "Isaac Asimov & Robert Silverberg"."""
    first = re.split(r"[,;&]|\band\b", author, maxsplit=1, flags=re.IGNORECASE)[0]
    words = [w for w in _match_form(first).split() if w not in _NAME_SUFFIXES]
    return words[-1] if words else None


# Letters NFKD leaves whole, spelled the way an English catalogue does.
_FOLD = str.maketrans(
    {
        **dict(zip("øØłŁđĐı", "oOlLdDi", strict=True)),
        **{"ß": "ss", "æ": "ae", "Æ": "Ae", "œ": "oe", "Œ": "Oe", "þ": "th", "Þ": "Th"},
    }
)
# Words in an author field that are not a name, or not this person's.
_NOT_A_NAME = frozenset(
    "ed eds edited editor editors phd dr mr mrs ms sir prof various anonymous unknown anon"
    " author authors translator trans translated illustrator foreword introduction by and"
    " the jr sr iii".split()
)


def _name_words(name: str) -> list[str]:
    """A name's words of three or more letters, folded to plain Latin where
    it is Latin: "Jo Nesbø" gives ["nesbo"], "Ellen Datlow (ed.)" ["ellen",
    "datlow"], "Tolkien J.R.R." ["tolkien"]."""
    words = _match_form(name.translate(_FOLD)).split()
    return [w for w in words if len(w) >= 3 and w not in _NOT_A_NAME]


def _latin(words: list[str]) -> bool:
    return all(w.isascii() for w in words)


def _one_letter_off(a: str, b: str) -> bool:
    """Whether two words of six letters or more differ by one letter added,
    dropped or changed."""
    if min(len(a), len(b)) < 6 or abs(len(a) - len(b)) > 1:
        return False
    if len(a) > len(b):
        a, b = b, a
    i = 0
    while i < len(a) and a[i] == b[i]:
        i += 1
    return a[i + 1 :] == b[i + 1 :] if len(a) == len(b) else a[i:] == b[i + 1 :]


def _same_author(author: str, credited: list[str]) -> bool:
    """Whether a result's credited authors can be this book's author.

    Names match on any word of three letters or more, so spelling ("Høeg",
    "Hoeg"), order ("Murakami Haruki") and initials do not matter, a long
    word one letter off still counts ("Dostoevsky", "Dostoyevsky"), and
    "LeGuin" finds "Le Guin" by its run of letters. A name in another
    script, or one that is no name ("Various", "Anonymous"), says nothing,
    so it never refuses a result."""
    mine = _name_words(author)
    if not mine:
        return True
    mine_run = "".join(mine)
    for name in credited:
        theirs = _name_words(name)
        if not theirs or _latin(theirs) != _latin(mine):
            return True
        if set(mine) & set(theirs) or any(_one_letter_off(a, b) for a in mine for b in theirs):
            return True
        theirs_run = "".join(theirs)
        if any(len(w) >= 5 and w in theirs_run for w in mine) or any(
            len(w) >= 5 and w in mine_run for w in theirs
        ):
            return True
    return False


def _is_same_person(author: str, names: list[str]) -> bool:
    """Whether one of a person's names is this author's: the same words in any
    order ("Murakami Haruki"), or the same family name and a given name that
    agrees ("J. K. Rowling", "Joanne Rowling"). Stricter than ``_same_author``,
    for which one shared name is enough: "John Smith" is neither "John
    Williams" nor "Jane Smith"."""
    words, (surname, given) = set(_name_words(author)), _name_parts(author)
    for name in names:
        their_surname, their_given = _name_parts(name)
        if words and words == set(_name_words(name)):
            return True
        if surname and surname == their_surname and _given_names_agree(given, their_given):
            return True
    return False


def _name_parts(name: str) -> tuple[str | None, set[str]]:
    """A name's family name, and its other words and initials."""
    name = name.translate(_FOLD)
    surname = _surname(name)
    return surname, set(_match_form(name).split()) - _NAME_SUFFIXES - {surname}


def _given_names_agree(mine: set[str], theirs: set[str]) -> bool:
    """Whether one given name is in both, an initial standing for any name it
    begins. A family name alone ("Asimov") contradicts nothing."""
    if not mine or not theirs:
        return True
    return any(
        a == b or (1 in (len(a), len(b)) and a[0] == b[0]) or _one_letter_off(a, b)
        for a in mine
        for b in theirs
    )


def _by_someone_else(page: dict, qualifier: re.Match[str] | None, surname: str) -> bool:
    """Whether a page names another author, in its description ("1941 short
    story by Isaac Asimov") or in its qualifier ("(Asimov novel)")."""
    by = re.search(r"\bby\s+(.+)", page.get("description") or "", re.IGNORECASE)
    if by and surname not in _match_form(by.group(1)).split():
        return True
    extra = qualifier.group("extra") if qualifier else ""
    words = [w for w in _match_form(extra).split() if not _YEAR.fullmatch(w)]
    return bool(words) and surname not in words


def _names_another_medium(description: str) -> bool:
    """Whether a page's short description is about a game, a film or the like
    and not also about a written work: "2012 film" and "American science
    fiction media franchise" are, "Japanese light novel series and anime" is
    not."""
    return bool(_OTHER_MEDIUM.search(description)) and not _WRITTEN_FORM.search(description)


def _is_set_index(page: dict) -> bool:
    """Whether a page only lists the articles that share its name. Wikipedia
    does not mark these set-index pages as disambiguation, but their standard
    Wikidata description gives them away, and they are about no one book."""
    return (page.get("description") or "").casefold().startswith("index of articles")


def _direct_page_is_another_work(page: dict, surname: str | None) -> bool:
    """Whether the page the cleaned title names outright is about something
    else. Wikipedia gives a bare name to its best-known topic, which is not
    always the book: "Dune" is the sand dune, "Hill of loose sand built by
    aeolian processes", which names no Herbert. Checked with the description
    already in the summary, by the same rules as a search hit."""
    title = page.get("title") or ""
    if surname and _by_someone_else(page, _WORK_QUALIFIER.search(title), surname):
        return True
    return _names_another_medium(page.get("description") or "")


def _matching_wikipedia_pages(
    pages: list[dict], candidates: list[str], *, tried: str, author: str | None
) -> list[str]:
    """Keys of the search hits that name the same work, best first.

    No source is better than the wrong source: a page about another book
    grounds the model on the wrong book. So a hit is accepted only when its
    title, minus a trailing work qualifier such as "(novel)", equals a title
    candidate. "Spice and Wolf" matches "Spice and Wolf, Vol. 1" and "Emma
    (novel)" matches "Emma"; "CompTIA" never matches the CompTIA exam guide.
    When the author is known, a hit that names another author is rejected.
    A bare page found only through the weaker main title is rejected when it
    is about a game, a film or the like and not a written work: "Minecraft:
    The Crash" is not the video game. Matches on the stronger candidate come
    first, then qualified pages over bare ones, then Wikipedia's own order.
    ``tried`` is the page the direct summary already fetched.
    """
    wanted = [_match_form(c) for c in candidates]
    surname = _surname(author) if author else None
    ranked: list[tuple[int, bool, int, str]] = []
    for order, page in enumerate(pages):
        title = page.get("title") or ""
        key = page.get("key") or ""
        if not title or not key or title == tried:
            continue
        qualifier = _WORK_QUALIFIER.search(title)
        form = _match_form(title[: qualifier.start()] if qualifier else title)
        if form not in wanted:
            continue
        index = wanted.index(form)
        if surname and _by_someone_else(page, qualifier, surname):
            continue
        if index > 0 and qualifier is None and _names_another_medium(page.get("description") or ""):
            continue
        ranked.append((index, qualifier is None, order, key))
    return [key for *_, key in sorted(ranked)]


# Format words that make a catalogue entry another book than the one with the
# same name: the manga of a light novel, the graphic novel of a novel.
_FORMAT_WORD = re.compile(r"\b(manga|graphic novel|comic)s?\b", re.IGNORECASE)


def _formats(title: str) -> set[str]:
    return {w.lower() for w in _FORMAT_WORD.findall(title)}


def _matching_openlibrary_doc(
    docs: list[dict], title: str, candidates: list[str], *, by_isbn: bool, author: str | None
) -> dict | None:
    """The first search result that is the same book, or None.

    The same rule as for Wikipedia: the result's cleaned title must equal a
    title candidate, trying the stronger candidate across all results first.
    The volumes must agree, a title without one counting as the first, so
    "Spice and Wolf, Vol. 1" never borrows the description of "Vol. 14" and
    "Vol. 14" never borrows that of the unnumbered first book. An ISBN result
    is the exact edition, so its volume is not checked. A result that names a
    format the book's title does not, such as "(manga)", is another book.
    When the author is known, a title result that credits only other
    authors is another book with the same title, since Open Library's
    author filter matches loosely. An ISBN result is not checked: the ISBN
    names the edition, and its credit may be a translator or an editor.
    """
    volume = _volume_number(title) or 1
    formats = _formats(title)
    for wanted in (_match_form(c) for c in candidates):
        for doc in docs:
            doc_title = doc.get("title") or ""
            # The key goes into URLs; anything but a work id is not one.
            if not _WORK_KEY.fullmatch(doc.get("key") or ""):
                continue
            doc_cleaned, doc_volume = _strip_markers(doc_title)
            if _match_form(doc_cleaned) != wanted:
                continue
            if not by_isbn and (doc_volume or 1) != volume:
                continue
            if _formats(doc_title) - formats:
                continue
            names = [a for a in doc.get("author_name") or [] if isinstance(a, str)]
            if author and not by_isbn and names and not _same_author(author, names):
                continue
            return doc
    return None
