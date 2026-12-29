import base64
import json
from datetime import datetime
from pathlib import Path

import pytest
from httpx import ASGITransport, AsyncClient
from sqlalchemy import event

# All tests in this file hit /sync/v1/* and so require the progress router.
pytestmark = [
    pytest.mark.requires_progress,
    pytest.mark.usefixtures("session"),
    pytest.mark.ci_lane("sync_only"),
]


def _basic(user: str, pw: str) -> dict[str, str]:
    token = base64.b64encode(f"{user}:{pw}".encode()).decode("ascii")
    return {"Authorization": f"Basic {token}"}


@pytest.fixture
def progress_wire_fixture():
    fixture_path = Path(__file__).resolve().parents[1] / "fixtures" / "progress-sync.json"
    return json.loads(fixture_path.read_text())


async def test_post_progress_creates_document_and_progress(
    app_under_test, cwa_users, progress_wire_fixture
):
    fixture = progress_wire_fixture
    cwa_users["wire-contract-reader"] = "fixture-password"
    headers = _basic("wire-contract-reader", "fixture-password")
    transport = ASGITransport(app=app_under_test)

    async with AsyncClient(transport=transport, base_url="http://test") as client:
        pushed = await client.post("/sync/v1/progress", headers=headers, json=fixture["push"])
        assert pushed.status_code == 200, pushed.text
        assert pushed.json() == fixture["push_response"]

        pulled = await client.get(
            "/sync/v1/progress", headers=headers, params={"since": "2026-01-01T00:00:00Z"}
        )
        assert pulled.status_code == 200, pulled.text

    response = pulled.json()
    assert datetime.fromisoformat(response["server_time"]).utcoffset() is not None
    assert response == {**fixture["pull"], "server_time": response["server_time"]}


async def test_post_progress_lww_keeps_newer(app_under_test):
    transport = ASGITransport(app=app_under_test)
    headers = _basic("alice", "alicepass")
    base = {
        "document": {"metadata_id": "abc", "content_hash": "hash1"},
        "locator": "loc",
        "percent": 0.1,
    }
    async with AsyncClient(transport=transport, base_url="http://test") as c:
        # newer first
        r1 = await c.post(
            "/sync/v1/progress",
            headers=headers,
            json={
                "items": [
                    {**base, "percent": 0.5, "client_updated_at": "2026-05-05T13:00:00+00:00"}
                ]
            },
        )
        assert r1.status_code == 200
        # older comes after
        r2 = await c.post(
            "/sync/v1/progress",
            headers=headers,
            json={
                "items": [
                    {**base, "percent": 0.1, "client_updated_at": "2026-05-05T12:00:00+00:00"}
                ]
            },
        )
        assert r2.status_code == 200
        assert r2.json()["results"][0]["status"] == "stale"
        # GET — should reflect the 0.5 value
        r3 = await c.get("/sync/v1/progress?since=2026-01-01T00:00:00+00:00", headers=headers)
        assert r3.status_code == 200
        items = [row for row in r3.json()["items"] if row["document"]["content_hash"] == "hash1"]
        assert len(items) == 1
        assert items[0]["percent"] == 0.5


async def test_get_progress_filters_by_user(app_under_test):
    transport = ASGITransport(app=app_under_test)
    async with AsyncClient(transport=transport, base_url="http://test") as c:
        await c.post(
            "/sync/v1/progress",
            headers=_basic("alice", "alicepass"),
            json={
                "items": [
                    {
                        "document": {"metadata_id": "a", "content_hash": "h"},
                        "locator": "l",
                        "percent": 0.1,
                        "client_updated_at": "2026-05-05T12:00:00+00:00",
                    }
                ]
            },
        )
        r = await c.get(
            "/sync/v1/progress?since=2026-01-01T00:00:00+00:00", headers=_basic("bob", "bobpass")
        )
    assert r.status_code == 200
    assert r.json()["items"] == []


async def test_unauthenticated_request_rejected(app_under_test):
    transport = ASGITransport(app=app_under_test)
    async with AsyncClient(transport=transport, base_url="http://test") as c:
        r = await c.get("/sync/v1/progress?since=2026-01-01T00:00:00+00:00")
    assert r.status_code == 401


async def test_post_progress_round_trips_finished_at(app_under_test):
    transport = ASGITransport(app=app_under_test)
    headers = _basic("alice", "alicepass")
    body = {
        "items": [
            {
                "document": {"metadata_id": "fa1", "content_hash": "fa1"},
                "locator": "loc",
                "percent": 0.99,
                "client_updated_at": "2026-05-09T12:00:00+00:00",
                "finished_at": "2026-05-09T12:00:00+00:00",
            }
        ]
    }
    async with AsyncClient(transport=transport, base_url="http://test") as c:
        r = await c.post("/sync/v1/progress", json=body, headers=headers)
        assert r.status_code == 200, r.text
        r2 = await c.get("/sync/v1/progress?since=2026-01-01T00:00:00+00:00", headers=headers)
    items = r2.json()["items"]
    pulled = next(i for i in items if i["document"]["content_hash"] == "fa1")
    assert pulled["finished_at"] == "2026-05-09T12:00:00+00:00"


async def test_post_progress_omits_finished_at_when_absent(app_under_test):
    transport = ASGITransport(app=app_under_test)
    headers = _basic("alice", "alicepass")
    body = {
        "items": [
            {
                "document": {"metadata_id": "noFa", "content_hash": "noFa"},
                "locator": "loc",
                "percent": 0.5,
                "client_updated_at": "2026-05-09T12:00:00+00:00",
            }
        ]
    }
    async with AsyncClient(transport=transport, base_url="http://test") as c:
        r = await c.post("/sync/v1/progress", json=body, headers=headers)
        assert r.status_code == 200
        r2 = await c.get("/sync/v1/progress?since=2026-01-01T00:00:00+00:00", headers=headers)
    items = r2.json()["items"]
    pulled = next(i for i in items if i["document"]["content_hash"] == "noFa")
    assert pulled["finished_at"] is None


async def test_post_progress_lww_overwrites_finished_with_unfinished(app_under_test):
    """Restart on a newer client must clear server-side finished_at."""
    transport = ASGITransport(app=app_under_test)
    headers = _basic("alice", "alicepass")
    base_doc = {"metadata_id": "lww", "content_hash": "lww"}
    async with AsyncClient(transport=transport, base_url="http://test") as c:
        # finished
        await c.post(
            "/sync/v1/progress",
            json={
                "items": [
                    {
                        "document": base_doc,
                        "locator": "end",
                        "percent": 0.99,
                        "client_updated_at": "2026-05-09T12:00:00+00:00",
                        "finished_at": "2026-05-09T12:00:00+00:00",
                    }
                ]
            },
            headers=headers,
        )
        # restart pushes newer unfinished
        r = await c.post(
            "/sync/v1/progress",
            json={
                "items": [
                    {
                        "document": base_doc,
                        "locator": "",
                        "percent": 0.0,
                        "client_updated_at": "2026-05-09T13:00:00+00:00",
                    }
                ]
            },
            headers=headers,
        )
        assert r.status_code == 200
        assert r.json()["results"][0]["status"] == "accepted"
        r2 = await c.get("/sync/v1/progress?since=2026-01-01T00:00:00+00:00", headers=headers)
    items = [i for i in r2.json()["items"] if i["document"]["content_hash"] == "lww"]
    assert len(items) == 1
    assert items[0]["percent"] == 0.0
    assert items[0]["finished_at"] is None


async def test_offline_progress_uploaded_after_cursor_is_returned(app_under_test):
    """A new upload can predate another device's last successful pull."""
    headers = _basic("alice", "alicepass")
    transport = ASGITransport(app=app_under_test)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        before = await client.get(
            "/sync/v1/progress", params={"since": "2026-01-01T00:00:00Z"}, headers=headers
        )
        assert before.status_code == 200
        cursor = before.json()["server_time"]
        pushed = await client.post(
            "/sync/v1/progress",
            headers=headers,
            json={
                "items": [
                    {
                        "document": {"content_hash": "offline-after-cursor"},
                        "locator": "offline-chapter",
                        "percent": 0.7,
                        "client_updated_at": "2026-05-05T12:00:00Z",
                    }
                ]
            },
        )
        assert pushed.status_code == 200, pushed.text
        pulled = await client.get("/sync/v1/progress", params={"since": cursor}, headers=headers)
        assert pulled.status_code == 200
        offline = next(
            item
            for item in pulled.json()["items"]
            if item["document"]["content_hash"] == "offline-after-cursor"
        )
        assert offline["locator"] == "offline-chapter"
        # Snapshot replay stays safe for clients that keep advancing their cursor.
        again = await client.get(
            "/sync/v1/progress", params={"since": pulled.json()["server_time"]}, headers=headers
        )
        assert offline in again.json()["items"]


@pytest.mark.parametrize("existing", [False, True])
async def test_concurrent_progress_pushes_preserve_newest(app_under_test, existing):
    """Independent request sessions must handle first creation and later LWW."""
    import asyncio

    headers = _basic("alice", "alicepass")
    identity = {"metadata_id": f"concurrent-{existing}", "content_hash": f"concurrent-{existing}"}
    transport = ASGITransport(app=app_under_test, raise_app_exceptions=False)
    async with AsyncClient(transport=transport, base_url="http://test") as client:

        async def push(second):
            return await client.post(
                "/sync/v1/progress",
                headers=headers,
                json={
                    "items": [
                        {
                            "document": identity,
                            "locator": f"position-{second}",
                            "percent": second / 100,
                            "client_updated_at": f"2026-05-05T12:00:{second:02d}Z",
                        }
                    ]
                },
            )

        if existing:
            initial = await push(0)
            assert initial.status_code == 200, initial.text
        # Newest is launched first so completion order cannot substitute for LWW.
        responses = await asyncio.gather(*(push(second) for second in range(12, 0, -1)))
        assert all(response.status_code == 200 for response in responses), [
            (response.status_code, response.text) for response in responses
        ]
        pulled = await client.get(
            "/sync/v1/progress", params={"since": "2026-01-01T00:00:00Z"}, headers=headers
        )
        rows = [
            item
            for item in pulled.json()["items"]
            if item["document"]["content_hash"] == identity["content_hash"]
        ]
        assert len(rows) == 1
        assert rows[0]["locator"] == "position-12"
        assert rows[0]["percent"] == 0.12


async def test_progress_cursor_returns_late_offline_edit_and_supports_snapshot_repair(
    app_under_test, cwa_users, progress_wire_fixture
):
    cwa_users["reader"] = "pw"
    path = "/sync/v1/progress"
    params = {"since": "2030-01-01T00:00:00Z", "cursor": "start"}
    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test", auth=("reader", "pw")
    ) as client:
        items = progress_wire_fixture["push"]["items"]
        assert (await client.post(path, json={"items": [items[1]]})).status_code == 200
        initial = (await client.get(path, params=params)).json()
        assert len(initial["items"]) == 1
        check = {**params, "cursor": initial["next_cursor"]}
        assert (await client.get(path, params=check)).json()["items"] == []
        assert (await client.post(path, json={"items": [items[0]]})).status_code == 200
        change = (await client.get(path, params=check)).json()
        assert [x["locator"] for x in change["items"]] == [items[0]["locator"]]
        assert change["next_cursor"] != initial["next_cursor"]
        assert len((await client.get(path, params=params)).json()["items"]) == 2
        legacy = (await client.get(path, params={"since": params["since"]})).json()
        assert len(legacy["items"]) == 2 and "next_cursor" not in legacy
        ahead = await client.get(path, params={**params, "cursor": "v1:9999999999999999999"})
        assert ahead.status_code == 409
        assert ahead.json()["detail"] == "progress_cursor_reset_required"


@pytest.mark.parametrize("library_first", [False, True])
async def test_progress_rejects_mismatched_hash_before_mutation(app_under_test, library_first):
    path = "/sync/v1/progress"
    a = {"metadata_id": "edition-probe", "content_hash": "old-hash"}
    b = {**a, "content_hash": "incoming-hash"}
    original = {
        "document": a,
        "locator": "original",
        "percent": 0.2,
        "client_updated_at": "2026-01-01T10:00:00Z",
    }
    replacement = {
        **original,
        "document": b,
        "locator": "wrong",
        "client_updated_at": "2026-01-01T11:00:00Z",
    }
    async with AsyncClient(
        transport=ASGITransport(app=app_under_test),
        base_url="http://test",
        auth=("alice", "alicepass"),
    ) as client:
        if library_first:
            saved = await client.put(
                "/library/v1/items", json={"item": {**a, "title": "Original", "authors": []}}
            )
        else:
            saved = await client.post(path, json={"items": [original]})
        assert saved.status_code == 200, saved.text
        other = {**original, "document": {"content_hash": "other"}}
        for batch in ([other, replacement], [replacement, original], [original, replacement]):
            response = await client.post(path, json={"items": batch})
            assert response.status_code == 409, response.text
            assert response.json()["detail"]["incoming_identity_hash"] == "incoming-hash"
        assert (await client.post(path, json={"items": [original]})).status_code == 200
        items = (await client.get(path, params={"since": "1970-01-01T00:00:00Z"})).json()["items"]
        assert [row["locator"] for row in items] == ["original"]
        # A progress-only edition also fences a subsequent library admission.
        conflict = await client.post(
            "/library/v1/sync",
            json={
                "items": [
                    {
                        "identity_hash": b["content_hash"],
                        "metadata_id": b["metadata_id"],
                        "status": "present",
                        "title": "Rejected",
                        "authors": [],
                    }
                ]
            },
        )
        assert conflict.status_code == 409, conflict.text


@pytest.mark.parametrize(
    "change",
    [
        {"document": {"identity_hash_version": 2**31}},
        {"document": {"content_hash": ""}},
        {"document": {"content_hash": "x" * 1025}},
        {"document": {"metadata_id": "x" * 10_000}},
        {"locator": "a\x00b"},
    ],
)
async def test_a_position_the_database_cannot_hold_is_refused(
    app_under_test, cwa_users, progress_wire_fixture, change
):
    cwa_users["bounded-reader"] = "fixture-password"
    item = progress_wire_fixture["push"]["items"][0]
    item = {**item, **change, "document": {**item["document"], **change.get("document", {})}}
    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test"
    ) as client:
        r = await client.post(
            "/sync/v1/progress",
            headers=_basic("bounded-reader", "fixture-password"),
            json={"items": [item]},
        )
    assert r.status_code == 422


async def test_an_unreadable_since_is_refused_and_one_without_a_zone_is_utc(app_under_test):
    headers = _basic("alice", "alicepass")
    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test"
    ) as client:
        for path in ("/sync/v1/progress", "/library/v1/items"):
            for bad in ("yesterday", "0001-01-01T00:00:00+14:00"):
                r = await client.get(path, headers=headers, params={"since": bad})
                assert (r.status_code, r.json()) == (422, {"detail": "invalid_since"})
            r = await client.get(path, headers=headers, params={"since": "2026-01-01T00:00:00"})
            assert r.status_code == 200, r.text


async def test_one_odd_position_does_not_stop_the_others(app_under_test, progress_wire_fixture):
    headers = _basic("alice", "alicepass")
    item = progress_wire_fixture["push"]["items"][0]

    def named(name, **change):
        return {**item, "document": {"content_hash": name}, **change}

    items = [
        named("rounded", percent=1.0001),
        named("zoneless", client_updated_at="2026-05-07T09:14:32"),
        named("normal", percent=0.5),
    ]
    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test"
    ) as client:
        # The second push compares the zoneless date with the stored one.
        for _ in range(2):
            r = await client.post("/sync/v1/progress", headers=headers, json={"items": items})
            assert r.status_code == 200, r.text
        pulled = await client.get(
            "/sync/v1/progress", headers=headers, params={"since": "2026-01-01T00:00:00Z"}
        )
    stored = {i["document"]["content_hash"]: i for i in pulled.json()["items"]}
    assert stored.keys() == {"rounded", "zoneless", "normal"}
    assert stored["rounded"]["percent"] == 1.0
    at = datetime.fromisoformat(stored["zoneless"]["client_updated_at"])
    assert at == datetime.fromisoformat("2026-05-07T09:14:32+00:00")


async def test_a_large_push_reads_the_known_positions_at_once(app_under_test):
    headers = _basic("alice", "alicepass")

    def push(day):
        return {
            "items": [
                {
                    "document": {"metadata_id": f"meta-{n}", "content_hash": f"hash-{n}"},
                    "locator": f"at-{day}",
                    "percent": 0.1,
                    "client_updated_at": f"2026-05-0{day}T09:00:00Z",
                }
                for n in range(100)
            ]
        }

    selects = []

    def record(conn, cursor, statement, *_):
        if statement.lstrip().upper().startswith("SELECT"):
            selects.append(statement)

    engine = app_under_test.state.identity_factory.kw["bind"].sync_engine
    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test"
    ) as client:
        first = await client.post("/sync/v1/progress", headers=headers, json=push(1))
        assert first.status_code == 200, first.text
        event.listen(engine, "before_cursor_execute", record)
        try:
            second = await client.post("/sync/v1/progress", headers=headers, json=push(2))
        finally:
            event.remove(engine, "before_cursor_execute", record)
    assert {r["status"] for r in second.json()["results"]} == {"accepted"}
    assert len(second.json()["results"]) == 100
    assert 0 < len(selects) < 10


async def test_a_push_can_name_one_book_more_than_once(app_under_test):
    """The second mention sees what the first one stored: the document it
    created, the metadata id it was missing and the position it wrote."""
    headers = _basic("alice", "alicepass")

    def item(document, hour, version=1):
        return {
            "document": {**document, "identity_hash_version": version},
            "locator": f"at-{hour}",
            "percent": 0.1,
            "client_updated_at": f"2026-05-01T0{hour}:00:00Z",
        }

    items = [
        item({"content_hash": "h"}, 2, version=2),
        item({"content_hash": "h", "metadata_id": "m"}, 3),
        item({"content_hash": "h", "metadata_id": "m"}, 1),
    ]
    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test"
    ) as client:
        r = await client.post("/sync/v1/progress", headers=headers, json={"items": items})
        assert r.status_code == 200, r.text
        pulled = await client.get(
            "/sync/v1/progress", headers=headers, params={"since": "2026-01-01T00:00:00Z"}
        )
    results = r.json()["results"]
    assert [x["status"] for x in results] == ["accepted", "accepted", "stale"]
    assert [x["document"]["metadata_id"] for x in results] == [None, "m", "m"]
    (stored,) = pulled.json()["items"]
    assert stored["locator"] == "at-3"
    assert stored["document"] == {
        "metadata_id": "m",
        "content_hash": "h",
        "identity_hash_version": 2,
    }
