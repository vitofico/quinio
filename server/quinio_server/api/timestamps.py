"""Timestamps a client sends. One without a zone means UTC: Python refuses to
compare it with a stored one, and the database driver would read it in the
server's own zone."""

from datetime import UTC, datetime
from typing import Annotated

from fastapi import HTTPException
from pydantic import AfterValidator


def as_utc(value: datetime) -> datetime:
    return value.replace(tzinfo=UTC) if value.tzinfo is None else value


UtcDatetime = Annotated[datetime, AfterValidator(as_utc)]


def parse_since(raw: str, *, status_code: int = 422, detail: str = "invalid_since") -> datetime:
    """Read a ``since`` query value. Browsers and httpx send the ``+`` of an
    offset as a space, so it is put back first."""
    try:
        return as_utc(datetime.fromisoformat(raw.replace(" ", "+"))).astimezone(UTC)
    except (ValueError, OverflowError):
        raise HTTPException(status_code, detail) from None
