"""Track edits and suppress stale replays of individually forgotten sessions."""

import sqlalchemy as sa
from alembic import op

revision = "progress_011"
down_revision = "progress_010"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "reading_activity_resets",
        sa.Column("revision", sa.BigInteger(), nullable=False, server_default="0"),
    )
    op.create_table(
        "reading_activity_removals",
        sa.Column("user_id", sa.String(), primary_key=True),
        sa.Column("id", sa.String(64), primary_key=True),
    )


def downgrade() -> None:
    op.drop_table("reading_activity_removals")
    op.drop_column("reading_activity_resets", "revision")
