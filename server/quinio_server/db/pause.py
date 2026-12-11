"""Account-owned, explicitly shared pause notes, separate from reading progress."""

from sqlalchemy import BigInteger, String
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import Mapped, mapped_column

from quinio_server.db.models import Base


class PauseBookmark(Base):
    __tablename__ = "pause_bookmarks"

    user_id: Mapped[str] = mapped_column(String, primary_key=True)
    content_hash: Mapped[str] = mapped_column(String(256), primary_key=True)
    revision: Mapped[int] = mapped_column(BigInteger)
    bookmark: Mapped[dict | None] = mapped_column(JSONB, nullable=True)
