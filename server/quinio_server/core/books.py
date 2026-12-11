"""Hosted books: the folder that keeps the EPUBs accounts upload (``/books/v1``).

::

    incoming/<id>.<random>.part   uploads being received
    store/<owner>/<id>            finished files, one folder per account

``<owner>`` is the SHA-256 of the account's storage user id, so any id, however
long, makes a safe folder name, and an account's files go with one ``rmtree``.

A file is an opaque blob: the server checks its size and SHA-256 and never
opens it as a book. Each account's changes hold that account's advisory lock.
Logs name a book by id only.
"""

from __future__ import annotations

import asyncio
import hashlib
import logging
import os
import shutil
import time
from collections.abc import Iterator
from datetime import UTC, datetime, timedelta
from itertools import islice
from pathlib import Path
from uuid import UUID, uuid4

from sqlalchemy import delete, select, text
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from quinio_server.core.storage import publish
from quinio_server.db.models import HostedBook

logger = logging.getLogger(__name__)

# A record whose file never arrives is dropped after this.
PENDING_TTL = timedelta(hours=24)
# An upload writes its part file at least every 15 seconds while bytes arrive;
# one untouched for longer than this belongs to no live request.
UPLOAD_STALE_S = 120
SWEEP_S = 300.0


def now() -> datetime:
    return datetime.now(UTC)


async def lock(session: AsyncSession, owner: str) -> None:
    """Hold the account's hosted-books lock until this transaction ends."""
    await session.execute(
        text("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))"),
        {"key": f"quinio:books:{owner}"},
    )


def _age_s(path: Path) -> float:
    try:
        return time.time() - path.lstat().st_mtime
    except OSError:
        return 0.0


def _entries(folder: Path) -> list[Path]:
    try:
        return list(folder.iterdir())
    except OSError:
        return []


class Folder:
    def __init__(self, root: str | Path) -> None:
        self.root = Path(root)
        self.incoming = self.root / "incoming"
        self.store = self.root / "store"
        self.last_sweep_at = None
        self.sweep_error = None

    def prepare(self) -> None:
        for path in (self.root, self.incoming, self.store):
            path.mkdir(parents=True, exist_ok=True)
            path.chmod(0o700)

    def account(self, owner: str) -> Path:
        return self.store / hashlib.sha256(owner.encode()).hexdigest()

    def path(self, owner: str, book_id: UUID) -> Path:
        return self.account(owner) / book_id.hex

    def begin_upload(self, book_id: UUID) -> Path | None:
        """A new, empty part file for the book, or None while another upload of
        it is still arriving. Called under the account's lock."""
        prefix = f"{book_id.hex}."
        for entry in _entries(self.incoming):
            if entry.name.startswith(prefix):
                if _age_s(entry) <= UPLOAD_STALE_S:
                    return None
                entry.unlink(missing_ok=True)
        part = self.incoming / f"{prefix}{uuid4().hex}.part"
        os.close(os.open(part, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_CLOEXEC, 0o600))
        return part

    def keep(self, part: Path, owner: str, book_id: UUID) -> None:
        """Move a verified upload into the account's store."""
        publish(part, self.path(owner, book_id))

    def forget(self, owner: str, book_id: UUID) -> None:
        self.path(owner, book_id).unlink(missing_ok=True)

    def forget_account(self, owner: str) -> None:
        """Delete every file the account keeps here; quietly."""
        shutil.rmtree(self.account(owner), ignore_errors=True)

    def stored(self) -> set[tuple[str, str]]:
        """Every stored file, as ``(account folder, file name)``."""
        return {(a.name, e.name) for a in _entries(self.store) for e in _entries(a)}

    def batches(self, size: int = 256) -> Iterator[list[tuple[str, str]]]:
        """List before looking up rows, preserving the upload publication ordering."""

        def entries() -> Iterator[tuple[str, str]]:
            with os.scandir(self.store) as accounts:
                for account in accounts:
                    if not account.is_dir(follow_symlinks=False):
                        continue
                    with os.scandir(account.path) as files:
                        for entry in files:
                            yield (account.name, entry.name)

        iterator = entries()
        while batch := list(islice(iterator, size)):
            yield batch

    def entry(self, owner: str, book_id: UUID) -> tuple[str, str]:
        """``path(owner, book_id)`` in the form ``stored`` lists it."""
        path = self.path(owner, book_id)
        return path.parent.name, path.name

    def clear_orphans(self, orphans: set[tuple[str, str]], *, clear_incoming: bool = True) -> None:
        """Remove the given stored files and part files no live upload writes."""
        if clear_incoming:
            for entry in _entries(self.incoming):
                if _age_s(entry) > UPLOAD_STALE_S:
                    entry.unlink(missing_ok=True)
        for account, name in orphans:
            (self.store / account / name).unlink(missing_ok=True)


async def sweep(factory: async_sessionmaker[AsyncSession], folder: Folder) -> None:
    """Drop records whose upload never finished, then files no record owns."""
    while True:
        async with factory() as session, session.begin():
            expired = (
                select(HostedBook.id)
                .where(HostedBook.state == "pending", HostedBook.created_at < now() - PENDING_TTL)
                .order_by(HostedBook.created_at, HostedBook.id)
                .limit(256)
            )
            stale = (
                await session.execute(
                    delete(HostedBook)
                    .where(HostedBook.id.in_(expired))
                    .returning(HostedBook.user_id, HostedBook.id)
                )
            ).all()
        for owner, book_id in stale:
            await asyncio.to_thread(folder.forget, owner, book_id)
            logger.info("event=books.expired book=%s", book_id)
        if len(stale) < 256:
            break
    # A file gets its name only after its row exists, so a file listed before
    # the rows are read and missing from them has no owner.
    async for orphans in orphan_batches(factory, folder):
        await asyncio.to_thread(folder.clear_orphans, orphans, clear_incoming=False)
    await asyncio.to_thread(folder.clear_orphans, set())


async def orphan_batches(factory, folder: Folder):
    batches = folder.batches()
    while (batch := await asyncio.to_thread(lambda: next(batches, None))) is not None:
        identifiers = []
        for _, name in batch:
            try:
                identifiers.append(UUID(name))
            except ValueError:
                continue
        async with factory() as session:
            rows = (
                await session.execute(
                    select(HostedBook.user_id, HostedBook.id).where(HostedBook.id.in_(identifiers))
                )
            ).all()
        kept = {folder.entry(owner, book_id) for owner, book_id in rows}
        yield set(batch) - kept


async def run_sweeps(factory, folder: Folder) -> None:
    """The server's background loop; one failed pass is logged and the next one runs."""
    while True:
        try:
            await sweep(factory, folder)
            folder.last_sweep_at = now()
            folder.sweep_error = None
        except asyncio.CancelledError:
            raise
        except Exception as exc:  # noqa: BLE001 - the loop must outlive one bad pass
            folder.sweep_error = type(exc).__name__
            logger.warning("event=books.sweep_failed error=%s", type(exc).__name__)
        await asyncio.sleep(SWEEP_S)
