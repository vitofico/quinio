"""Independent consent for metadata, profiles, and selected-passage discussion.

Revision ID: ai_015
Revises: ai_014
"""

import sqlalchemy as sa
from alembic import op

revision = "ai_015"
down_revision = "ai_014"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("user_ai_preferences", sa.Column("permissions", sa.JSON(), nullable=True))


def downgrade() -> None:
    op.drop_column("user_ai_preferences", "permissions")
