import logging
from datetime import UTC, datetime
from typing import Annotated, Literal

from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import AfterValidator, BaseModel, Field, field_serializer
from sqlalchemy import func, or_, select
from sqlalchemy.ext.asyncio import AsyncSession
from sqlalchemy.orm import joinedload

from quinio_server.api.edition_identity import check_bindings, lock_editions, reject_edition
from quinio_server.api.text_fields import CleanText, ExactText
from quinio_server.api.timestamps import UtcDatetime, parse_since
from quinio_server.core.auth import current_user_id
from quinio_server.db.models import Document, LibraryItem, Progress
from quinio_server.db.session import get_session

logger = logging.getLogger(__name__)

router = APIRouter(tags=["progress"])


class DocumentIdentity(BaseModel):
    metadata_id: str | None = None
    content_hash: str
    # Phase 0, task F-1: identity-hash algorithm version travelling on the
    # wire. Default `1` keeps old clients (pre-versioning) round-trippable;
    # new clients send their own value and the server's write paths apply
    # `max(existing, incoming)` so an old client cannot downgrade a row.
    identity_hash_version: int = Field(default=1, ge=1)


class PushedDocument(DocumentIdentity):
    """The identity a client sends. Limits stay off the shared model, so a row
    stored before them can still be read back."""

    metadata_id: CleanText | None = Field(default=None, max_length=1024)
    content_hash: ExactText = Field(min_length=1, max_length=1024)
    identity_hash_version: int = Field(default=1, ge=1, le=2**31 - 1)


def _within_book(percent: float) -> float:
    """A device can round to 1.0000001. The table refuses it, and refusing the
    push would keep every other position in the device's queue waiting."""
    return min(1.0, max(0.0, percent))


class ProgressItem(BaseModel):
    document: PushedDocument
    # JSON escapes U+0000, so a raw one means a broken position, not text to clean.
    locator: ExactText
    percent: Annotated[float, AfterValidator(_within_book)]
    client_updated_at: UtcDatetime
    finished_at: UtcDatetime | None = None
    # pr-α (Bundle 3) / coordinator §3.10: terminal-state invariant.
    # Mutually exclusive with `finished_at` on write — the handler
    # clears the opposite on a terminal-state flip.
    abandoned_at: UtcDatetime | None = None


class ProgressPushBody(BaseModel):
    items: list[ProgressItem]


class ProgressPushResult(BaseModel):
    document: DocumentIdentity
    status: Literal["accepted", "stale"]
    server_client_updated_at: datetime

    @field_serializer("server_client_updated_at")
    def _serialize_dt(self, v: datetime) -> str:
        if v.tzinfo is None:
            v = v.replace(tzinfo=UTC)
        return v.isoformat()


class ProgressPushResponse(BaseModel):
    results: list[ProgressPushResult]


class ProgressPullItem(BaseModel):
    document: DocumentIdentity
    locator: str
    percent: float
    client_updated_at: datetime
    finished_at: datetime | None = None
    abandoned_at: datetime | None = None

    @field_serializer("client_updated_at")
    def _serialize_client_updated_at(self, v: datetime) -> str:
        if v.tzinfo is None:
            v = v.replace(tzinfo=UTC)
        return v.isoformat()

    @field_serializer("finished_at")
    def _serialize_finished_at(self, v: datetime | None) -> str | None:
        if v is None:
            return None
        if v.tzinfo is None:
            v = v.replace(tzinfo=UTC)
        return v.isoformat()

    @field_serializer("abandoned_at")
    def _serialize_abandoned_at(self, v: datetime | None) -> str | None:
        if v is None:
            return None
        if v.tzinfo is None:
            v = v.replace(tzinfo=UTC)
        return v.isoformat()


class ProgressPullResponse(BaseModel):
    items: list[ProgressPullItem]
    server_time: datetime
    next_cursor: str | None = None


class _Documents:
    """The reader's documents a push names, each with its position, read in one
    query: one per item held the account's lock for hundreds of round trips."""

    def __init__(self, session: AsyncSession, user_id: str) -> None:
        self._session, self._user_id = session, user_id
        self._by_metadata: dict[str, Document] = {}
        self._by_hash: dict[str, Document] = {}

    async def load(self, idents: list[PushedDocument]) -> None:
        known = await self._session.scalars(
            select(Document)
            .options(joinedload(Document.progress))
            .where(
                Document.user_id == self._user_id,
                or_(
                    Document.metadata_id.in_({i.metadata_id for i in idents if i.metadata_id}),
                    Document.content_hash.in_({i.content_hash for i in idents}),
                ),
            )
        )
        for doc in known:
            self._add(doc)

    def _add(self, doc: Document) -> None:
        self._by_hash[doc.content_hash] = doc
        if doc.metadata_id:
            self._by_metadata[doc.metadata_id] = doc

    def resolve_or_create(self, ident: PushedDocument) -> Document:
        """Per spec §5.4: metadata_id first, then content_hash, else create."""
        doc = self._by_metadata.get(ident.metadata_id) if ident.metadata_id else None
        if doc is None:
            doc = self._by_hash.get(ident.content_hash)
            if doc is not None and ident.metadata_id and doc.metadata_id is None:
                # Backfill metadata_id if we just learned it
                doc.metadata_id = ident.metadata_id
                self._add(doc)
        if doc is None:
            doc = Document(
                user_id=self._user_id,
                metadata_id=ident.metadata_id,
                content_hash=ident.content_hash,
                identity_hash_version=ident.identity_hash_version,
                progress=None,
            )
            self._session.add(doc)
            self._add(doc)
        # Phase 0, task F-1: downgrade protection. An old client (sending
        # `1`) MUST NOT overwrite a row written by a newer client.
        elif ident.identity_hash_version > doc.identity_hash_version:
            doc.identity_hash_version = ident.identity_hash_version
        return doc


@router.post("/progress", response_model=ProgressPushResponse)
async def push_progress(
    body: ProgressPushBody,
    user_id: Annotated[str, Depends(current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> ProgressPushResponse:
    # Serialize identity resolution and LWW decisions for this user's batch.
    # A row lock cannot protect a document that has not been created yet.
    # The transaction lock works across processes and is released on rollback.
    await lock_editions(session, user_id)
    bindings: dict[str, str] = {}
    for item in body.items:
        ident = item.document
        if ident.metadata_id:
            bindings.setdefault(ident.metadata_id, ident.content_hash)
    # Check first claimants against both stores before resolving ties in the
    # incoming batch. Otherwise a rejected edition could displace a known one.
    await check_bindings(session, user_id, LibraryItem, bindings)
    await check_bindings(session, user_id, Document, bindings)
    for item in body.items:
        ident = item.document
        if ident.metadata_id and bindings[ident.metadata_id] != ident.content_hash:
            reject_edition(ident.metadata_id, bindings[ident.metadata_id], ident.content_hash)
    documents = _Documents(session, user_id)
    await documents.load([item.document for item in body.items])
    results: list[ProgressPushResult] = []
    for item in body.items:
        doc = documents.resolve_or_create(item.document)
        # Phase 0, task F-1: the result echoes the persisted Document's
        # identity_hash_version (which may be >= the incoming one after the
        # downgrade-protection logic in resolve_or_create).
        persisted_identity = DocumentIdentity(
            metadata_id=doc.metadata_id,
            content_hash=doc.content_hash,
            identity_hash_version=doc.identity_hash_version,
        )
        existing = doc.progress
        # Terminal-state invariant (coordinator §3.10 / Lock #6): a row may
        # be finished OR abandoned, never both. When the client sets one
        # terminal flag we explicitly clear the other so the row passes the
        # `ck_progress_abandoned_xor_finished` check constraint. "Finished
        # wins" if (defensively) the client sets both — finishing wipes any
        # abandoned mark. `percent` is preserved on the abandon transition
        # so abandoning at 60% remembers 60%.
        if item.finished_at is not None:
            abandoned_at = None
        else:
            abandoned_at = item.abandoned_at

        if existing is None:
            doc.progress = Progress(
                locator=item.locator,
                percent=item.percent,
                client_updated_at=item.client_updated_at,
                finished_at=item.finished_at,
                abandoned_at=abandoned_at,
            )
            results.append(
                ProgressPushResult(
                    document=persisted_identity,
                    status="accepted",
                    server_client_updated_at=item.client_updated_at,
                )
            )
            continue
        if item.client_updated_at > existing.client_updated_at:
            existing.locator = item.locator
            existing.percent = item.percent
            existing.client_updated_at = item.client_updated_at
            existing.finished_at = item.finished_at
            existing.abandoned_at = abandoned_at
            results.append(
                ProgressPushResult(
                    document=persisted_identity,
                    status="accepted",
                    server_client_updated_at=item.client_updated_at,
                )
            )
        else:
            results.append(
                ProgressPushResult(
                    document=persisted_identity,
                    status="stale",
                    server_client_updated_at=existing.client_updated_at,
                )
            )
    await session.commit()
    return ProgressPushResponse(results=results)


@router.get("/progress", response_model=ProgressPullResponse, response_model_exclude_unset=True)
async def pull_progress(
    since: Annotated[str, Query()],
    user_id: Annotated[str, Depends(current_user_id)],
    session: Annotated[AsyncSession, Depends(get_session)],
    cursor: Annotated[str | None, Query(pattern=r"^(start|v1:[0-9]{1,19})$")] = None,
) -> ProgressPullResponse:
    # Preserve the existing required ISO timestamp parameter, but return a
    # snapshot. Offline writes can have client timestamps older than `since`,
    # and writes may commit after a previous pull's SELECT. Clients apply LWW
    # locally, so replaying unchanged progress is safe and cannot skip updates.
    parse_since(since)
    statement = (
        select(Progress, Document)
        .join(Document, Document.pk == Progress.document_pk)
        .where(Document.user_id == user_id)
    )
    # Every writer serializes on the owner's transaction lock before its first
    # mutation. A revision therefore cannot overtake an uncommitted earlier
    # position for this account. Only advance to rows in this same SELECT.
    previous = 0
    if cursor and cursor != "start":
        previous = int(cursor[3:])
        # A restore can move the database behind a cursor persisted by a device.
        # Compare with this account rather than the global sequence, which may
        # already have advanced due to other readers.
        highest = await session.scalar(
            select(func.max(Progress.revision))
            .join(Document, Document.pk == Progress.document_pk)
            .where(Document.user_id == user_id)
        )
        if previous > (highest or 0):
            raise HTTPException(409, "progress_cursor_reset_required")
        statement = statement.where(Progress.revision > previous)
    rows = (await session.execute(statement.order_by(Progress.client_updated_at))).all()
    items: list[ProgressPullItem] = []
    for p, d in rows:
        # Defensive read (coordinator §3.10): the DB check constraint
        # forbids both terminal flags being set on new writes, but legacy
        # rows from before the constraint landed may still exist. Drop
        # `abandoned_at` when `finished_at` is also set (finished wins)
        # and emit a structured warning so we can spot the corrupt row.
        effective_abandoned_at = p.abandoned_at
        if p.finished_at is not None and p.abandoned_at is not None:
            logger.warning(
                "progress.terminal_state_both_set document_pk=%s finished_at=%s abandoned_at=%s",
                p.document_pk,
                p.finished_at,
                p.abandoned_at,
            )
            effective_abandoned_at = None
        items.append(
            ProgressPullItem(
                document=DocumentIdentity(
                    metadata_id=d.metadata_id,
                    content_hash=d.content_hash,
                    identity_hash_version=d.identity_hash_version,
                ),
                locator=p.locator,
                percent=p.percent,
                client_updated_at=p.client_updated_at,
                finished_at=p.finished_at,
                abandoned_at=effective_abandoned_at,
            )
        )
    server_time = datetime.now().astimezone()
    response = ProgressPullResponse(items=items, server_time=server_time)
    if cursor is not None:
        newest = max((position.revision for position, _ in rows), default=previous)
        response.next_cursor = f"v1:{newest}"
    return response
