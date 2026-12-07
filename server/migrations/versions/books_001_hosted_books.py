"""books_001_hosted_books: EPUBs an account keeps on the server for its devices.

First migration on the ``books`` branch. Like ``convert`` it is always upgraded
by ``scripts/migrate.py``, because account export and deletion read it in
every deployment, whether book hosting is switched on or not.

Revision ID: books_001
Revises: 0004
Create Date: 2026-12-07 00:00:00.000000
"""

import sqlalchemy as sa
from alembic import op

revision = "books_001"
down_revision = "0004"
branch_labels = ("books",)
depends_on = None


def upgrade() -> None:
    op.create_table(
        "hosted_books",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column("user_id", sa.String(), nullable=False),
        sa.Column("content_hash", sa.String(), nullable=False),
        sa.Column("identity_hash_version", sa.Integer(), nullable=False, server_default="1"),
        sa.Column("bytes", sa.BigInteger(), nullable=False),
        sa.Column("sha256", sa.String(64), nullable=False),
        sa.Column("state", sa.String(), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
        sa.UniqueConstraint("user_id", "content_hash", name="uq_hosted_books_user_hash"),
        sa.CheckConstraint("state IN ('pending', 'ready')", name="ck_hosted_books_state"),
    )


def downgrade() -> None:
    op.drop_table("hosted_books")
