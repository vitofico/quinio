"""Bind a verified provider subject to an existing native account before first SSO."""

import argparse
import asyncio
import getpass

from sqlalchemy import select, text

from quinio_server.api.browser_identity import IdentitySettings
from quinio_server.config import get_settings
from quinio_server.db.models import NativeUser
from quinio_server.db.session import make_engine, make_session_factory


async def link(session, user_id: int, issuer: str, subject: str):
    if not subject or len(subject) > 255 or subject != subject.strip():
        raise SystemExit("Expected an exact non-empty OIDC subject.")
    user = await session.scalar(
        select(NativeUser)
        .where(NativeUser.id == user_id, NativeUser.closed_at.is_(None))
        .with_for_update()
    )
    if user is None:
        raise SystemExit("No active native account with this ID.")
    params = {"issuer": issuer, "subject": subject, "id": user_id}
    # The unique key also arbitrates a concurrent first sign-in. Never move a binding.
    await session.execute(
        text(
            "INSERT INTO external_identities (issuer, subject, user_id, email_verified) "
            "VALUES (:issuer, :subject, :id, false) ON CONFLICT (issuer, subject) DO NOTHING"
        ),
        params,
    )
    owner = await session.scalar(
        text("SELECT user_id FROM external_identities WHERE issuer=:issuer AND subject=:subject"),
        params,
    )
    if owner != user_id:
        raise SystemExit("Subject already belongs to a different account.")


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("user_id", type=int, help="Numeric part of native:<id>")
    args = parser.parse_args()
    settings = get_settings()
    issuer = IdentitySettings().oidc_issuer
    if settings.auth_backend not in {"native", "transition"} or not issuer:
        raise SystemExit("Configure native or transition authentication and OIDC first.")
    subject = getpass.getpass(f"Verified sub for native:{args.user_id} at {issuer}: ")
    engine = make_engine(settings.database_url)
    try:
        async with make_session_factory(engine).begin() as session:
            await link(session, args.user_id, issuer, subject)
    except Exception:
        raise SystemExit("Could not link identity. Check database configuration.") from None
    finally:
        await engine.dispose()
    print(f"Linked native:{args.user_id}.")


if __name__ == "__main__":
    asyncio.run(main())
