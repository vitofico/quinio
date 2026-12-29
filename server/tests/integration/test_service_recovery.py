"""Disposable full-set recovery drill; no external catalogs or real credentials.

Uses the existing session-scoped PostgreSQL testcontainer, but creates separate
source/target databases. pg_dump/restore execute inside that same container so
client/server majors match without installing PostgreSQL tools on the host.
"""

import asyncio
import base64
import hashlib
import io
import json
import shutil
import zipfile
from datetime import UTC, datetime
from pathlib import Path
from types import SimpleNamespace
from uuid import uuid4

import httpx
import pytest
from alembic.config import Config
from fastapi import FastAPI
from sqlalchemy import select, text
from sqlalchemy.engine import make_url
from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine

from quinio_server.api import account_lifecycle, books, catalogs
from quinio_server.config import Settings
from quinio_server.core.auth import current_auth_user, current_user_id
from quinio_server.core.auth_backend import AuthUser
from quinio_server.core.books import Folder, sweep
from quinio_server.core.catalog_secrets import CatalogSecrets, load_catalog_secrets
from quinio_server.db.models import AccountCatalog, HostedBook, NativeSession, NativeUser
from quinio_server.db.session import get_session
from scripts import pg_backup, service_backup
from scripts.migrate import run_migrations


@pytest.fixture
async def recovery_databases(postgres_url):
    url = make_url(postgres_url)
    names = [f"recovery_drill_{uuid4().hex}" for _ in range(2)]
    admin = create_async_engine(url, isolation_level="AUTOCOMMIT")
    created = []
    try:
        async with admin.connect() as connection:
            for name in names:
                await connection.execute(text(f"CREATE DATABASE {name}"))
                created.append(name)
        source, target = [
            url.set(database=name).render_as_string(hide_password=False) for name in names
        ]
        config = Config("alembic.ini")
        config.set_main_option("sqlalchemy.url", source)
        await asyncio.to_thread(run_migrations, config, progress_enabled=True, ai_enabled=True)
        yield source, target
    finally:
        try:
            async with admin.connect() as connection:
                for name in reversed(created):
                    await connection.execute(text(f"DROP DATABASE {name}"))
        finally:
            await admin.dispose()


@pytest.fixture
def recovery_tools(postgres_container, monkeypatch, tmp_path):
    container = postgres_container.get_wrapped_container()
    snapshot = tmp_path / "snapshot"
    container_archive = f"/tmp/quire-recovery-{uuid4().hex}.dump"

    def invoke(arguments, env):
        # A backup is written under a temporary name until it is complete.
        archive = next((Path(arg) for arg in arguments if arg.endswith("core.dump")), None)
        command = [container_archive if arg == str(archive) else arg for arg in arguments]
        result = container.exec_run(
            command,
            environment={
                "PGHOST": "127.0.0.1",
                "PGPORT": "5432",
                "PGUSER": env["PGUSER"],
                "PGPASSWORD": env["PGPASSWORD"],
                "PGDATABASE": env["PGDATABASE"],
            },
        )
        if result.exit_code:
            # Never include environment, credentials, dump bytes or fixture plaintext in errors.
            raise ValueError(f"{arguments[0]} failed in disposable recovery test")
        if command[0] == "pg_dump" and archive is not None:
            copied = container.exec_run(["cat", container_archive])
            assert copied.exit_code == 0
            archive.write_bytes(copied.output)
        return result.output

    monkeypatch.setattr(pg_backup, "command", invoke)
    yield snapshot
    container.exec_run(["rm", "-f", container_archive])


def fixture_epub():
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        archive.writestr("mimetype", "application/epub+zip")
        archive.writestr(
            "META-INF/container.xml",
            '<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
            '<rootfiles><rootfile full-path="book.opf"/></rootfiles></container>',
        )
        archive.writestr(
            "book.opf",
            '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">'
            '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
            '<dc:identifier id="id">recovery-fixture</dc:identifier>'
            "<dc:title>Recovery fixture</dc:title><dc:language>en</dc:language></metadata>"
            '<manifest><item id="chapter" href="chapter.xhtml" '
            'media-type="application/xhtml+xml"/></manifest>'
            '<spine><itemref idref="chapter"/></spine></package>',
        )
        archive.writestr(
            "chapter.xhtml",
            '<html xmlns="http://www.w3.org/1999/xhtml"><body>'
            "<p>Recovered fixture passage.</p></body></html>",
        )
    return buffer.getvalue()


def drill_app(factory, folder, account):
    app = FastAPI()
    app.state.identity_factory = factory
    app.state.identity_settings = SimpleNamespace(service_token="synthetic-recovery-service")
    app.state.books_folder = folder
    app.include_router(account_lifecycle.router)
    app.include_router(books.router, prefix="/books/v1")
    app.include_router(catalogs.router, prefix="/catalogs/v1")
    app.dependency_overrides[current_user_id] = lambda: account
    app.dependency_overrides[current_auth_user] = lambda: AuthUser(
        user_id=account, backend="native"
    )

    async def session():
        async with factory() as value:
            yield value

    app.dependency_overrides[get_session] = session
    return app


async def test_quiesced_set_restores_books_catalog_and_honors_recent_account_purge(
    recovery_databases,
    recovery_tools,
    tmp_path,
):
    source_url, target_url = recovery_databases
    snapshot = recovery_tools
    live_books = Folder(tmp_path / "source-books")
    live_books.prepare()
    live_keys = tmp_path / "source-keys"
    live_keys.mkdir()
    # Deliberately generated fixture bytes only; no configured or personal key is loaded.
    key = bytes(range(32))
    key_file = live_keys / "catalog-keys.json"
    key_file.write_text(json.dumps({"drill": base64.b64encode(key).decode()}))
    key_file.chmod(0o600)
    cipher = CatalogSecrets({"drill": key})
    catalog_id, book_id, removed_book_id = uuid4(), uuid4(), uuid4()
    epub = fixture_epub()
    stamp = datetime.now(UTC)
    source = create_async_engine(source_url)
    target = create_async_engine(target_url)
    try:
        source_factory = async_sessionmaker(source, expire_on_commit=False)
        async with source_factory() as session, session.begin():
            active = NativeUser(
                email="recovery-active@example.invalid",
                password_hash="inert-fixture",  # pragma: allowlist secret
            )
            removed = NativeUser(
                email="recovery-removed@example.invalid",
                password_hash="inert-fixture",  # pragma: allowlist secret
                closed_at=stamp,
            )
            session.add_all([active, removed])
            await session.flush()
            owner, removed_owner = f"native:{active.id}", f"native:{removed.id}"
            for account, identifier in ((owner, book_id), (removed_owner, removed_book_id)):
                session.add(
                    HostedBook(
                        id=identifier,
                        user_id=account,
                        content_hash=identifier.hex,
                        bytes=len(epub),
                        sha256=hashlib.sha256(epub).hexdigest(),
                        state="ready",
                        created_at=stamp,
                        updated_at=stamp,
                    )
                )
                live_books.account(account).mkdir()
                live_books.path(account, identifier).write_bytes(epub)
            fixture_login = {
                "url": "https://catalog.example.invalid/opds",
                "username": "fixture-reader",
                "password": "synthetic-not-a-real-password",  # pragma: allowlist secret
            }  # pragma: allowlist secret
            session.add(
                AccountCatalog(
                    user_id=owner,
                    id=catalog_id,
                    name="Recovery catalog",
                    kind="opds",
                    host="https://catalog.example.invalid",
                    secret=cipher.encrypt(owner, catalog_id, fixture_login),
                    position=0,
                )
            )
            session.add(
                NativeSession(
                    token_hash="inert-recovery-session",
                    user_id=active.id,
                    expires_at=datetime(2000, 1, 1, tzinfo=UTC),
                    revoked_at=stamp,
                )
            )

        source_app = drill_app(source_factory, live_books, owner)
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=source_app), base_url="http://drill"
        ) as client:
            purge = await client.post(
                f"/internal/v1/accounts/{removed_owner}/purge",
                headers={"Authorization": "Bearer synthetic-recovery-service"},
            )
            assert purge.status_code == 200
            assert purge.json()["closed_identity_tombstone"] is True
        assert not live_books.path(removed_owner, removed_book_id).exists()

        # All fixture mutations are committed and there are no background jobs or writers.
        saved_keys = tmp_path / "separate-key-snapshot"
        await asyncio.to_thread(
            service_backup.capture, source_url, live_books.root, live_keys, snapshot, saved_keys
        )
        shutil.rmtree(live_books.root)
        shutil.rmtree(live_keys)
        restored_books = tmp_path / "restored-books"
        restored_keys = tmp_path / "restored-keys"
        shutil.copytree(snapshot / "books", restored_books)
        shutil.copytree(saved_keys, restored_keys)
        assert (
            service_backup.verify(snapshot, restored_books, restored_keys)["snapshot_integrity"]
            == "verified"
        )
        await asyncio.to_thread(pg_backup.restore, target_url, snapshot / "database")

        settings = Settings(
            _env_file=None,
            catalog_keys=None,
            catalog_key_file=str(restored_keys / "catalog-keys.json"),
        )
        restored_cipher, origin = load_catalog_secrets(settings)
        assert restored_cipher is not None and origin == "file"
        target_factory = async_sessionmaker(target, expire_on_commit=False)
        restored_folder = Folder(restored_books)
        target_app = drill_app(target_factory, restored_folder, owner)
        target_app.state.catalog_secrets = restored_cipher
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=target_app), base_url="http://drill"
        ) as client:
            book = await client.get(f"/books/v1/books/{book_id}/content")
            assert book.status_code == 200 and book.content == epub
            assert book.headers["etag"] == f'"{hashlib.sha256(epub).hexdigest()}"'
            with zipfile.ZipFile(io.BytesIO(book.content)) as archive:
                assert b"Recovered fixture passage." in archive.read("chapter.xhtml")
            catalog = await client.get(
                f"/catalogs/v1/catalogs/{catalog_id}/secret",
                headers={"Authorization": "Bearer synthetic-reader"},
            )
            assert catalog.status_code == 200 and catalog.json() == fixture_login
            assert (
                await client.get(f"/books/v1/books/{removed_book_id}/content")
            ).status_code == 404
        async with target_factory() as session:
            tombstone = await session.get(NativeUser, removed.id)
            assert (
                tombstone is not None
                and tombstone.closed_at is not None
                and tombstone.purged_at is not None
            )
            assert (
                await session.scalar(
                    select(HostedBook.id).where(HostedBook.user_id == removed_owner)
                )
                is None
            )
            assert await session.scalar(select(NativeSession.token_hash)) is None
        # Only after successful restore checks may cleanup resume; it preserves the recovered book.
        await sweep(target_factory, restored_folder)
        assert restored_folder.path(owner, book_id).read_bytes() == epub
        assert not restored_folder.account(removed_owner).exists()
    finally:
        await source.dispose()
        await target.dispose()
