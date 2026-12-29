"""Text a client sends that PostgreSQL has to hold.

A ``text`` column refuses U+0000, and one such character fails the whole batch
it came in. Text taken out of a book drops it; a value that must stay exactly
as sent is refused with a 422 instead.
"""

from typing import Annotated

from pydantic import AfterValidator, BeforeValidator


def _drop_nul(value: object) -> object:
    return value.replace("\x00", "") if isinstance(value, str) else value


def _refuse_nul(value: str) -> str:
    if "\x00" in value:
        raise ValueError("must not contain U+0000")
    return value


CleanText = Annotated[str, BeforeValidator(_drop_nul)]
ExactText = Annotated[str, AfterValidator(_refuse_nul)]
