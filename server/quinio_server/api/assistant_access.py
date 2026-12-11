"""Review/save assistant sharing choices using the reader's existing account."""

from typing import Annotated

from fastapi import APIRouter, Depends
from pydantic import BaseModel, ConfigDict
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.api.no_store import NoStoreRoute
from quinio_server.core import agent_highlights, agent_library
from quinio_server.core.assistant_access import AssistantAccess, load_access
from quinio_server.core.auth import current_user_id
from quinio_server.db.models import AssistantAccessPreference
from quinio_server.db.session import get_session

router = APIRouter(
    prefix="/library/v1/assistant-access", tags=["assistant sharing"], route_class=NoStoreRoute
)
User = Annotated[str, Depends(current_user_id)]
Session = Annotated[AsyncSession, Depends(get_session)]


class AccessUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    library: bool
    excerpts: bool
    comments: bool


class AccessResponse(BaseModel):
    grants: AssistantAccess
    reviewed: bool


@router.get("", response_model=AccessResponse)
async def get_access(user_id: User, session: Session) -> AccessResponse:
    grants, reviewed = await load_access(session, user_id)
    return AccessResponse(grants=grants, reviewed=reviewed)


@router.put("", response_model=AccessResponse)
async def save_access(body: AccessUpdate, user_id: User, session: Session) -> AccessResponse:
    values = body.model_dump()
    statement = insert(AssistantAccessPreference).values(user_id=user_id, **values)
    await session.execute(statement.on_conflict_do_update(index_elements=["user_id"], set_=values))
    await session.commit()
    return AccessResponse(grants=AssistantAccess(**values), reviewed=True)


@router.post("/preview")
async def preview_access(body: AccessUpdate, user_id: User, session: Session) -> dict:
    """Show a small real example of a draft; no preferences are changed."""
    grants = AssistantAccess(**body.model_dump())
    library = None
    highlights = None
    if grants.library:
        library = await agent_library.list_library(
            session, user_id, status=None, limit=1, cursor=None
        )
    if grants.library or grants.excerpts or grants.comments:
        highlights = await agent_highlights.list_highlights(
            session,
            user_id,
            agent_highlights.HighlightQuery(limit=1),
            access=grants,
        )
    return {"grants": grants, "library": library, "highlights": highlights}
