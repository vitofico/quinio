from uuid import uuid4

import pytest
from httpx import ASGITransport, AsyncClient, BasicAuth

from quinio_server.core.ai.details import cover_etag
from quinio_server.db.models import BookCoverArt, BookDetails

pytestmark = [pytest.mark.requires_progress, pytest.mark.requires_ai]


async def test_selected_painting_updates_to_the_same_finished_image(
    app_under_test, cwa_users, session
):
    user = f"cover-{uuid4().hex[:8]}"
    cwa_users[user] = "pw"
    record = BookDetails(
        key=uuid4().hex + uuid4().hex,
        identity="content_hash:the-book",
        record={"title": "The book"},
        design={},
        model_id="test",
        prompt_version="1",
    )
    session.add(record)
    await session.commit()
    ref = f"/details/v1/covers/{record.key}?v={cover_etag(record)}"
    item = {
        "content_hash": "the-book",
        "cover_url": ref,
        "follow_painting": True,
        "changed_at": 1,
        "mutation_id": str(uuid4()),
    }
    transport = ASGITransport(app=app_under_test)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        auth = BasicAuth(user, "pw")
        path = "/library/v1/covers"
        assert (await client.post(path, auth=auth, json={"items": [item]})).is_success
        assert (await client.get(path, auth=auth)).json()["items"][0]["cover_url"] == ref

        session.add(
            BookCoverArt(
                key=record.key, status="painted", model_id="test", image=b"jpeg", digest="a"
            )
        )
        await session.commit()
        painted = f"/details/v1/covers/{record.key}?v={cover_etag(record, 'a')}"
        assert (await client.get(path, auth=auth)).json()["items"][0]["cover_url"] == painted

        drawn = {**item, "changed_at": 2, "follow_painting": False}
        assert (await client.post(path, auth=auth, json={"items": [drawn]})).is_success
        assert (await client.get(path, auth=auth)).json()["items"][0]["cover_url"] == ref
