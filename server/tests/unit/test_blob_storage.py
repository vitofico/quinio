from uuid import uuid4

import pytest

from quinio_server.core import storage
from quinio_server.core.books import Folder


def test_publish_syncs_data_and_names_before_success(tmp_path, monkeypatch):
    incoming = tmp_path / "incoming"
    incoming.mkdir()
    part = incoming / "part"
    part.write_bytes(b"complete")
    destination = tmp_path / "store" / "account" / "book"
    (tmp_path / "store").mkdir()
    synced = []
    real_sync = storage.sync_path

    def sync(path):
        synced.append(path)
        real_sync(path)

    monkeypatch.setattr(storage, "sync_path", sync)
    storage.publish(part, destination)
    assert destination.read_bytes() == b"complete"
    assert synced == [part, destination.parent.parent, destination.parent, incoming]


def test_sync_failure_does_not_publish(tmp_path, monkeypatch):
    part = tmp_path / "part"
    part.write_bytes(b"complete")

    def fail(_):
        raise OSError("sync failed")

    monkeypatch.setattr(storage, "sync_path", fail)
    with pytest.raises(OSError, match="sync failed"):
        storage.publish(part, tmp_path / "store" / "book")
    assert part.read_bytes() == b"complete"
    assert not (tmp_path / "store" / "book").exists()


def test_inventory_batches_are_bounded_and_do_not_follow_links(tmp_path):
    folder = Folder(tmp_path / "books")
    folder.prepare()
    owner = folder.account("reader")
    owner.mkdir()
    expected = set()
    for _ in range(10):
        name = uuid4().hex
        (owner / name).write_bytes(b"book")
        expected.add((owner.name, name))
    (folder.store / "link").symlink_to(tmp_path, target_is_directory=True)
    batches = list(folder.batches(3))
    assert [len(batch) for batch in batches] == [3, 3, 3, 1]
    assert {item for batch in batches for item in batch} == expected
