"""Operator-only native account creation; never exposes public signup or logs a password."""

import argparse
import asyncio
import getpass

from sqlalchemy.exc import IntegrityError, InterfaceError, OperationalError

from quinio_server.config import get_settings
from quinio_server.core.auth_backend import NativeAuth
from quinio_server.db.session import make_engine, make_session_factory


async def create(email, password):
    settings = get_settings()
    if settings.auth_backend not in {"native", "transition"}:
        raise SystemExit("Select native or transition auth for this operator command.")
    engine = make_engine(settings.database_url)
    try:
        backend = NativeAuth(
            session_factory=make_session_factory(engine),
            session_ttl_s=settings.native_session_ttl_s,
        )
        account_id = await backend.register(email=email, password=password)
        print(f"Created native:{account_id}")
    # The text of a database error can hold the password hash, so none is printed.
    except IntegrityError:
        raise SystemExit("This address already has an account. Use another one.") from None
    except (OSError, InterfaceError, OperationalError):
        raise SystemExit(
            "The database cannot be reached. Check that it is running and "
            "QUINIO_SERVER_DATABASE_URL."
        ) from None
    except Exception as exc:
        raise SystemExit(
            f"Account creation failed ({type(exc).__name__}). "
            "Check that the database migrations have run."
        ) from None
    finally:
        await engine.dispose()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("email")
    args = parser.parse_args()
    password = getpass.getpass("Account password: ")
    if len(password) < 12:
        raise SystemExit("Use at least 12 characters.")
    if password != getpass.getpass("Repeat password: "):
        raise SystemExit("Passwords differ.")
    asyncio.run(create(args.email, password))


if __name__ == "__main__":
    main()
