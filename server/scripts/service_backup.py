#!/usr/bin/env python3
"""Capture/verify a quiesced database, hosted-file and separate key recovery set.

Stop every server and converter writer before capture. Keep them stopped until
verification finishes after restore. Key snapshots belong on separately protected
storage. No secret file contents or connection strings enter the manifest.
"""

import argparse
import json
import shutil
from datetime import UTC, datetime
from pathlib import Path

from scripts.pg_backup import backup as database_backup
from scripts.pg_backup import file_checksum, new_folder


def inventory(root: Path) -> dict:
    files = {}
    for path in sorted(root.rglob("*")):
        if path.is_symlink():
            raise ValueError("snapshot must not contain symbolic links")
        if path.is_file():
            files[path.relative_to(root).as_posix()] = {
                "bytes": path.stat().st_size,
                "sha256": file_checksum(path),
            }
    return files


def capture(database_url: str, books: Path, keys: Path, destination: Path, key_snapshot: Path):
    if not (books / "store").is_dir() or not (books / "incoming").is_dir():
        raise ValueError("select an existing hosted volume")
    # Reject aliases/nesting: copying into either source can recurse or mutate it.
    paths = [p.resolve() for p in (books, keys, destination, key_snapshot)]
    for index, first in enumerate(paths):
        for second in paths[index + 1 :]:
            if first == second or first.is_relative_to(second) or second.is_relative_to(first):
                raise ValueError("sources and snapshot destinations must be separate trees")
    if not inventory(keys):
        raise ValueError("key source is empty; select the persisted catalog-key directory")
    inventory(books)  # Reject symlinks before copytree could follow them.
    key_snapshot.parent.mkdir(parents=True, exist_ok=True)
    with new_folder(destination) as folder, new_folder(key_snapshot) as key_folder:
        database_backup(database_url, folder / "database")
        shutil.copytree(books, folder / "books")
        shutil.copytree(keys, key_folder, dirs_exist_ok=True)
        key_folder.chmod(0o700)
        manifest = {
            "version": 1,
            "created_at": datetime.now(UTC).isoformat(),
            "requires_quiesced_writers": True,
            "database": inventory(folder / "database"),
            "books": inventory(folder / "books"),
            "keys": inventory(key_folder),
        }
        manifest_path = folder / "recovery.json"
        manifest_path.write_text(json.dumps(manifest, indent=2) + "\n")
        manifest_path.chmod(0o600)


def verify(source: Path, books: Path, keys: Path):
    if not (books / "store").is_dir() or not (books / "incoming").is_dir() or not keys.is_dir():
        raise ValueError("restore the matching hosted and key volumes before verification")
    manifest = json.loads((source / "recovery.json").read_text())
    if manifest.get("version") != 1:
        raise ValueError("unknown recovery manifest version")
    for label, root in (("database", source / "database"), ("books", books), ("keys", keys)):
        if inventory(root) != manifest[label]:
            raise ValueError(f"{label} snapshot does not match recovery set")
    return {
        "snapshot_integrity": "verified",
        "live_restore_verified": False,
        "hosted_files": len(manifest["books"]),
    }


def main():
    from quinio_server.config import get_settings

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["capture", "verify"])
    parser.add_argument("--snapshot", required=True, type=Path)
    parser.add_argument("--books-root", required=True, type=Path)
    parser.add_argument("--keys-root", required=True, type=Path)
    parser.add_argument("--key-snapshot", type=Path)
    parser.add_argument("--confirm-writers-stopped", action="store_true", required=True)
    args = parser.parse_args()
    if args.mode == "capture":
        if args.key_snapshot is None:
            parser.error("capture requires a separately protected --key-snapshot destination")
        capture(
            get_settings().database_url,
            args.books_root,
            args.keys_root,
            args.snapshot,
            args.key_snapshot,
        )
        print(json.dumps({"captured": True}))
    else:
        print(json.dumps(verify(args.snapshot, args.books_root, args.keys_root)))


if __name__ == "__main__":
    main()
