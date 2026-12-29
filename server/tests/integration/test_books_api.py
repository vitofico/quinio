"""``/books/v1`` against real Postgres, real native sessions and a books folder."""

from __future__ import annotations

import asyncio
import hashlib
import logging
import os
import time
from datetime import timedelta
from uuid import UUID

import pytest
from sqlalchemy import text

from quinio_server.core import books

PASSWORD = "synthetic-password"  # pragma: allowlist secret
EPUB = b"PK\x03\x04" + b"synthetic chapter text\n" * 200
BOOKS = "/books/v1/books"


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


@pytest.fixture
def folder(tmp_path) -> books.Folder:
    return books.Folder(tmp_path / "books")


@pytest.fixture
def service(client_factory, folder):
    def build(**env):
        return client_factory(
            **{
                "auth_backend": "native",
                "skip_auth_overrides": True,
                "books_dir": str(folder.root),
            }
            | env
        )

    return build


async def bearer(app, email="reader@example.test") -> dict[str, str]:
    await app.state.auth_backend.register(email=email, password=PASSWORD)
    token, _ = await app.state.auth_backend.login(email=email, password=PASSWORD)
    return {"Authorization": f"Bearer {token}"}


async def create(client, auth, data=EPUB, content_hash="hash-1", **extra):
    body = {"content_hash": content_hash, "sha256": sha(data), "bytes": len(data)} | extra
    return await client.post(BOOKS, headers=auth, json=body)


async def upload(client, auth, book_id, data=EPUB, **kwargs):
    headers = auth | kwargs.pop("headers", {})
    return await client.put(f"{BOOKS}/{book_id}/content", headers=headers, content=data, **kwargs)


async def hosted(client, auth, data=EPUB, content_hash="hash-1") -> str:
    created = await create(client, auth, data, content_hash)
    assert created.status_code == 201, created.text
    sent = await upload(client, auth, created.json()["id"], data)
    assert sent.status_code == 200, sent.text
    assert sent.json()["state"] == "ready"
    return created.json()["id"]


async def caps(client, auth) -> dict:
    response = await client.get("/books/v1/capabilities", headers=auth)
    assert response.status_code == 200, response.text
    return response.json()


async def sweep(app) -> None:
    await books.sweep(app.state.identity_factory, app.state.books_folder)


def stored(folder) -> set[tuple[str, str]]:
    return {entry for batch in folder.batches() for entry in batch}


async def test_off_unless_a_folder_is_set(client_factory, service, app, session):
    async with client_factory(auth_backend="native", skip_auth_overrides=True) as client:
        auth = await bearer(app)
        assert (await client.get("/books/v1/capabilities", headers=auth)).status_code == 404
        assert (await create(client, auth)).status_code == 404
        me = await client.get("/auth/v1/me", headers=auth)
        assert me.json()["capabilities"]["book_hosting"] is False

    async with service(progress_enabled="false") as client:
        auth = await bearer(app, "second@example.test")
        assert (await client.get("/books/v1/capabilities", headers=auth)).status_code == 404
    assert any("Hosted books are off" in w for w in app.state.config_warnings)

    async with service(progress_enabled="true") as client:
        auth = await bearer(app, "third@example.test")
        assert await caps(client, auth) == {
            "max_file_bytes": 100 * 1024 * 1024,
            "allowance_bytes": 2 * 1024 * 1024 * 1024,
            "used_bytes": 0,
        }
        me = await client.get("/auth/v1/me", headers=auth)
        assert me.json()["capabilities"]["book_hosting"] is True
        assert (await client.get("/books/v1/capabilities")).status_code == 401


async def test_round_trip(service, app, folder, session, caplog):
    caplog.set_level(logging.DEBUG)
    async with service() as client:
        auth = await bearer(app)
        created = await create(client, auth)
        assert created.status_code == 201, created.text
        book_id = created.json()["id"]
        assert created.json()["state"] == "pending"
        replay = await create(client, auth)
        assert replay.status_code == 200
        assert replay.json()["id"] == book_id
        early = await client.get(f"{BOOKS}/{book_id}/content", headers=auth)
        assert early.status_code == 409
        assert early.json() == {"detail": "not_ready"}

        sent = await upload(client, auth, book_id)
        assert sent.status_code == 200, sent.text
        assert sent.json()["state"] == "ready"
        again = await upload(client, auth, book_id)
        assert again.json() == {"detail": "already_uploaded"}
        # The same hash with other bytes cannot replace a finished book.
        other = await create(client, auth, EPUB + b"\n")
        assert other.status_code == 409
        assert other.json() == {"detail": "content_conflict"}
        assert (await create(client, auth)).json()["id"] == book_id

        got = await client.get(f"{BOOKS}/{book_id}/content", headers=auth)
        assert got.status_code == 200
        assert got.content == EPUB
        assert got.headers["content-length"] == str(len(EPUB))
        assert got.headers["etag"] == f'"{sha(EPUB)}"'
        assert got.headers["content-type"] == "application/epub+zip"
        assert got.headers["x-content-type-options"] == "nosniff"
        assert got.headers["cache-control"] == "no-store"

        listed = (await client.get(BOOKS, headers=auth)).json()["books"]
        assert [b["id"] for b in listed] == [book_id]
        assert set(listed[0]) == {
            "id",
            "content_hash",
            "identity_hash_version",
            "bytes",
            "sha256",
            "state",
            "created_at",
            "updated_at",
        }
        assert (listed[0]["content_hash"], listed[0]["state"]) == ("hash-1", "ready")
        assert list(folder.incoming.iterdir()) == []
    assert "synthetic chapter" not in caplog.text
    assert "hash-1" not in caplog.text


async def test_another_account_sees_nothing(service, app, folder, session):
    async with service() as client:
        alice = await bearer(app, "alice@example.test")
        bob = await bearer(app, "bob@example.test")
        book_id = await hosted(client, alice)
        # The same book is Bob's own, with its own record.
        assert (await create(client, bob)).json()["id"] != book_id
        for response in (
            await upload(client, bob, book_id),
            await client.get(f"{BOOKS}/{book_id}/content", headers=bob),
            await client.delete(f"{BOOKS}/{book_id}", headers=bob),
        ):
            assert response.status_code == 404
            assert response.json() == {"detail": "book_not_found"}
        assert [b["id"] for b in (await client.get(BOOKS, headers=alice)).json()["books"]] == [
            book_id
        ]
        assert (await client.get(f"{BOOKS}/{book_id}/content", headers=alice)).content == EPUB


async def test_upload_checks(service, app, folder, session):
    async with service(books_max_file_bytes=len(EPUB) + 10) as client:
        auth = await bearer(app)
        too_big = await create(client, auth, EPUB + b"x" * 11)
        assert too_big.status_code == 413
        assert too_big.json() == {"detail": "book_too_large"}
        extra = await client.post(
            BOOKS,
            headers=auth,
            json={"content_hash": "h", "sha256": sha(EPUB), "bytes": 1, "title": "x"},
        )
        assert extra.status_code == 422

        book_id = (await create(client, auth)).json()["id"]

        async def chunks(data):
            yield data[:100]
            yield data[100:]

        # Past the route's ceiling with no Content-Length: the middleware stops it.
        over = await upload(client, auth, book_id, chunks(EPUB + b"x" * 11))
        assert over.status_code == 413
        longer = await upload(client, auth, book_id, chunks(EPUB + b"x" * 5))
        assert longer.json() == {"detail": "size_mismatch"}
        shorter = await upload(client, auth, book_id, chunks(EPUB[:-1]))
        assert shorter.json() == {"detail": "size_mismatch"}
        declared = await upload(client, auth, book_id, EPUB + b"x")
        assert declared.json() == {"detail": "size_mismatch"}
        corrupted = await upload(client, auth, book_id, EPUB.replace(b"chapter", b"CHAPTER", 1))
        assert corrupted.status_code == 422
        assert corrupted.json() == {"detail": "checksum_mismatch"}
        assert list(folder.incoming.iterdir()) == []
        assert stored(folder) == set()

        # Any media type is accepted, and the body may arrive chunked.
        sent = await upload(
            client, auth, book_id, chunks(EPUB), headers={"Content-Type": "text/plain"}
        )
        assert sent.status_code == 200, sent.text

        # Every other route keeps the global 1 MiB limit.
        big = await client.post(BOOKS, headers=auth, content=b"x" * (1024 * 1024 + 1))
        assert big.status_code == 413


async def test_a_pending_record_can_change_its_mind(service, app, folder, session):
    async with service() as client:
        auth = await bearer(app)
        first = (await create(client, auth)).json()["id"]
        changed = await create(client, auth, EPUB + b"\n")
        assert changed.status_code == 201
        assert changed.json()["id"] != first
        assert (await upload(client, auth, first)).status_code == 404
        assert (await caps(client, auth))["used_bytes"] == len(EPUB) + 1


async def test_allowance_from_settings(service, app, folder, session):
    async with service(books_max_bytes_per_account=2 * len(EPUB) + 5) as client:
        auth = await bearer(app)
        first = await hosted(client, auth, EPUB, "hash-1")
        second = await create(client, auth, EPUB + b"\n", "hash-2")
        assert second.status_code == 201
        # Unfinished uploads count too.
        full = await create(client, auth, EPUB + b"\n\n", "hash-3")
        assert full.status_code == 403
        assert full.json() == {"detail": "storage_allowance_exceeded"}
        assert await caps(client, auth) == {
            "max_file_bytes": 100 * 1024 * 1024,
            "allowance_bytes": 2 * len(EPUB) + 5,
            "used_bytes": 2 * len(EPUB) + 1,
        }

        deleted = await client.delete(f"{BOOKS}/{first}", headers=auth)
        assert deleted.status_code == 204
        assert stored(folder) == set()
        assert (await client.delete(f"{BOOKS}/{first}", headers=auth)).status_code == 404
        assert (await client.get(f"{BOOKS}/{first}/content", headers=auth)).status_code == 404
        assert (await create(client, auth, EPUB + b"\n\n", "hash-3")).status_code == 201


class StubPolicy:
    def __init__(self, allowance: int) -> None:
        self.allowance = allowance
        self.asked: list[str] = []

    async def storage_bytes(self, user_id: str) -> int:
        self.asked.append(user_id)
        return self.allowance

    async def allow_sync(self, user_id: str) -> bool:
        return True


async def signin(app, email: str) -> tuple[int, dict[str, str]]:
    number = await app.state.auth_backend.register(email=email, password=PASSWORD)
    token, _ = await app.state.auth_backend.login(email=email, password=PASSWORD)
    return number, {"Authorization": f"Bearer {token}"}


async def test_allowance_from_the_hosted_policy(service, app, folder, session):
    async with service(books_max_bytes_per_account=10 * len(EPUB)) as client:
        policy = StubPolicy(len(EPUB))
        app.state.hosted_policy = policy
        number, auth = await signin(app, "reader@example.test")
        await hosted(client, auth)
        refused = await create(client, auth, b"x", "hash-2")
        assert refused.status_code == 403
        assert refused.json() == {"detail": "storage_allowance_exceeded"}
        assert (await caps(client, auth))["allowance_bytes"] == len(EPUB)
        assert set(policy.asked) == {f"native:{number}"}


async def test_a_calibre_bound_account(service, app, folder, session):
    """The policy is asked about the account; rows and files use its Calibre scope."""
    async with service() as client:
        policy = StubPolicy(10 * len(EPUB))
        app.state.hosted_policy = policy
        number, auth = await signin(app, "bound@example.test")
        await session.execute(
            text(
                "INSERT INTO calibre_account_bindings (calibre_user_id, native_user_id) "
                "VALUES ('calibre-reader', :n)"
            ),
            {"n": number},
        )
        await session.commit()
        book_id = await hosted(client, auth)
        assert set(policy.asked) == {f"native:{number}"}
        owners = (await session.scalars(text("SELECT user_id FROM hosted_books"))).all()
        assert owners == ["calibre-reader"]
        assert stored(folder) == {folder.entry("calibre-reader", UUID(book_id))}
        assert (await client.get(f"{BOOKS}/{book_id}/content", headers=auth)).content == EPUB


async def test_a_lapsed_subscription_blocks_new_books_only(
    client_factory, folder, app, session, monkeypatch
):
    from quinio_server.core.ai.monthly_policy import MonthlyPolicy

    active = {"value": True}

    async def allow_sync(self, account_id):
        return active["value"]

    async def allow_account(self, account_id):
        return None

    async def storage_bytes(self, account_id):
        return 10 * len(EPUB)

    monkeypatch.setattr(MonthlyPolicy, "allow_sync", allow_sync)
    monkeypatch.setattr(MonthlyPolicy, "allow_account", allow_account)
    monkeypatch.setattr(MonthlyPolicy, "storage_bytes", storage_bytes)
    monkeypatch.setenv("QUINIO_POLICY_URL", "https://policy.example.test")
    monkeypatch.setenv("QUINIO_POLICY_TOKEN", "synthetic-policy-credential" * 2)
    async with client_factory(
        auth_backend="native", skip_auth_overrides=True, books_dir=str(folder.root)
    ) as client:
        auth = await bearer(app)
        book_id = await hosted(client, auth)
        active["value"] = False
        lapsed = await create(client, auth, EPUB + b"\n", "hash-2")
        assert lapsed.status_code == 403
        assert lapsed.json() == {"detail": "hosting_subscription_required"}
        assert (await client.get(f"{BOOKS}/{book_id}/content", headers=auth)).content == EPUB
        assert (await client.delete(f"{BOOKS}/{book_id}", headers=auth)).status_code == 204


async def test_concurrent_creates_respect_the_allowance(service, app, folder, session):
    async with service(books_max_bytes_per_account=2 * len(EPUB) + 9) as client:
        auth = await bearer(app)
        answers = await asyncio.gather(
            *(create(client, auth, EPUB + bytes([n]), f"hash-{n}") for n in range(10))
        )
        codes = sorted(answer.status_code for answer in answers)
        assert codes == [201, 201] + [403] * 8
        assert (await caps(client, auth))["used_bytes"] == 2 * len(EPUB) + 2


async def test_the_upload_route_still_checks_the_login(service, app, folder, session):
    async with service() as client:
        number, auth = await signin(app, "revoked@example.test")
        book_id = (await create(client, auth)).json()["id"]
        await session.execute(
            text("UPDATE native_sessions SET revoked_at = now() WHERE user_id = :n"),
            {"n": number},
        )
        await session.commit()
        assert (await upload(client, auth, book_id)).status_code == 401

        number, auth = await signin(app, "closed@example.test")
        book_id = (await create(client, auth)).json()["id"]
        await session.execute(
            text("UPDATE native_users SET closed_at = now() WHERE id = :n"), {"n": number}
        )
        await session.commit()
        assert (await upload(client, auth, book_id)).status_code == 401
        assert stored(folder) == set()


async def test_library_delta_sync_sees_the_file_come_and_go(service, app, folder, session):
    async with service() as client:
        auth = await bearer(app)
        item = {"item": {"content_hash": "hash-1", "title": "Synthetic"}}
        assert (await client.put("/library/v1/items", headers=auth, json=item)).status_code == 200

        async def since(cursor: str) -> tuple[list[dict], str]:
            body = (
                await client.get("/library/v1/items", headers=auth, params={"since": cursor})
            ).json()
            return body["items"], body["server_time"]

        _, cursor = await since("2000-01-01T00:00:00+00:00")
        book_id = await hosted(client, auth)
        items, cursor = await since(cursor)
        assert [(i["content_hash"], i["hosted_book_id"]) for i in items] == [("hash-1", book_id)]
        await client.delete(f"{BOOKS}/{book_id}", headers=auth)
        items, _ = await since(cursor)
        assert [(i["content_hash"], i["hosted_book_id"]) for i in items] == [("hash-1", None)]


async def test_account_purge_deletes_the_files(service, app, folder, session, monkeypatch):
    token = "synthetic-account-service-token-00000000"
    monkeypatch.setenv("QUINIO_IDENTITY_SERVICE_TOKEN", token)
    async with service() as client:
        alice, alice_auth = await signin(app, "alice@example.test")
        _, bob_auth = await signin(app, "bob@example.test")
        await hosted(client, alice_auth)
        bobs = await hosted(client, bob_auth)
        internal = {"Authorization": f"Bearer {token}"}
        path = f"/internal/v1/accounts/native:{alice}"
        assert (await client.post(f"{path}/close", headers=internal)).status_code == 200
        assert (await client.post(f"{path}/purge", headers=internal)).status_code == 200
        owners = (await session.scalars(text("SELECT user_id FROM hosted_books"))).all()
        assert owners != [] and f"native:{alice}" not in owners
        assert not folder.account(f"native:{alice}").exists()
        assert (await client.get(f"{BOOKS}/{bobs}/content", headers=bob_auth)).content == EPUB


@pytest.mark.parametrize("where", ["same", "inside", "around"])
async def test_a_books_folder_overlapping_conversion_stays_off(
    client_factory, app, tmp_path, session, where
):
    convert_dir = tmp_path / "convert"
    books_dir = {
        "same": convert_dir,
        "inside": convert_dir / "books",
        "around": tmp_path,
    }[where]
    async with client_factory(
        auth_backend="native",
        skip_auth_overrides=True,
        convert_dir=str(convert_dir),
        books_dir=str(books_dir),
    ) as client:
        auth = await bearer(app)
        assert (await client.get("/books/v1/capabilities", headers=auth)).status_code == 404
    assert any("overlaps QUINIO_SERVER_CONVERT_DIR" in w for w in app.state.config_warnings)


async def library_stamp(app, content_hash: str):
    async with app.state.identity_factory() as session:
        return await session.scalar(
            text("SELECT updated_at FROM library_items WHERE content_hash = :h"),
            {"h": content_hash},
        )


async def test_the_library_row_moves_when_the_file_does(service, app, folder, session):
    async with service() as client:
        auth = await bearer(app)
        put = await client.put(
            "/library/v1/items",
            headers=auth,
            json={"item": {"content_hash": "hash-1", "title": "Synthetic"}},
        )
        assert put.status_code == 200, put.text
        before = await library_stamp(app, "hash-1")
        book_id = (await create(client, auth)).json()["id"]
        assert await library_stamp(app, "hash-1") == before
        await upload(client, auth, book_id)
        ready = await library_stamp(app, "hash-1")
        assert ready > before
        await client.delete(f"{BOOKS}/{book_id}", headers=auth)
        assert await library_stamp(app, "hash-1") > ready


async def shift(app, book_id: str, age: timedelta) -> None:
    async with app.state.identity_factory() as session, session.begin():
        await session.execute(
            text(
                "UPDATE hosted_books SET created_at = created_at - make_interval(secs => :s) "
                "WHERE id = :id"
            ),
            {"id": UUID(book_id), "s": age.total_seconds()},
        )


async def test_sweep_clears_stale_uploads_and_orphans(service, app, folder, session):
    async with service() as client:
        auth = await bearer(app)
        kept = await hosted(client, auth, EPUB, "hash-1")
        stale = (await create(client, auth, EPUB + b"\n", "hash-2")).json()["id"]
        fresh = (await create(client, auth, EPUB + b"\n\n", "hash-3")).json()["id"]
        await shift(app, stale, timedelta(hours=25))
        await shift(app, kept, timedelta(hours=25))
        orphan = folder.account("someone") / ("a" * 32)
        orphan.parent.mkdir()
        orphan.write_bytes(b"left behind")
        part = folder.incoming / f"{'b' * 32}.x.part"
        part.write_bytes(b"half")
        past = time.time() - books.UPLOAD_STALE_S - 1
        os.utime(part, (past, past))
        live = folder.incoming / f"{'c' * 32}.x.part"
        live.write_bytes(b"arriving")

        await sweep(app)

        ids = {b["id"] for b in (await client.get(BOOKS, headers=auth)).json()["books"]}
        assert ids == {kept, fresh}
        assert (await upload(client, auth, stale)).status_code == 404
        assert not orphan.exists()
        assert not part.exists()
        assert live.exists()
        assert (await client.get(f"{BOOKS}/{kept}/content", headers=auth)).content == EPUB


async def test_one_upload_per_book_at_a_time(service, app, folder, session):
    async with service() as client:
        auth = await bearer(app)
        book_id = (await create(client, auth)).json()["id"]
        started, release = asyncio.Event(), asyncio.Event()

        async def slow():
            yield EPUB[:100]
            started.set()
            await release.wait()
            yield EPUB[100:]

        first = asyncio.create_task(upload(client, auth, book_id, slow()))
        await asyncio.wait_for(started.wait(), 5)
        second = await upload(client, auth, book_id)
        assert second.status_code == 409
        assert second.json() == {"detail": "upload_in_progress"}
        release.set()
        assert (await first).status_code == 200
        assert list(folder.incoming.iterdir()) == []


def test_forget_account_removes_its_folder_only(folder):
    folder.prepare()
    for owner in ("native:1", "native:2"):
        folder.account(owner).mkdir()
        (folder.account(owner) / ("a" * 32)).write_bytes(b"x")
    folder.forget_account("native:1")
    folder.forget_account("native:1")
    assert not folder.account("native:1").exists()
    assert stored(folder) == {(folder.account("native:2").name, "a" * 32)}


async def test_hosted_listing_cursor_and_legacy_response(service, app, folder, session):
    async with service() as client:
        auth = await bearer(app)
        for number in range(5):
            assert (await create(client, auth, content_hash=f"book-{number}")).status_code == 201
        legacy = (await client.get(BOOKS, headers=auth)).json()
        assert set(legacy) == {"books"}
        seen = []
        cursor = None
        while True:
            params = {"limit": 2}
            if cursor:
                params["cursor"] = cursor
            page = await client.get(BOOKS, headers=auth, params=params)
            assert page.status_code == 200, page.text
            seen.extend(book["id"] for book in page.json()["books"])
            if cursor is None:
                assert (
                    await create(client, auth, content_hash="added-during-pagination")
                ).status_code == 201
            cursor = page.json()["next_cursor"]
            if cursor is None:
                break
        assert seen == [book["id"] for book in legacy["books"]]
        assert len(set(seen)) == 5
        assert len((await client.get(BOOKS, headers=auth)).json()["books"]) == 6
        invalid = await client.get(BOOKS, headers=auth, params={"limit": 2, "cursor": "bad"})
        assert invalid.status_code == 422


async def test_offline_reconcile_reports_and_removes_only_unowned_files(
    service, app, folder, session
):
    from scripts.reconcile_books import reconcile

    async with service() as client:
        auth = await bearer(app)
        owned = await hosted(client, auth, content_hash="owned")
        removed = await hosted(client, auth, content_hash="removed")
        owner = await session.scalar(
            text("SELECT user_id FROM hosted_books WHERE id=:id"), {"id": UUID(owned)}
        )
        await session.execute(text("DELETE FROM hosted_books WHERE id=:id"), {"id": UUID(removed)})
        await session.commit()
        report = await reconcile(folder.root, False)
        assert report["orphan_files"] == 1 and report["removed"] == 0
        assert folder.path(owner, UUID(removed)).exists()
        report = await reconcile(folder.root, True)
        assert report["removed"] == 1
        assert not folder.path(owner, UUID(removed)).exists()
        assert folder.path(owner, UUID(owned)).read_bytes() == EPUB


async def test_paged_hosted_books_show_only_the_owners_library_title(service, app, folder, session):
    from datetime import UTC, datetime

    from quinio_server.db.models import LibraryItem

    async with service() as client:
        auth = await bearer(app)
        book_id = await hosted(client, auth, content_hash="titled-book")
        owner = await session.scalar(
            text("SELECT user_id FROM hosted_books WHERE id=:id"), {"id": UUID(book_id)}
        )
        for account, title in (
            (owner, "This reader's book"),
            ("other-reader", "Private other title"),
        ):
            session.add(
                LibraryItem(
                    user_id=account,
                    content_hash="titled-book",
                    title=title,
                    authors=[],
                    subjects=[],
                    created_at=datetime.now(UTC),
                    updated_at=datetime.now(UTC),
                )
            )
        await session.commit()
        page = await client.get(BOOKS, headers=auth, params={"limit": 100})
        assert page.status_code == 200
        assert page.json()["books"][0]["title"] == "This reader's book"
        assert "Private other title" not in page.text
