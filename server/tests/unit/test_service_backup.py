import json

import pytest

from scripts import service_backup


@pytest.fixture
def recovery_set(tmp_path, monkeypatch):
    books, keys = tmp_path / "books", tmp_path / "keys"
    (books / "incoming").mkdir(parents=True)
    (books / "store" / "account").mkdir(parents=True)
    (books / "store" / "account" / "book").write_bytes(b"epub")
    keys.mkdir()
    (keys / "catalog.key").write_bytes(b"fixture-key-material")

    def backup(_url, destination):
        destination.mkdir()
        (destination / "core.dump").write_bytes(b"fixture-database")
        (destination / "manifest.json").write_text("{}")

    monkeypatch.setattr(service_backup, "database_backup", backup)
    snapshot, saved_keys = tmp_path / "snapshot", tmp_path / "saved-keys"
    service_backup.capture("fixture", books, keys, snapshot, saved_keys)
    return snapshot, snapshot / "books", saved_keys


def test_verifies_complete_recovery_set_without_storing_key_contents(recovery_set):
    snapshot, books, keys = recovery_set
    assert service_backup.verify(snapshot, books, keys) == {
        "snapshot_integrity": "verified",
        "live_restore_verified": False,
        "hosted_files": 1,
    }
    manifest = (snapshot / "recovery.json").read_text()
    assert "fixture-key-material" not in manifest
    assert json.loads(manifest)["requires_quiesced_writers"] is True


@pytest.mark.parametrize("part", ["books", "keys", "database"])
def test_rejects_mismatched_component(recovery_set, part):
    snapshot, books, keys = recovery_set
    root = {"books": books, "keys": keys, "database": snapshot / "database"}[part]
    next(path for path in root.rglob("*") if path.is_file()).write_bytes(b"changed")
    with pytest.raises(ValueError, match=part):
        service_backup.verify(snapshot, books, keys)


def test_rejects_extra_resurrected_blob(recovery_set):
    snapshot, books, keys = recovery_set
    (books / "store" / "account" / "deleted-book").write_bytes(b"old")
    with pytest.raises(ValueError, match="books"):
        service_backup.verify(snapshot, books, keys)


def test_does_not_follow_links_during_capture(tmp_path):
    root = tmp_path / "data"
    root.mkdir()
    (root / "link").symlink_to(tmp_path)
    with pytest.raises(ValueError, match="symbolic"):
        service_backup.inventory(root)


def test_a_failed_capture_leaves_nothing_and_can_be_run_again(tmp_path, monkeypatch):
    books, keys = tmp_path / "books", tmp_path / "keys"
    for folder in (books / "incoming", books / "store", keys):
        folder.mkdir(parents=True)
    (keys / "catalog.key").write_bytes(b"fixture-key-material")
    before = set(tmp_path.iterdir())
    failing = True

    def backup(_url, destination):
        destination.mkdir()
        if failing:
            raise ValueError("pg_dump failed")

    monkeypatch.setattr(service_backup, "database_backup", backup)
    capture = books, keys, tmp_path / "snapshot", tmp_path / "saved-keys"
    with pytest.raises(ValueError, match="pg_dump failed"):
        service_backup.capture("fixture", *capture)
    assert set(tmp_path.iterdir()) == before
    failing = False
    service_backup.capture("fixture", *capture)
    assert (tmp_path / "saved-keys" / "catalog.key").stat().st_size
    assert (tmp_path / "saved-keys").stat().st_mode & 0o777 == 0o700
    assert (tmp_path / "snapshot").stat().st_mode & 0o777 == 0o700
