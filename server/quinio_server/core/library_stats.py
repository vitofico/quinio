"""Shared library counts and authors; usable without the AI schema."""

from dataclasses import dataclass

from sqlalchemy import and_, func, literal_column, select
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.db.models import Document, LibraryItem, Progress


@dataclass(frozen=True, slots=True)
class LibraryAuthor:
    name: str
    count: int


@dataclass(frozen=True, slots=True)
class LibraryCounts:
    total_books: int
    finished_count: int
    in_progress_count: int
    abandoned_count: int
    top_authors: list[LibraryAuthor]


async def library_counts(session: AsyncSession, user_id: str) -> LibraryCounts:
    # 1. total_books: alive library items for this user.
    total_books = (
        await session.scalar(
            select(func.count())
            .select_from(LibraryItem)
            .where(LibraryItem.user_id == user_id, LibraryItem.deleted_at.is_(None))
        )
    ) or 0

    # 2a. finished_count: library_items JOIN documents JOIN progress, where
    #     finished_at IS NOT NULL. The (user_id, content_hash) join is the
    #     only correct way to bridge — library_items.pk and documents.pk are
    #     independent identifiers.
    finished_count = (
        await session.scalar(
            select(func.count())
            .select_from(LibraryItem)
            .join(
                Document,
                and_(
                    Document.user_id == LibraryItem.user_id,
                    Document.content_hash == LibraryItem.content_hash,
                ),
            )
            .join(Progress, Progress.document_pk == Document.pk)
            .where(
                LibraryItem.user_id == user_id,
                LibraryItem.deleted_at.is_(None),
                Progress.finished_at.is_not(None),
            )
        )
    ) or 0

    # 2b. in_progress_count: started but not finished AND not abandoned.
    #     We do NOT cap at percent < 1: a book at percent=1 with finished_at
    #     IS NULL still counts as in-progress ("not done until the device
    #     says so"). PR-9 (Bundle 4) tightens this to require
    #     `abandoned_at IS NULL` so the three count buckets
    #     (`finished_count`, `in_progress_count`, `abandoned_count`) are
    #     mutually disjoint. User-visible effect: a book marked abandoned
    #     no longer counts as "Reading", matching the release-note framing
    #     "Reading excludes Abandoned".
    in_progress_count = (
        await session.scalar(
            select(func.count())
            .select_from(LibraryItem)
            .join(
                Document,
                and_(
                    Document.user_id == LibraryItem.user_id,
                    Document.content_hash == LibraryItem.content_hash,
                ),
            )
            .join(Progress, Progress.document_pk == Document.pk)
            .where(
                LibraryItem.user_id == user_id,
                LibraryItem.deleted_at.is_(None),
                Progress.finished_at.is_(None),
                Progress.abandoned_at.is_(None),
                Progress.percent > 0,
            )
        )
    ) or 0

    # 2c. abandoned_count: library_items JOIN documents JOIN progress, where
    #     abandoned_at IS NOT NULL. The XOR check constraint (PR-α migration
    #     progress_002_abandoned_at) guarantees finished_at IS NULL for
    #     these rows; we add the explicit predicate as belt-and-suspenders
    #     against future relaxation of the constraint.
    abandoned_count = (
        await session.scalar(
            select(func.count())
            .select_from(LibraryItem)
            .join(
                Document,
                and_(
                    Document.user_id == LibraryItem.user_id,
                    Document.content_hash == LibraryItem.content_hash,
                ),
            )
            .join(Progress, Progress.document_pk == Document.pk)
            .where(
                LibraryItem.user_id == user_id,
                LibraryItem.deleted_at.is_(None),
                Progress.abandoned_at.is_not(None),
                Progress.finished_at.is_(None),
            )
        )
    ) or 0

    # 3. top_authors: unnest the JSONB `authors` array via LATERAL and group.
    #    `jsonb_array_elements_text` returns typed text — no quoting weirdness.
    #    COUNT(DISTINCT LibraryItem.pk) defends against an upstream OPF
    #    parser ever emitting the same author twice in one array (it doesn't
    #    today, but cheaper to defend than to debug later). Secondary alpha
    #    sort is load-bearing for deterministic tiebreaks.
    author_col = (
        func.jsonb_array_elements_text(LibraryItem.authors)
        .table_valued("value")
        .render_derived(name="author")
    )
    author_value = literal_column("author.value")
    author_count = func.count(func.distinct(LibraryItem.pk))
    author_rows = (
        await session.execute(
            select(author_value.label("name"), author_count.label("c"))
            .select_from(LibraryItem)
            .join(author_col, literal_column("true"))
            .where(
                LibraryItem.user_id == user_id,
                LibraryItem.deleted_at.is_(None),
            )
            .group_by(author_value)
            .order_by(author_count.desc(), author_value.asc())
            .limit(5)
        )
    ).all()
    top_authors = [LibraryAuthor(name=row.name, count=int(row.c)) for row in author_rows]

    return LibraryCounts(
        total_books=int(total_books),
        finished_count=int(finished_count),
        in_progress_count=int(in_progress_count),
        abandoned_count=int(abandoned_count),
        top_authors=top_authors,
    )
