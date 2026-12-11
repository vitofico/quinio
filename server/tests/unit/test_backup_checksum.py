import hashlib
from pathlib import Path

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
