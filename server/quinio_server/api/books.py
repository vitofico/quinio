"""``/books/v1``: an account keeps its own EPUBs on the server for its devices.

The app creates a record (content hash, checksum and size), uploads the file
and any of the account's devices can then download it. The file is an opaque
blob kept under a random id (``core.books``): the server checks its size and
SHA-256 and never opens it.

Mounted only while ``QUINIO_SERVER_BOOKS_DIR`` is set. Records are keyed by the
account's storage user id, so another account's book looks exactly like a
missing one.
"""

from __future__ import annotations

import asyncio
import base64
import hashlib
import json
import logging
import time
from datetime import datetime
from typing import Annotated
from uuid import UUID, uuid4

from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response, status
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import and_, delete, func, or_, select, text
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.api.no_store import NoStoreRoute
from quinio_server.config import Settings, get_settings
from quinio_server.core import books
from quinio_server.core.auth import current_auth_user, current_user_id
from quinio_server.core.auth_backend import AuthUser
from quinio_server.db.models import HostedBook, LibraryItem
from quinio_server.db.session import get_session

logger = logging.getLogger(__name__)

WRITE_BATCH = 1 << 20
# A body that sends nothing for this long is dropped (408).
BODY_IDLE_S = 60.0
FLUSH_S = 15.0

router = APIRouter(tags=["books"], route_class=NoStoreRoute)

Owner = Annotated[str, Depends(current_user_id)]
# The allowance is the hosted policy's, keyed by the account id; rows and files
# are keyed by the storage id, which differs for an account bound to Calibre.
User = Annotated[AuthUser, Depends(current_auth_user)]
Session = Annotated[AsyncSession, Depends(get_session)]
Config = Annotated[Settings, Depends(get_settings)]


def _folder(request: Request) -> books.Folder:
    return request.app.state.books_folder


Folder = Annotated[books.Folder, Depends(_folder)]


class BookCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    content_hash: str = Field(min_length=1, max_length=1024)
    identity_hash_version: int = Field(default=1, ge=1)
    sha256: str = Field(pattern=r"^[0-9a-f]{64}$")
    bytes: int = Field(ge=1)


def _view(book: HostedBook) -> dict:
    return {
        "id": str(book.id),
        "content_hash": book.content_hash,
        "identity_hash_version": book.identity_hash_version,
        "bytes": book.bytes,
        "sha256": book.sha256,
        "state": book.state,
        "created_at": book.created_at.isoformat(),
        "updated_at": book.updated_at.isoformat(),
    }


async def _book(session: AsyncSession, owner: str, book_id: UUID) -> HostedBook:
    book = await session.scalar(
        select(HostedBook)
        .where(HostedBook.id == book_id, HostedBook.user_id == owner)
        .with_for_update()
    )
    if book is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "book_not_found")
    return book


async def _allowance(request: Request, settings: Settings, user: AuthUser) -> int:
    policy = request.app.state.hosted_policy
    if policy is None:
        return settings.books_max_bytes_per_account
    return await policy.storage_bytes(user.user_id)


async def _used(session: AsyncSession, owner: str) -> int:
    total = await session.scalar(
        select(func.coalesce(func.sum(HostedBook.bytes), 0)).where(HostedBook.user_id == owner)
    )
    return int(total)


async def _touch_library(session: AsyncSession, owner: str, content_hash: str, at) -> None:
    """Let ``GET /library/v1/items?since=`` deliver the book's changed file. The
    stamp is the app clock, as the library routes write it and page by it."""
    await session.execute(
        text(
            "UPDATE library_items SET updated_at = :at "
            "WHERE user_id = :owner AND content_hash = :hash"
        ),
        {"owner": owner, "hash": content_hash, "at": at},
    )


@router.get("/capabilities")
async def capabilities(request: Request, settings: Config, user: User, session: Session) -> dict:
    return {
        "max_file_bytes": settings.books_max_file_bytes,
        "allowance_bytes": await _allowance(request, settings, user),
        "used_bytes": await _used(session, user.storage_user_id),
    }


@router.post("/books", status_code=status.HTTP_201_CREATED)
async def create_book(
    body: BookCreate,
    request: Request,
    response: Response,
    settings: Config,
    user: User,
    session: Session,
) -> dict:
    if body.bytes > settings.books_max_file_bytes:
        raise HTTPException(status.HTTP_413_CONTENT_TOO_LARGE, "book_too_large")
    allowance = await _allowance(request, settings, user)
    owner = user.storage_user_id
    async with session.begin():
        await books.lock(session, owner)
        existing = await session.scalar(
            select(HostedBook).where(
                HostedBook.user_id == owner, HostedBook.content_hash == body.content_hash
            )
        )
        if existing is not None:
            if (existing.sha256, existing.bytes) == (body.sha256, body.bytes):
                response.status_code = status.HTTP_200_OK
                return _view(existing)
            if existing.state == "ready":
                raise HTTPException(status.HTTP_409_CONFLICT, "content_conflict")
            # A pending record for other bytes: the app changed its mind.
            await session.delete(existing)
            await session.flush()
        if await _used(session, owner) + body.bytes > allowance:
            raise HTTPException(status.HTTP_403_FORBIDDEN, "storage_allowance_exceeded")
        at = books.now()
        book = HostedBook(
            id=uuid4(),
            user_id=owner,
            content_hash=body.content_hash,
            identity_hash_version=body.identity_hash_version,
            bytes=body.bytes,
            sha256=body.sha256,
            state="pending",
            created_at=at,
            updated_at=at,
        )
        session.add(book)
    logger.info("event=books.created book=%s bytes=%s", book.id, book.bytes)
    return _view(book)


@router.put("/books/{book_id}/content")
async def upload_content(
    book_id: UUID, request: Request, folder: Folder, owner: Owner, session: Session
) -> dict:
    """The file itself, as the raw request body. The request-size middleware
    holds this route to ``books_max_file_bytes`` instead of the global limit,
    with or without a Content-Length. One upload per book at a time."""
    async with session.begin():
        await books.lock(session, owner)
        book = await _book(session, owner, book_id)
        if book.state != "pending":
            raise HTTPException(status.HTTP_409_CONFLICT, "already_uploaded")
        expected, sha256 = book.bytes, book.sha256
        declared = request.headers.get("content-length")
        if declared is not None and declared.strip() != str(expected):
            raise HTTPException(422, "size_mismatch")
        part = await asyncio.to_thread(folder.begin_upload, book.id)
        if part is None:
            raise HTTPException(status.HTTP_409_CONFLICT, "upload_in_progress")
    # Nothing below needs the database until the upload is complete.
    await session.close()

    try:
        problem = await _receive(request, part, expected, sha256)
        if problem == "upload_timed_out":
            raise HTTPException(status.HTTP_408_REQUEST_TIMEOUT, problem)
        if problem is not None:
            logger.info("event=books.upload_refused book=%s reason=%s", book_id, problem)
            raise HTTPException(422, problem)
        async with session.begin():
            await books.lock(session, owner)
            book = await _book(session, owner, book_id)
            if book.state != "pending":
                raise HTTPException(status.HTTP_409_CONFLICT, "already_uploaded")
            try:
                await asyncio.to_thread(folder.keep, part, owner, book.id)
            except FileNotFoundError:
                # This upload went quiet for so long that a newer one took over.
                raise HTTPException(status.HTTP_409_CONFLICT, "upload_in_progress") from None
            book.state = "ready"
            book.updated_at = books.now()
            await _touch_library(session, owner, book.content_hash, book.updated_at)
    finally:
        part.unlink(missing_ok=True)
    logger.info("event=books.ready book=%s", book.id)
    return _view(book)


async def _receive(request: Request, part, expected: int, sha256: str) -> str | None:
    """Stream the body to ``part``; the refusal code, or None when it is the file
    the record was created for. Writes at least every ``FLUSH_S`` while bytes
    arrive, so the part file shows the upload is alive (``Folder.begin_upload``)."""
    digest = hashlib.sha256()
    received = 0
    pending: list[bytes] = []
    buffered = 0
    flushed = time.monotonic()
    body = aiter(request.stream())
    fh = await asyncio.to_thread(open, part, "wb")
    try:
        while True:
            try:
                chunk = await asyncio.wait_for(anext(body), BODY_IDLE_S)
            except StopAsyncIteration:
                break
            except TimeoutError:
                return "upload_timed_out"
            if not chunk:
                continue
            received += len(chunk)
            if received > expected:
                return "size_mismatch"
            digest.update(chunk)
            pending.append(chunk)
            buffered += len(chunk)
            if buffered >= WRITE_BATCH or time.monotonic() - flushed >= FLUSH_S:
                await asyncio.to_thread(_write, fh, pending)
                pending.clear()
                buffered = 0
                flushed = time.monotonic()
        await asyncio.to_thread(_write, fh, pending)
    finally:
        await asyncio.to_thread(fh.close)
    if received != expected:
        return "size_mismatch"
    if digest.hexdigest() != sha256:
        return "checksum_mismatch"
    return None


def _write(fh, chunks: list[bytes]) -> None:
    fh.write(b"".join(chunks))
    fh.flush()


@router.get("/books")
async def list_books(
    owner: Owner,
    session: Session,
    limit: Annotated[int | None, Query(ge=1, le=500)] = None,
    cursor: str | None = None,
) -> dict:
    query = select(HostedBook).where(HostedBook.user_id == owner)
    if cursor:
        if limit is None:
            raise HTTPException(422, "cursor_requires_limit")
        try:
            raw = json.loads(base64.urlsafe_b64decode(cursor))
            at, key = datetime.fromisoformat(raw[0]), UUID(raw[1])
            if at.tzinfo is None:
                raise ValueError("timezone required")
        except (ValueError, TypeError, IndexError, KeyError):
            raise HTTPException(422, "invalid_cursor") from None
        query = query.where(
            or_(HostedBook.created_at < at, and_(HostedBook.created_at == at, HostedBook.id > key))
        )
    query = query.order_by(HostedBook.created_at.desc(), HostedBook.id)
    if limit is not None:
        query = query.limit(limit + 1)
    rows = list(await session.scalars(query))
    visible = rows[:limit]
    titles = {}
    if limit is not None and visible:
        titles = dict(
            (
                await session.execute(
                    select(LibraryItem.content_hash, LibraryItem.title).where(
                        LibraryItem.user_id == owner,
                        LibraryItem.deleted_at.is_(None),
                        LibraryItem.content_hash.in_([book.content_hash for book in visible]),
                    )
                )
            ).all()
        )
    result = {
        "books": [
            _view(book) | ({"title": titles.get(book.content_hash)} if limit is not None else {})
            for book in visible
        ]
    }
    if limit is not None:
        result["next_cursor"] = None
        if len(rows) > limit:
            last = rows[limit - 1]
            result["next_cursor"] = base64.urlsafe_b64encode(
                json.dumps([last.created_at.isoformat(), str(last.id)]).encode()
            ).decode()
    return result


@router.get("/books/{book_id}/content")
async def download(book_id: UUID, folder: Folder, owner: Owner, session: Session) -> Response:
    book = await session.scalar(
        select(HostedBook).where(HostedBook.id == book_id, HostedBook.user_id == owner)
    )
    if book is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "book_not_found")
    if book.state != "ready":
        raise HTTPException(status.HTTP_409_CONFLICT, "not_ready")
    # Opened before the session closes: a later delete removes the name, not
    # the bytes this response is sending.
    try:
        fh = await asyncio.to_thread(open, folder.path(owner, book.id), "rb")
    except FileNotFoundError:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "book_not_found") from None
    await session.close()

    def chunks():
        with fh:
            while chunk := fh.read(1 << 16):
                yield chunk

    return StreamingResponse(
        chunks(),
        media_type="application/epub+zip",
        headers={
            "Content-Length": str(book.bytes),
            "ETag": f'"{book.sha256}"',
            "Content-Disposition": f'attachment; filename="{book.id}.epub"',
            "X-Content-Type-Options": "nosniff",
        },
    )


@router.delete("/books/{book_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_book(book_id: UUID, folder: Folder, owner: Owner, session: Session) -> Response:
    async with session.begin():
        await books.lock(session, owner)
        book = await _book(session, owner, book_id)
        await session.execute(delete(HostedBook).where(HostedBook.id == book.id))
        if book.state == "ready":
            await _touch_library(session, owner, book.content_hash, books.now())
    await asyncio.to_thread(folder.forget, owner, book.id)
    logger.info("event=books.deleted book=%s", book.id)
    return Response(status_code=status.HTTP_204_NO_CONTENT)
