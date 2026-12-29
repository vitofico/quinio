"""Reading sessions exchanged only by clients the reader has opted in."""

from time import time_ns
from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, Query, Response
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import and_, delete, func, or_, select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.api.no_store import NoStoreRoute
from quinio_server.core.auth import current_user_id
from quinio_server.db.models import ReadingActivity, ReadingActivityRemoval, ReadingActivityReset
from quinio_server.db.session import get_session

router = APIRouter(tags=["reading activity"], route_class=NoStoreRoute)
UserId = Annotated[str, Depends(current_user_id)]
Session = Annotated[AsyncSession, Depends(get_session)]
ActivityId = Annotated[str, Field(pattern=r"^[a-zA-Z0-9_-]{1,64}$")]
PAGE = 500


class Activity(BaseModel):
    model_config = ConfigDict(extra="forbid", from_attributes=True)

    id: ActivityId
    book_key: str = Field(min_length=1, max_length=256)
    title: str = Field(max_length=1024)
    started_at: int = Field(ge=0, le=253_402_214_400_000)
    utc_offset_seconds: int = Field(ge=-64_800, le=64_800)
    active_seconds: int = Field(ge=30, le=604_800)
    words: int | None = Field(default=None, ge=0, le=1_000_000_000)


class ActivityState(BaseModel):
    cleared_before: int


class ActivityPage(ActivityState):
    sessions: list[Activity]
    next: str | None
    revision: int | None = None
    removed: list[str] | None = None
    unchanged: bool = False


class RemoveSessions(BaseModel):
    ids: list[ActivityId] = Field(min_length=1, max_length=500)


class ActivityUpload(ActivityState):
    sessions: list[Activity] = Field(min_length=1, max_length=100)


async def activity_cutoff(session: AsyncSession, user_id: str) -> int:
    # Serialize this account's reads, writes and reset. A device must see
    # either side of a reset in a page, and stale uploads must not undo it.
    await session.execute(select(func.pg_advisory_xact_lock(func.hashtextextended(user_id, 813))))
    return (
        await session.scalar(
            select(ReadingActivityReset.cleared_before).where(
                ReadingActivityReset.user_id == user_id
            )
        )
        or 0
    )


async def bump_revision(session: AsyncSession, user_id: str) -> int | None:
    return await session.scalar(
        insert(ReadingActivityReset)
        .values(user_id=user_id, cleared_before=0, revision=1)
        .on_conflict_do_update(
            index_elements=[ReadingActivityReset.user_id],
            set_={"revision": ReadingActivityReset.revision + 1},
        )
        .returning(ReadingActivityReset.revision)
    )


@router.get("/reading-activity", response_model_exclude_unset=True)
async def list_activity(
    user_id: UserId,
    session: Session,
    after: Annotated[ActivityId | None, Query()] = None,
    changes: bool = False,
    known_revision: Annotated[int | None, Query(ge=0)] = None,
) -> ActivityPage:
    cutoff = await activity_cutoff(session, user_id)
    revision = None
    if changes:
        revision = (
            await session.scalar(
                select(ReadingActivityReset.revision).where(ReadingActivityReset.user_id == user_id)
            )
            or 0
        )
        if after is None and revision == known_revision:
            return ActivityPage(
                cleared_before=cutoff, sessions=[], next=None, revision=revision, unchanged=True
            )
    query = select(ReadingActivity).where(ReadingActivity.user_id == user_id)
    if after is not None:
        query = query.where(ReadingActivity.id > after)
    rows = (await session.scalars(query.order_by(ReadingActivity.id).limit(PAGE + 1))).all()
    page = ActivityPage(
        cleared_before=cutoff,
        sessions=[Activity.model_validate(row) for row in rows[:PAGE]],
        next=rows[PAGE - 1].id if len(rows) > PAGE else None,
    )
    if changes:
        page.revision = revision
        if after is None:
            page.removed = list(
                await session.scalars(
                    select(ReadingActivityRemoval.id)
                    .where(ReadingActivityRemoval.user_id == user_id)
                    .order_by(ReadingActivityRemoval.id)
                )
            )
    return page


@router.post("/reading-activity/remove", status_code=204)
async def remove_activity(body: RemoveSessions, user_id: UserId, session: Session) -> Response:
    await activity_cutoff(session, user_id)
    ids = set(body.ids)
    await session.execute(
        delete(ReadingActivity).where(
            ReadingActivity.user_id == user_id, ReadingActivity.id.in_(ids)
        )
    )
    # A different device can still have an unsent local copy of any of these ids.
    inserted = await session.scalars(
        insert(ReadingActivityRemoval)
        .values([{"user_id": user_id, "id": item} for item in ids])
        .on_conflict_do_nothing()
        .returning(ReadingActivityRemoval.id)
    )
    if inserted.first() is not None:
        await bump_revision(session, user_id)
    await session.commit()
    return Response(status_code=204)


@router.put("/reading-activity", status_code=204)
async def upload_activity(body: ActivityUpload, user_id: UserId, session: Session) -> Response:
    cutoff = await activity_cutoff(session, user_id)
    if body.cleared_before != cutoff:
        raise HTTPException(409, "reading_activity_reset")
    headers = {}
    rows = {}
    for activity in body.sessions:
        if activity.started_at <= cutoff:
            continue
        if activity.id in rows:
            raise HTTPException(422, "duplicate_reading_activity_id")
        rows[activity.id] = {"user_id": user_id, **activity.model_dump()}
    if rows:
        for removed_id in await session.scalars(
            select(ReadingActivityRemoval.id).where(
                ReadingActivityRemoval.user_id == user_id,
                ReadingActivityRemoval.id.in_(rows.keys()),
            )
        ):
            rows.pop(removed_id, None)
    if rows:
        query = insert(ReadingActivity).values(list(rows.values()))
        incoming = query.excluded
        changed = await session.scalars(
            query.on_conflict_do_update(
                index_elements=[ReadingActivity.user_id, ReadingActivity.id],
                set_={"active_seconds": incoming.active_seconds, "words": incoming.words},
                where=and_(
                    incoming.started_at == ReadingActivity.started_at,
                    incoming.book_key == ReadingActivity.book_key,
                    or_(
                        incoming.active_seconds > ReadingActivity.active_seconds,
                        and_(
                            incoming.active_seconds == ReadingActivity.active_seconds,
                            func.coalesce(incoming.words, -1)
                            > func.coalesce(ReadingActivity.words, -1),
                        ),
                    ),
                ),
            ).returning(ReadingActivity.id)
        )
        if changed.first() is not None:
            # Sent only when this upload moved the revision. One step past the
            # revision a client knows then proves nobody else wrote in between.
            headers["X-Reading-Activity-Revision"] = str(await bump_revision(session, user_id))
    await session.commit()
    return Response(status_code=204, headers=headers)


@router.delete("/reading-activity")
async def clear_activity(user_id: UserId, session: Session) -> ActivityState:
    previous = await activity_cutoff(session, user_id)
    cutoff = max(previous + 1, time_ns() // 1_000_000)
    await session.execute(delete(ReadingActivity).where(ReadingActivity.user_id == user_id))
    await session.execute(
        insert(ReadingActivityReset)
        .values(user_id=user_id, cleared_before=cutoff, revision=1)
        .on_conflict_do_update(
            index_elements=[ReadingActivityReset.user_id],
            set_={"cleared_before": cutoff, "revision": ReadingActivityReset.revision + 1},
        )
    )
    await session.commit()
    return ActivityState(cleared_before=cutoff)
