from uuid import uuid4

import pytest
from httpx import ASGITransport, AsyncClient, BasicAuth

pytestmark = [pytest.mark.requires_progress, pytest.mark.ci_lane("sync_only")]
PATH = "/library/v1/covers"
COVER = "https://covers.openlibrary.org/b/id/42-L.jpg"


async def test_newest_selection_and_reset_are_private_and_replay_safe(app_under_test, cwa_users):
    user, other = (f"cover-{uuid4().hex[:8]}" for _ in range(2))
    cwa_users.update({user: "pw", other: "pw"})
    auth = BasicAuth(user, "pw")
    selected = {
        "content_hash": "the-book",
        "cover_url": COVER,
        "changed_at": 100,
        "mutation_id": str(uuid4()),
    }
    reset = {**selected, "cover_url": None, "changed_at": 200, "mutation_id": str(uuid4())}
    transport = ASGITransport(app=app_under_test)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        assert (await client.post(PATH, auth=auth, json={"items": [selected]})).is_success
        response = await client.get(PATH, auth=auth)
        assert response.headers["cache-control"] == "no-store"
        assert response.json()["items"] == [
            {**selected, "follow_painting": False, "painted": False}
        ]
        assert (await client.get(PATH, auth=BasicAuth(other, "pw"))).json()["items"] == []

        assert (await client.post(PATH, auth=auth, json={"items": [reset]})).is_success
        assert (await client.post(PATH, auth=auth, json={"items": [selected]})).is_success
        assert (await client.get(PATH, auth=auth)).json()["items"] == [
            {**reset, "follow_painting": False, "painted": False}
        ]

        library = {"item": {"content_hash": "the-book", "title": "The book"}}
        assert (await client.put("/library/v1/items", auth=auth, json=library)).is_success
        assert (await client.get(PATH, auth=auth)).json()["items"][0]["cover_url"] is None

        invalid = {**selected, "cover_url": "https://example.test/cover.jpg"}
        assert (await client.post(PATH, auth=auth, json={"items": [invalid]})).status_code == 422
