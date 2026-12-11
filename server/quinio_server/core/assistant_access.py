"""Reader choices for the read-only assistant surfaces, independent of sync."""

from pydantic import BaseModel, ConfigDict
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.db.models import AssistantAccessPreference


class AssistantAccess(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)
    library: bool = True
    excerpts: bool = True
    comments: bool = True

    @property
    def cursor_scope(self) -> str:
        return "".join(
            "1" if value else "0" for value in (self.library, self.excerpts, self.comments)
        )

    def require_any(self) -> None:
        if not (self.library or self.excerpts or self.comments):
            raise AssistantAccessDenied("assistant_access_disabled")

    def require_library(self) -> None:
        if not self.library:
            raise AssistantAccessDenied("assistant_library_not_shared")


class AssistantAccessDenied(ValueError):
    pass


async def load_access(session: AsyncSession, user_id: str) -> tuple[AssistantAccess, bool]:
    row = await session.scalar(
        select(AssistantAccessPreference).where(AssistantAccessPreference.user_id == user_id)
    )
    if row is None:
        # Preserve existing integrations until the reader reviews these choices.
        return AssistantAccess(), False
    return AssistantAccess(library=row.library, excerpts=row.excerpts, comments=row.comments), True
