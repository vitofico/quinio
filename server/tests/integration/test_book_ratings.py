"""Contract for private manual star ratings shared between devices."""

import asyncio
from time import time_ns

import pytest
from httpx import ASGITransport, AsyncClient

pytestmark = [pytest.mark.requires_progress, pytest.mark.usefixtures("session")]
PATH = "/library/v1/book-ratings"


def rating(key="A", stars=4, at=1):
    return {"book_key": key, "stars": stars, "updated_at": at}


async def test_ratings_converge_retain_clears_and_isolate_accounts(app_under_test, cwa_users):
    cwa_users.update(alice="pw", bob="pw")
    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test"
    ) as client:
        assert (await client.post(PATH, json={"ratings": []})).status_code == 401

        async def sync(*ratings, user="alice"):
            result = await client.post(PATH, auth=(user, "pw"), json={"ratings": ratings})
            assert result.status_code == 200, result.text
            assert result.headers["cache-control"] == "no-store"
            return result.json()["ratings"]

        assert await sync() == []
        batch = [rating("a", 1), rating("A", 5), rating("A", 2), rating(" A ", 3)]
        expected = [rating(" A ", 3), rating("A", 5), rating("a", 1)]
        assert await sync(*batch) == expected
        assert await sync(*reversed(batch)) == expected
        assert await sync(user="bob") == []
        assert await sync(rating("a", 5), user="bob") == [rating("a", 5)]
        expected[1] = rating("A", None)
        assert await sync(expected[1]) == expected
        assert await sync(*batch) == expected
        assert await sync() == expected
        await asyncio.gather(sync(rating("A", 5, 2)), sync(rating("A", 2, 3)))
        expected[1] = rating("A", 2, 3)
        assert await sync() == expected
        assert await sync(user="bob") == [rating("a", 5)]


async def test_invalid_ratings_are_atomic_and_do_not_echo_submitted_keys(app_under_test, cwa_users):
    cwa_users["alice"] = "pw"
    async with AsyncClient(
        transport=ASGITransport(app=app_under_test), base_url="http://test", auth=("alice", "pw")
    ) as client:
        private = rating("private-title")
        for invalid in (
            rating(""),
            rating(" \t"),
            rating("a" * 257),
            rating("x\x00y"),
            rating(stars=0),
            rating(stars=6),
            rating(stars=True),
            rating(stars="4"),
            rating(stars=4.0),
            rating(at=-1),
            rating(at=True),
            rating(at=time_ns() // 1_000_000 + 600_000),
            {"book_key": "x", "updated_at": 0},
            {**private, "subject": "bob"},
        ):
            response = await client.post(PATH, json={"ratings": [private, invalid]})
            assert response.status_code == 422, response.text
            assert response.headers["cache-control"] == "no-store"
            assert "private-title" not in response.text
        assert (await client.post(PATH, json={"ratings": []})).json() == {"ratings": []}
        rows = [rating(f"{i:03d}") for i in range(100)]
        extra = rating("z" * 256, None, 0)
        assert (await client.post(PATH, json={"ratings": [*rows, extra]})).status_code == 422
        assert (await client.post(PATH, json={"ratings": rows})).json() == {"ratings": rows}
        assert (await client.post(PATH, json={"ratings": [extra]})).json() == {
            "ratings": [*rows, extra]
        }
