"""Account-owned opt-in pause bookmarks with monotonic revisions."""

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision = "progress_010"
down_revision = "progress_009"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "pause_bookmarks",
        sa.Column("user_id", sa.String(), primary_key=True),
        sa.Column("content_hash", sa.String(256), primary_key=True),
        sa.Column("revision", sa.BigInteger(), nullable=False),
        sa.Column("bookmark", postgresql.JSONB(), nullable=True),
    )


def downgrade() -> None:
    op.drop_table("pause_bookmarks")
