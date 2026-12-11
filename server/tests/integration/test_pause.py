import pytest
from httpx import ASGITransport, AsyncClient

pytestmark = [pytest.mark.requires_progress, pytest.mark.usefixtures("session")]
PATH = "/library/v1/pause/edition"
BOOKMARK = {"locator": '{"href":"chapter"}', "note": "私の質問\n" * 500, "passage": "A passage"}


async def test_pause_is_explicit_private_and_revisioned(app_under_test, cwa_users):
    cwa_users.update(alice="pw", bob="pw")
    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test"
    ) as c:
        assert (await c.get(PATH)).status_code == 401
        empty = await c.get(PATH, auth=("alice", "pw"))
        assert empty.json() == {"revision": 0, "bookmark": None}
        assert empty.headers["Cache-Control"] == "no-store"
        saved = await c.put(
            PATH, auth=("alice", "pw"), json={"expected_revision": 0, "bookmark": BOOKMARK}
        )
        assert saved.status_code == 200
        assert saved.json() == {"revision": 1, "bookmark": BOOKMARK}
        assert (await c.get(PATH, auth=("bob", "pw"))).json()["bookmark"] is None
        conflict = await c.put(
            PATH,
            auth=("alice", "pw"),
            json={"expected_revision": 0, "bookmark": {**BOOKMARK, "note": "competing"}},
        )
        assert conflict.status_code == 409
        assert conflict.json()["current"] == saved.json()
        assert (await c.get(PATH, auth=("alice", "pw"))).json() == saved.json()
        removed = await c.put(
            PATH, auth=("alice", "pw"), json={"expected_revision": 1, "bookmark": None}
        )
        assert removed.json() == {"revision": 2, "bookmark": None}
        # A stale device cannot resurrect an intentionally removed note.
        assert (
            await c.put(
                PATH, auth=("alice", "pw"), json={"expected_revision": 1, "bookmark": BOOKMARK}
            )
        ).status_code == 409


async def test_pause_limits_preserve_existing_multilingual_notes(app_under_test, cwa_users):
    cwa_users["alice"] = "pw"
    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test", auth=("alice", "pw")
    ) as c:
        bookmark = {**BOOKMARK, "note": "字" * 4000, "passage": "字" * 1500}
        assert (
            await c.put(PATH, json={"expected_revision": 0, "bookmark": bookmark})
        ).status_code == 200
        assert (await c.get(PATH)).json()["bookmark"] == bookmark
        too_long = await c.put(
            PATH, json={"expected_revision": 1, "bookmark": {**bookmark, "note": "x" * 4001}}
        )
        assert too_long.status_code == 422
