"""Version stored positions independently from client clocks."""

import sqlalchemy as sa
from alembic import op

revision = "progress_012"
down_revision = "progress_011"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "progress",
        sa.Column("revision", sa.BigInteger(), nullable=False, server_default="0"),
    )
    op.execute("CREATE SEQUENCE progress_revision_seq OWNED BY progress.revision")
    # Old and new API workers take this owner's transaction lock before writing
    # positions. The trigger also covers old workers during a rolling upgrade.
    op.execute("""
        CREATE FUNCTION stamp_progress_revision() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN
            NEW.revision := nextval('progress_revision_seq');
            RETURN NEW;
        END
        $$
    """)
    op.execute("""
        CREATE TRIGGER progress_revision BEFORE INSERT OR UPDATE ON progress
        FOR EACH ROW EXECUTE FUNCTION stamp_progress_revision()
    """)
    op.create_index("ix_progress_revision", "progress", ["revision"])


def downgrade() -> None:
    op.execute("DROP TRIGGER progress_revision ON progress")
    op.execute("DROP FUNCTION stamp_progress_revision()")
    op.drop_index("ix_progress_revision", table_name="progress")
    op.drop_column("progress", "revision")
