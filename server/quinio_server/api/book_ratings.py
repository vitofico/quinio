"""Private, account-scoped manual ratings. Null stars persist as a clear marker."""

from time import time_ns
from typing import Annotated

from fastapi import APIRouter, Depends
from pydantic import BaseModel, ConfigDict, Field, field_validator
from sqlalchemy import delete, func, select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.api.no_store import NoStoreRoute
from quinio_server.core.auth import current_user_id
from quinio_server.core.book_ratings import lock_ratings
from quinio_server.db.models import BookRating, LibraryItem, ReaderProfile
from quinio_server.db.session import get_session

router = APIRouter(tags=["book ratings"], route_class=NoStoreRoute)


class Rating(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, from_attributes=True)

    book_key: str = Field(min_length=1, max_length=256)
    stars: Annotated[int, Field(ge=1, le=5)] | None
    updated_at: int = Field(ge=0)

    @field_validator("book_key")
    @classmethod
    def valid_key(cls, key: str) -> str:
        if not key.strip() or "\x00" in key:
            raise ValueError("Invalid book key")
        return key

    @field_validator("updated_at")
    @classmethod
    def valid_timestamp(cls, value: int) -> int:
        if value > time_ns() // 1_000_000 + 300_000:
            raise ValueError("Rating timestamp is too far in the future")
        return value

    def order(self) -> tuple[int, int]:
        # Clear wins ties, then the higher star count. The result is independent of batch order.
        return self.updated_at, self.stars if self.stars is not None else 6


class RatingBatch(BaseModel):
    model_config = ConfigDict(extra="forbid")
    ratings: list[Rating] = Field(max_length=100)


class RatingSnapshot(BaseModel):
    ratings: list[Rating]


@router.post("/book-ratings")
async def sync_book_ratings(
    body: RatingBatch,
    user_id: Annotated[str, Depends(current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> RatingSnapshot:
    if body.ratings:
        await lock_ratings(session, user_id)
    rows = await session.scalars(
        select(BookRating).where(BookRating.user_id == user_id).order_by(BookRating.book_key)
    )
    existing = {row.book_key: Rating.model_validate(row) for row in rows}
    merged = existing.copy()
    for incoming in body.ratings:
        previous = merged.get(incoming.book_key)
        if previous is None or incoming.order() > previous.order():
            merged[incoming.book_key] = incoming

    changes = [r for key, r in merged.items() if existing.get(key) != r]
    if changes:
        stmt = insert(BookRating).values([{"user_id": user_id, **r.model_dump()} for r in changes])
        await session.execute(
            stmt.on_conflict_do_update(
                index_elements=[BookRating.user_id, BookRating.book_key],
                set_={"stars": stmt.excluded.stars, "updated_at": stmt.excluded.updated_at},
            )
        )
        affected = [
            r.book_key
            for r in changes
            if (existing[r.book_key].stars if r.book_key in existing else None) != r.stars
        ]
        # A progress-only deployment may have no AI tables. Deleting a cached profile
        # never starts a new generation or sends anything to an AI provider.
        if affected and await session.scalar(
            select(func.to_regclass("reader_profiles").is_not(None))
        ):
            await session.execute(
                delete(ReaderProfile).where(
                    ReaderProfile.tenant_id == "local",
                    ReaderProfile.subject == user_id,
                    select(LibraryItem.content_hash)
                    .where(
                        LibraryItem.user_id == user_id,
                        LibraryItem.deleted_at.is_(None),
                        LibraryItem.content_hash.in_(affected),
                    )
                    .exists(),
                )
            )
        await session.commit()
    return RatingSnapshot(ratings=[merged[key] for key in sorted(merged)])
