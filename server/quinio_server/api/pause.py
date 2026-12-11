"""Explicit pause-note sharing with compare-and-swap conflict protection."""

from typing import Annotated

from fastapi import APIRouter, Depends, Path
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.api.no_store import NoStoreRoute
from quinio_server.core.auth import current_user_id
from quinio_server.db.pause import PauseBookmark
from quinio_server.db.session import get_session

router = APIRouter(tags=["pause bookmarks"], route_class=NoStoreRoute)
UserId = Annotated[str, Depends(current_user_id)]
Session = Annotated[AsyncSession, Depends(get_session)]
BookKey = Annotated[str, Path(min_length=1, max_length=256, pattern=r"^[a-zA-Z0-9._:-]+$")]


class Bookmark(BaseModel):
    model_config = ConfigDict(extra="forbid")

    locator: str = Field(min_length=1, max_length=65_536)
    note: str = Field(max_length=4000)
    passage: str = Field(max_length=1500)


class PauseState(BaseModel):
    revision: int
    bookmark: Bookmark | None


class PauseUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    expected_revision: int = Field(ge=0, le=9_007_199_254_740_990)
    bookmark: Bookmark | None


def state(row: PauseBookmark | None) -> PauseState:
    return PauseState(
        revision=row.revision if row else 0,
        bookmark=Bookmark.model_validate(row.bookmark) if row and row.bookmark else None,
    )


@router.get("/pause/{content_hash}")
async def get_pause(content_hash: BookKey, user_id: UserId, session: Session) -> PauseState:
    return state(await session.get(PauseBookmark, (user_id, content_hash)))


@router.put("/pause/{content_hash}", response_model=PauseState)
async def put_pause(content_hash: BookKey, body: PauseUpdate, user_id: UserId, session: Session):
    # Serialize creation as well as updates; a row lock cannot lock an absent bookmark.
    await session.execute(
        select(
            func.pg_advisory_xact_lock(
                func.hashtextextended(f"pause:{user_id}:{content_hash}", 814)
            )
        )
    )
    row = await session.get(PauseBookmark, (user_id, content_hash))
    current = state(row)
    if body.expected_revision != current.revision:
        return JSONResponse(
            status_code=409,
            content={"detail": "pause_conflict", "current": current.model_dump()},
        )
    if row is None:
        row = PauseBookmark(user_id=user_id, content_hash=content_hash, revision=0, bookmark=None)
        session.add(row)
    row.revision += 1
    row.bookmark = body.bookmark.model_dump() if body.bookmark else None
    await session.commit()
    return state(row)
