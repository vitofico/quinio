"""Words books use for their own parts, in the five languages of the apps.

Everything here is casefolded and compared without knowing the book's language. Capitals
are often printed without their accents (CAPITULO), so each list holds both spellings.
"""

from __future__ import annotations

import unicodedata
from collections.abc import Iterable


def _words(items: Iterable[str]) -> frozenset[str]:
    items = set(items)
    return frozenset(items | {_unaccented(item) for item in items})


def _unaccented(text: str) -> str:
    decomposed = unicodedata.normalize("NFD", text)
    return "".join(ch for ch in decomposed if not unicodedata.combining(ch))


def _both_genders(masculine: str) -> set[str]:
    words = set(masculine.split())
    return words | {word[:-1] + "a" for word in words}


PART_WORDS = _words(
    {"part", "book", "parte", "libro", "partie", "livre", "teil", "buch"},
)
LABEL_WORDS = PART_WORDS | _words(
    {"chapter", "section", "capitolo", "sezione", "capítulo", "sección", "chapitre"}
    | {"kapitel", "abschnitt"}
)

# English numbers count as a heading's number wherever they open it.
NUMBER_WORDS = frozenset(
    "one two three four five six seven eight nine ten eleven twelve thirteen fourteen "
    "fifteen sixteen seventeen eighteen nineteen twenty first second third fourth fifth "
    "sixth seventh eighth ninth tenth".split()
)
# The others are also articles ("un"), common words ("prima") and words of another language
# ("once", "due"), so they count only next to a label: "capitolo primo", "erster teil".
_CARDINALS = _words(
    (
        "uno due tre quattro cinque sei sette otto nove dieci undici dodici tredici "
        "quattordici quindici sedici diciassette diciotto diciannove venti "
        "dos tres cuatro cinco seis siete ocho nueve diez once doce trece catorce quince "
        "dieciséis diecisiete dieciocho diecinueve veinte "
        "un une deux trois quatre cinq six sept huit neuf dix onze douze treize quatorze "
        "quinze seize vingt "
        "eins zwei drei vier fünf sechs sieben acht neun zehn elf zwölf dreizehn vierzehn "
        "fünfzehn sechzehn siebzehn achtzehn neunzehn zwanzig"
    ).split()
)
ORDINALS = _words(
    _both_genders(
        "primo secondo terzo quarto quinto sesto settimo ottavo nono decimo undicesimo "
        "dodicesimo tredicesimo quattordicesimo quindicesimo sedicesimo diciassettesimo "
        "diciottesimo diciannovesimo ventesimo "
        "primero segundo tercero cuarto sexto séptimo octavo noveno décimo undécimo "
        "duodécimo decimotercero decimocuarto decimoquinto decimosexto decimoséptimo "
        "decimoctavo decimonoveno vigésimo"
    )
    | set(
        "premier première deuxième seconde troisième quatrième cinquième sixième septième "
        "huitième neuvième dixième onzième douzième treizième quatorzième quinzième "
        "seizième vingtième".split()
    )
    | {
        stem + ending
        for stem in (
            "erst zweit dritt viert fünft sechst siebt acht neunt zehnt elft zwölft "
            "dreizehnt vierzehnt fünfzehnt sechzehnt siebzehnt achtzehnt neunzehnt zwanzigst"
        ).split()
        for ending in ("e", "er", "es")
    }
)
LABELLED_NUMBERS = _CARDINALS | ORDINALS
# "dix-sept" is two words once the hyphen is gone.
AFTER_DIX = _words({"sept", "huit", "neuf", "septième", "huitième", "neuvième"})

CONTENTS_TITLES = _words(
    {"contents", "table of contents", "sommario", "indice", "indice generale"}
    | {"índice", "índice general", "contenido", "contenidos", "tabla de contenido"}
    | {"tabla de contenidos", "table des matières", "sommaire", "inhalt", "inhaltsverzeichnis"}
)
# "Indice" heads a contents list as well as a back-of-book index.
INDEX_TITLES = _words(
    {"index", "general index", "subject index", "indice", "indice analitico", "indice dei nomi"}
    | {"índice", "índice analítico", "índice alfabético", "índice onomástico"}
    | {"index général", "index alphabétique", "index des noms"}
    | {"register", "sachregister", "namenregister", "namensregister", "personenregister"}
    | {"stichwortverzeichnis"}
)
FRONT_MATTER_TITLES = _words(
    {"preface", "foreword", "introduction", "acknowledgements", "acknowledgments"}
    | {"dedication", "prologue", "prefazione", "introduzione", "ringraziamenti", "premessa"}
    | {"prologo", "prólogo", "prefacio", "introducción", "agradecimientos", "dedicatoria"}
    | {"préface", "avant-propos", "remerciements", "dédicace"}
    | {"vorwort", "einleitung", "einführung", "danksagung", "widmung", "prolog"}
)
