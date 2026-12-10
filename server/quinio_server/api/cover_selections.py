"""Synchronize explicit cover selections by account and book identity."""

import re
from typing import Annotated, Self
from uuid import UUID

from fastapi import APIRouter, Depends, Query
from pydantic import BaseModel, ConfigDict, Field, model_validator
from sqlalchemy import select, tuple_
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.api.no_store import NoStoreRoute
from quinio_server.config import Settings, get_settings
from quinio_server.core.auth import current_user_id
from quinio_server.db.models import BookCoverArt, BookDetails, CoverSelection
from quinio_server.db.session import get_session

router = APIRouter(tags=["cover selections"], route_class=NoStoreRoute)
UserId = Annotated[str, Depends(current_user_id)]
Session = Annotated[AsyncSession, Depends(get_session)]
BookKey = Annotated[str, Field(min_length=1, max_length=256)]
PAGE = 500
GENERATED = re.compile(r"/details/v1/covers/([0-9a-f]{64})\?v=([0-9a-f]{20})")
OPEN_LIBRARY = re.compile(r"https://covers\.openlibrary\.org/b/id/[0-9]+-[SML]\.jpg")


class Selection(BaseModel):
    model_config = ConfigDict(extra="forbid", from_attributes=True)

    content_hash: BookKey
    cover_url: str | None = Field(max_length=512)
    follow_painting: bool = False
    changed_at: int = Field(ge=0, le=253_402_214_400_000)
    mutation_id: UUID

    @model_validator(mode="after")
    def check_cover(self) -> Self:
        generated = self.cover_url is not None and GENERATED.fullmatch(self.cover_url)
        if self.cover_url is not None and not (generated or OPEN_LIBRARY.fullmatch(self.cover_url)):
            raise ValueError("invalid cover reference")
        if self.follow_painting and not generated:
            raise ValueError("only a generated cover can follow painting")
        return self


class SelectedCover(Selection):
    painted: bool = False


class CoverPage(BaseModel):
    items: list[SelectedCover]
    next: str | None


class CoverUpload(BaseModel):
    items: list[Selection] = Field(min_length=1, max_length=1)


@router.post("/covers")
async def set_cover(body: CoverUpload, user_id: UserId, session: Session) -> None:
    values = body.items[0].model_dump()
    query = insert(CoverSelection).values(user_id=user_id, **values)
    incoming = query.excluded
    # Retried and reordered writes can't undo a newer selection, including Original.
    await session.execute(
        query.on_conflict_do_update(
            index_elements=[CoverSelection.user_id, CoverSelection.content_hash],
            set_={field: incoming[field] for field in values if field != "content_hash"},
            where=tuple_(incoming.changed_at, incoming.mutation_id)
            > tuple_(CoverSelection.changed_at, CoverSelection.mutation_id),
        )
    )
    await session.commit()


@router.get("/covers")
async def list_covers(
    user_id: UserId,
    session: Session,
    settings: Annotated[Settings, Depends(get_settings)],
    after: Annotated[BookKey | None, Query()] = None,
) -> CoverPage:
    query = select(CoverSelection).where(CoverSelection.user_id == user_id)
    if after is not None:
        query = query.where(CoverSelection.content_hash > after)
    query = query.order_by(CoverSelection.content_hash).limit(PAGE + 1)
    rows = (await session.scalars(query)).all()
    items = [SelectedCover.model_validate(row) for row in rows[:PAGE]]
    generated: dict[str, list[tuple[SelectedCover, str]]] = {}
    for item in items:
        match = GENERATED.fullmatch(item.cover_url or "")
        if match:
            key, version = match.groups()
            generated.setdefault(key, []).append((item, version))
    if generated and settings.ai_enabled:
        # A painted selection starts on the drawn image and advances when the
        # artwork arrives. A later tidy can also retire a version of its image.
        from quinio_server.core.ai.details import cover_etag

        records = await session.execute(
            select(BookDetails, BookCoverArt.digest)
            .outerjoin(
                BookCoverArt,
                (BookCoverArt.key == BookDetails.key) & (BookCoverArt.status == "painted"),
            )
            .where(BookDetails.key.in_(generated))
        )
        for record, digest in records:
            drawn = cover_etag(record)
            painted = cover_etag(record, digest) if digest else None
            for item, version in generated[record.key]:
                if item.follow_painting or version not in (drawn, painted):
                    version = painted if item.follow_painting and painted else drawn
                    item.cover_url = f"/details/v1/covers/{record.key}?v={version}"
                item.painted = version == painted
    return CoverPage(items=items, next=rows[PAGE - 1].content_hash if len(rows) > PAGE else None)
