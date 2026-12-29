"""Generic pg_dump manifest backup and explicit empty-database restore."""

import argparse
import asyncio
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
from collections.abc import Iterator
from contextlib import contextmanager
from datetime import UTC, datetime
from pathlib import Path

from sqlalchemy import text
from sqlalchemy.engine import make_url
from sqlalchemy.ext.asyncio import create_async_engine


def environment(database_url):
    url = make_url(database_url)
    if url.get_backend_name() != "postgresql":
        raise ValueError("PostgreSQL URL required")
    result = os.environ.copy()
    result.update(
        PGHOST=url.host or "localhost",
        PGPORT=str(url.port or 5432),
        PGUSER=url.username or "postgres",
        PGPASSWORD=url.password or "",
        PGDATABASE=url.database or "postgres",
    )
    return result


def command(arguments, env):
    result = subprocess.run(arguments, env=env, capture_output=True, check=False)
    if result.returncode:
        lines = result.stderr.decode(errors="replace").split("\n")
        reasons = [line for line in lines if "error:" in line.lower()] or [
            line for line in lines if line.strip()
        ]
        reason = reasons[-1].strip() if reasons else f"exit code {result.returncode}"
        if env["PGPASSWORD"]:
            reason = reason.replace(env["PGPASSWORD"], "***")
        raise ValueError(f"{arguments[0]} failed: {reason}")
    return result.stdout


def compatible_major(database_url, tool):
    env = environment(database_url)
    server = (
        int(command(["psql", "--no-password", "-Atc", "SHOW server_version_num"], env)) // 10000
    )
    version = command([tool, "--version"], env).decode()
    match = re.search(r"(\d+)\.", version)
    if match is None or int(match[1]) != server:
        raise ValueError(
            f"the database runs PostgreSQL {server} but {tool} is version "
            f"{match[1] if match else 'unknown'}; use tools of the same major version"
        )
    return server


@contextmanager
def new_folder(destination: Path) -> Iterator[Path]:
    """A private folder that takes its name only once it is complete, so a
    failed backup leaves nothing behind and can simply be run again."""
    if destination.exists():
        raise ValueError(f"{destination} already exists; name a new folder")
    partial = Path(tempfile.mkdtemp(prefix=f".{destination.name}-", dir=destination.parent))
    try:
        yield partial
        partial.rename(destination)
    except BaseException:
        shutil.rmtree(partial, ignore_errors=True)
        raise


def file_checksum(archive: Path) -> str:
    with archive.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def backup(database_url, destination):
    major = compatible_major(database_url, "pg_dump")
    with new_folder(Path(destination).resolve()) as folder:
        write_backup(database_url, major, folder)


def write_backup(database_url, major, folder):
    archive = folder / "core.dump"
    env = environment(database_url)
    command(
        [
            "pg_dump",
            "--no-password",
            "--format=custom",
            "--no-owner",
            "--no-acl",
            "--file",
            str(archive),
        ],
        env,
    )
    command(["pg_restore", "--list", str(archive)], env)
    archive.chmod(0o600)
    manifest = {
        "version": 1,
        "engine": "postgresql",
        "postgres_major": major,
        "created_at": datetime.now(UTC).isoformat(),
        "sha256": file_checksum(archive),
    }
    (folder / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    (folder / "manifest.json").chmod(0o600)


async def assert_empty(database_url):
    engine = create_async_engine(database_url)
    try:
        async with engine.connect() as connection:
            count = await connection.scalar(
                text(
                    "SELECT count(*) FROM pg_class c JOIN pg_namespace n "
                    "ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relkind IN ('r','p')"
                )
            )
            if count:
                raise ValueError("restore target must be an explicitly selected empty database")
    finally:
        await engine.dispose()


def restore(database_url, source):
    source = Path(source).resolve()
    manifest = json.loads((source / "manifest.json").read_text())
    archive = source / "core.dump"
    if (
        manifest.get("version") != 1
        or manifest.get("engine") != "postgresql"
        or (file_checksum(archive) != manifest.get("sha256"))
    ):
        raise ValueError("backup manifest mismatch")
    major = compatible_major(database_url, "pg_restore")
    if major != manifest.get("postgres_major"):
        raise ValueError(
            f"the backup is from PostgreSQL {manifest.get('postgres_major')} but the restore "
            f"target runs {major}; restore into the same major version"
        )
    asyncio.run(assert_empty(database_url))
    env = environment(database_url)
    command(
        [
            "pg_restore",
            "--no-password",
            "--exit-on-error",
            "--no-owner",
            "--no-acl",
            "--dbname",
            env["PGDATABASE"],
            str(archive),
        ],
        env,
    )
    # A restore must not resurrect bearer sessions or pending auth exchanges.
    command(
        [
            "psql",
            "--no-password",
            "--set",
            "ON_ERROR_STOP=1",
            "--command",
            "TRUNCATE native_sessions CASCADE; DELETE FROM oidc_transactions; "
            "DELETE FROM pairing_tickets;",
        ],
        env,
    )


def main():
    from quinio_server.config import get_settings

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["backup", "restore"])
    parser.add_argument("path", type=Path)
    args = parser.parse_args()
    try:
        (backup if args.mode == "backup" else restore)(get_settings().database_url, args.path)
    except (ValueError, OSError) as exc:
        raise SystemExit(
            f"The {args.mode} failed: {exc}. Existing databases are never overwritten."
        ) from None


if __name__ == "__main__":
    main()
