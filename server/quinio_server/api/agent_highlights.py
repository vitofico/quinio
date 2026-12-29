"""Authenticated read-only access to the caller's active highlights."""

import logging
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Query
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.core.agent_highlights import (
    AssistantHighlight,
    HighlightPage,
    HighlightQuery,
    InvalidHighlightCursor,
    get_highlight,
    list_highlights,
)
from quinio_server.core.assistant_access import AssistantAccessDenied, load_access
from quinio_server.core.auth import current_user_id
from quinio_server.db.session import get_session

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/agent/v1", tags=["agent highlights"])


def _read_failed(exc: Exception) -> HTTPException:
    """SQL/serialization errors can embed private query or highlight text, so
    only the kind of error is logged and the client gets a fixed code."""
    logger.error("event=agent.read_failed error_class=%s", type(exc).__name__)
    return HTTPException(503, "highlight_read_failed")


@router.get("/highlights", response_model=HighlightPage)
async def query_highlights(
    query: Annotated[HighlightQuery, Query()],
    user_id: Annotated[str, Depends(current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> HighlightPage:
    try:
        grants, _ = await load_access(session, user_id)
        return await list_highlights(session, user_id, query, access=grants)
    except AssistantAccessDenied as exc:
        raise HTTPException(403, str(exc)) from None
    except InvalidHighlightCursor:
        raise HTTPException(422, "invalid_cursor") from None
    except Exception as exc:
        raise _read_failed(exc) from None


@router.get("/highlights/{highlight_id}", response_model=AssistantHighlight)
async def read_highlight(
    highlight_id: UUID,
    user_id: Annotated[str, Depends(current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> AssistantHighlight:
    try:
        grants, _ = await load_access(session, user_id)
        item = await get_highlight(session, user_id, highlight_id, access=grants)
    except AssistantAccessDenied as exc:
        raise HTTPException(403, str(exc)) from None
    except Exception as exc:
        raise _read_failed(exc) from None
    if item is None:
        raise HTTPException(404, "highlight_not_found")
    return item
