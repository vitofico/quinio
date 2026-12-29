import hashlib
from pathlib import Path
from types import SimpleNamespace

import pytest

from scripts import pg_backup
from scripts.pg_backup import file_checksum


def test_streaming_checksum_matches_old_manifests(tmp_path, monkeypatch):
    block = bytes(range(256)) * 2048
    expected = hashlib.sha256()
    archive = tmp_path / "core.dump"
    with archive.open("wb") as stream:
        for _ in range(10):
            stream.write(block)
            expected.update(block)

    def no_whole_file_read(*args):
        raise AssertionError("backup verification must stream the dump")

    monkeypatch.setattr(Path, "read_bytes", no_whole_file_read)
    assert file_checksum(archive) == expected.hexdigest()
    with archive.open("ab") as stream:
        stream.write(b"damage")
    assert file_checksum(archive) != expected.hexdigest()


URL = "postgresql://reader:synthetic-secret@db.example/quinio"  # pragma: allowlist secret


@pytest.fixture
def tools(tmp_path, monkeypatch):
    """Stand-ins for the PostgreSQL tools: 'set' says what each one does."""
    folder = tmp_path / "bin"
    folder.mkdir()
    monkeypatch.setenv("PATH", f"{folder}:/usr/bin:/bin")
    monkeypatch.setattr(
        "quinio_server.config.get_settings", lambda: SimpleNamespace(database_url=URL)
    )

    def put(name, script):
        (folder / name).write_text("#!/bin/sh\n" + script)
        (folder / name).chmod(0o755)

    version = 'case "$1" in --version) echo "tool (PostgreSQL) 16.4"; exit;; esac\n'
    put("psql", "echo 160004")
    put("pg_restore", version)
    put("pg_dump", version + 'for a in "$@"; do f="$a"; done; echo dump > "$f"')
    return put, version


def _run(monkeypatch, *arguments):
    monkeypatch.setattr("sys.argv", ["pg_backup.py", *map(str, arguments)])
    pg_backup.main()


def test_a_backup_names_the_versions_that_differ(tools, tmp_path, monkeypatch):
    put, _ = tools
    put("psql", "echo 170002")
    with pytest.raises(SystemExit, match="PostgreSQL 17 but pg_dump is version 16"):
        _run(monkeypatch, "backup", tmp_path / "set-1")


def test_a_failed_backup_says_why_and_can_be_run_again(tools, tmp_path, monkeypatch):
    put, version = tools
    good = (tmp_path / "bin" / "pg_dump").read_text()
    put(
        "pg_dump",
        version + "echo \"pg_dump: error: no entry for $PGPASSWORD\" >&2; echo ' hint' >&2; exit 1",
    )
    with pytest.raises(SystemExit) as failed:
        _run(monkeypatch, "backup", tmp_path / "set-1")
    assert "pg_dump: error: no entry for ***." in str(failed.value)
    assert "synthetic-secret" not in str(failed.value)
    assert [p.name for p in tmp_path.iterdir()] == ["bin"]

    (tmp_path / "bin" / "pg_dump").write_text(good)
    _run(monkeypatch, "backup", tmp_path / "set-1")
    assert {p.name for p in (tmp_path / "set-1").iterdir()} == {"core.dump", "manifest.json"}
    with pytest.raises(SystemExit, match="already exists"):
        _run(monkeypatch, "backup", tmp_path / "set-1")
