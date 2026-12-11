"""Assistant data choices without a database or transport."""

from types import SimpleNamespace
from typing import Any
from unittest.mock import AsyncMock
from uuid import UUID

import pytest

from quinio_server.api.highlights import HighlightDocument, HighlightItem
from quinio_server.core.agent_highlights import (
    HighlightQuery,
    InvalidHighlightCursor,
    get_highlight,
    list_highlights,
    project_highlight,
)
from quinio_server.core.assistant_access import AssistantAccess, AssistantAccessDenied, load_access
from quinio_server.db.models import AssistantAccessPreference


def highlight():
    return HighlightItem(
        id=UUID(int=1),
        document=HighlightDocument(content_hash="edition"),
        locator="private-location",
        text="Private quotation",
        comment="Private notebook note",
        colour="YELLOW",
        book_title="Book",
        book_author="Writer",
        created_at=1,
        updated_at=2,
    )


def row():
    return SimpleNamespace(
        id=UUID(int=1),
        metadata_id="isbn:fixture",
        content_hash="edition",
        identity_hash_version=1,
        metadata_id_truncated=False,
        text="Private quotation",
        text_truncated=False,
        comment="Private notebook note",
        comment_truncated=False,
        book_title="Book",
        book_title_truncated=False,
        book_author="Writer",
        book_author_truncated=False,
        colour="YELLOW",
        created_at=1,
        updated_at=2,
    )


def test_legacy_full_projection_is_compatible_and_restricted_categories_are_null():
    item = highlight()
    assert project_highlight(item, AssistantAccess()).model_dump() == item.model_dump()
    library = project_highlight(item, AssistantAccess(excerpts=False, comments=False))
    assert library.text is None and library.locator is None and library.comment is None
    assert library.book_title == "Book"
    comments = project_highlight(item, AssistantAccess(library=False, excerpts=False))
    assert comments.comment == "Private notebook note"
    assert comments.document is None and comments.book_title is None
    assert comments.text is None and comments.locator is None


async def test_preferences_are_reader_scoped_and_legacy_absence_preserves_access():
    session: Any = SimpleNamespace(scalar=AsyncMock(return_value=None))
    assert await load_access(session, "reader") == (AssistantAccess(), False)
    assert session.scalar.call_args.args[0].compile().params == {"user_id_1": "reader"}
    session.scalar.return_value = AssistantAccessPreference(
        user_id="reader",
        library=True,
        excerpts=False,
        comments=False,
    )
    assert await load_access(session, "reader") == (
        AssistantAccess(excerpts=False, comments=False),
        True,
    )


async def test_library_only_listing_omits_text_notes_and_their_search_predicates():
    session: Any = SimpleNamespace(
        execute=AsyncMock(return_value=SimpleNamespace(all=lambda: [row()])),
    )
    page = await list_highlights(
        session,
        "reader",
        HighlightQuery(q="book"),
        access=AssistantAccess(excerpts=False, comments=False),
    )
    assert page.items[0].text is None and page.items[0].comment is None
    assert page.items[0].book_title == "Book"
    where = str(session.execute.call_args.args[0].whereclause)
    assert "highlights.book_title" in where and "highlights.book_author" in where
    assert "highlights.text" not in where and "highlights.comment" not in where


async def test_comments_only_search_has_no_excerpt_or_library_match_predicates():
    session: Any = SimpleNamespace(
        execute=AsyncMock(return_value=SimpleNamespace(all=lambda: [row()]))
    )
    page = await list_highlights(
        session,
        "reader",
        HighlightQuery(q="note"),
        access=AssistantAccess(library=False, excerpts=False),
    )
    assert page.items[0].comment == "Private notebook note"
    assert page.items[0].document is None and page.items[0].book_title is None
    where = str(session.execute.call_args.args[0].whereclause)
    assert "highlights.comment" in where
    assert "highlights.text" not in where and "highlights.book_title" not in where


async def test_revocation_prevents_all_highlight_reads_and_foreign_filters():
    session: Any = SimpleNamespace(execute=AsyncMock(), scalar=AsyncMock())
    revoked = AssistantAccess(library=False, excerpts=False, comments=False)
    with pytest.raises(AssistantAccessDenied, match="disabled"):
        await list_highlights(session, "reader", HighlightQuery(), access=revoked)
    with pytest.raises(AssistantAccessDenied, match="disabled"):
        await get_highlight(session, "reader", UUID(int=1), access=revoked)
    with pytest.raises(AssistantAccessDenied, match="library_not_shared"):
        await list_highlights(
            session,
            "reader",
            HighlightQuery(content_hash="edition"),
            access=AssistantAccess(library=False),
        )
    session.execute.assert_not_called()
    session.scalar.assert_not_called()


async def test_restricted_cursor_cannot_continue_after_grants_change():
    session: Any = SimpleNamespace(
        execute=AsyncMock(return_value=SimpleNamespace(all=lambda: [row(), row()]))
    )
    first = await list_highlights(
        session, "reader", HighlightQuery(limit=1), access=AssistantAccess(comments=False)
    )
    assert first.next_cursor
    with pytest.raises(InvalidHighlightCursor):
        await list_highlights(session, "reader", HighlightQuery(cursor=first.next_cursor))
