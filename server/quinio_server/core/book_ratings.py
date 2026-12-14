"""A short transaction lock shared by rating writes and profile publication."""

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession


async def lock_ratings(session: AsyncSession, user_id: str) -> None:
    await session.execute(select(func.pg_advisory_xact_lock(func.hashtextextended(user_id, 814))))
