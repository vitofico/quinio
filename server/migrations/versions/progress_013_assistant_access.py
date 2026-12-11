"""Reader-controlled grants for read-only assistant data."""

import sqlalchemy as sa
from alembic import op

revision = "progress_013"
down_revision = "progress_012"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "assistant_access_preferences",
        sa.Column("user_id", sa.String(), primary_key=True),
        sa.Column("library", sa.Boolean(), nullable=False),
        sa.Column("excerpts", sa.Boolean(), nullable=False),
        sa.Column("comments", sa.Boolean(), nullable=False),
    )


def downgrade() -> None:
    op.drop_table("assistant_access_preferences")
