"""Store per-account cover selections, including explicit resets."""

import sqlalchemy as sa
from alembic import op

revision = "progress_009"
down_revision = "progress_008"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "cover_selections",
        sa.Column("user_id", sa.String(), primary_key=True),
        sa.Column("content_hash", sa.String(256), primary_key=True),
        sa.Column("cover_url", sa.String(512), nullable=True),
        sa.Column("follow_painting", sa.Boolean(), nullable=False),
        sa.Column("changed_at", sa.BigInteger(), nullable=False),
        sa.Column("mutation_id", sa.Uuid(), nullable=False),
    )


def downgrade() -> None:
    op.drop_table("cover_selections")
