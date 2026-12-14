"""Private manual book ratings, including clear markers for offline clients."""

import sqlalchemy as sa
from alembic import op

revision = "progress_014"
down_revision = "progress_013"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "book_ratings",
        sa.Column("user_id", sa.String(), primary_key=True),
        sa.Column("book_key", sa.String(256, collation="C"), primary_key=True),
        sa.Column("stars", sa.Integer(), nullable=True),
        sa.Column("updated_at", sa.BigInteger(), nullable=False),
        sa.CheckConstraint("stars BETWEEN 1 AND 5", name="book_rating_range"),
        sa.CheckConstraint("updated_at >= 0", name="book_rating_time"),
    )


def downgrade() -> None:
    op.drop_table("book_ratings")
