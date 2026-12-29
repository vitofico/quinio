"""Shared library counts and authors; usable without the AI schema."""

from dataclasses import dataclass

from sqlalchemy import and_, case, func, literal_column, select
from sqlalchemy.ext.asyncio import AsyncSession

from quinio_server.db.models import BookInsight, Document, LibraryItem, Progress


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

    # Finish marks take precedence. Reaching 100% alone never marks a book finished.
    unfinished = Progress.finished_at.is_(None)
    finished_count, in_progress_count, abandoned_count = (
        await session.execute(
            select(
                func.count().filter(Progress.finished_at.is_not(None)),
                func.count().filter(
                    unfinished, Progress.abandoned_at.is_(None), Progress.percent > 0
                ),
                func.count().filter(unfinished, Progress.abandoned_at.is_not(None)),
            )
            .select_from(LibraryItem)
            .join(
                Document,
                and_(
                    Document.user_id == LibraryItem.user_id,
                    Document.content_hash == LibraryItem.content_hash,
                ),
            )
            .join(Progress, Progress.document_pk == Document.pk)
            .where(LibraryItem.user_id == user_id, LibraryItem.deleted_at.is_(None))
        )
    ).one()

    return LibraryCounts(
        total_books=int(total_books),
        finished_count=int(finished_count),
        in_progress_count=int(in_progress_count),
        abandoned_count=int(abandoned_count),
        top_authors=await top_authors(session, user_id),
    )


async def top_authors(
    session: AsyncSession, user_id: str, *, finished_only: bool = False
) -> list[LibraryAuthor]:
    """The five authors of most library books, or of most finished ones."""
    # Unnest the JSONB `authors` array via LATERAL and group.
    # `jsonb_array_elements_text` returns typed text — no quoting weirdness.
    # COUNT(DISTINCT LibraryItem.pk) defends against an upstream OPF
    # parser ever emitting the same author twice in one array (it doesn't
    # today, but cheaper to defend than to debug later). Secondary alpha
    # sort is load-bearing for deterministic tiebreaks.
    author_col = (
        func.jsonb_array_elements_text(LibraryItem.authors)
        .table_valued("value")
        .render_derived(name="author")
    )
    author_value = literal_column("author.value")
    author_count = func.count(func.distinct(LibraryItem.pk))
    query = (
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
    if finished_only:
        query = (
            query.join(
                Document,
                and_(
                    Document.user_id == LibraryItem.user_id,
                    Document.content_hash == LibraryItem.content_hash,
                ),
            )
            .join(Progress, Progress.document_pk == Document.pk)
            .where(Progress.finished_at.is_not(None))
        )
    return [LibraryAuthor(name=row.name, count=int(row.c)) for row in await session.execute(query)]


def picked_insight(user_id: str):
    """AI schema only. Prefer a metadata match, then the newest live insight."""
    pick_priority = case(
        (
            and_(
                BookInsight.metadata_id.is_not(None),
                BookInsight.metadata_id == LibraryItem.metadata_id,
            ),
            0,
        ),
        else_=1,
    )

    return (
        select(
            LibraryItem.pk.label("library_item_pk"),
            LibraryItem.content_hash.label("library_item_content_hash"),
            LibraryItem.user_id.label("library_item_user_id"),
            BookInsight.id.label("book_insight_id"),
        )
        .select_from(LibraryItem)
        .join(
            BookInsight,
            and_(
                BookInsight.superseded_at.is_(None),
                (
                    (
                        BookInsight.metadata_id.is_not(None)
                        & (BookInsight.metadata_id == LibraryItem.metadata_id)
                    )
                    | (BookInsight.content_hash == LibraryItem.content_hash)
                ),
            ),
        )
        .where(
            LibraryItem.user_id == user_id,
            LibraryItem.deleted_at.is_(None),
        )
        .order_by(
            LibraryItem.pk, pick_priority, BookInsight.generated_at.desc(), BookInsight.id.desc()
        )
        .distinct(LibraryItem.pk)
        .subquery("picked_insight")
    )
