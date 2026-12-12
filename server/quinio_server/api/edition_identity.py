"""Serialize edition admission across library and progress writes."""

from fastapi import HTTPException
from sqlalchemy import select, text
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.db.models import Document, LibraryItem


async def lock_editions(session: AsyncSession, user_id: str) -> None:
    await session.execute(
        text("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))"),
        {"key": "progress:" + user_id},
    )


def reject_edition(metadata_id: str, existing: str, incoming: str) -> None:
    raise HTTPException(
        409,
        detail={
            "error": "metadata_id_conflict",
            "metadata_id": metadata_id,
            "existing_identity_hash": existing,
            "incoming_identity_hash": incoming,
        },
    )


async def check_bindings(
    session: AsyncSession,
    user_id: str,
    model: type[Document] | type[LibraryItem],
    submitted: dict[str, str],
) -> None:
    """Check the other store, including tombstones. A metadata ID alone is not proof."""
    if not submitted:
        return
    bindings = await session.execute(
        select(model.metadata_id, model.content_hash).where(
            model.user_id == user_id, model.metadata_id.in_(submitted.keys())
        )
    )
    for metadata_id, content_hash in bindings:
        # IN over the submitted keys excludes NULL, including for legacy rows.
        assert metadata_id is not None
        incoming = submitted[metadata_id]
        if incoming != content_hash:
            reject_edition(metadata_id, content_hash, incoming)
