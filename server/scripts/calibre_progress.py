#!/usr/bin/env python3
"""Preview/export Quinio progress against a read-only Calibre library.

Input is the JSON response from GET /sync/v1/progress (items array). Match only
version-1 byte identities of local EPUBs, never titles or metadata IDs. This
utility does not modify Calibre, custom columns or book files. Import the CSV
through your chosen Calibre metadata CSV importer after reviewing the preview.
"""

import argparse
import csv
import hashlib
import json
import math
import sqlite3
from collections import Counter, defaultdict
from pathlib import Path


def content_hash(path: Path) -> str:
    size = path.stat().st_size
    step = max(1, size // 1024)
    digest = hashlib.md5(usedforsecurity=False)
    with path.open("rb") as stream:
        for index in range(1024):
            offset = index * step
            if offset >= size:
                break
            stream.seek(offset)
            digest.update(stream.read(64))
    return digest.hexdigest()


def preview(library: Path, progress: dict) -> dict:
    library = library.resolve(strict=True)
    matches = defaultdict(list)
    unreadable = 0
    database = library / "metadata.db"
    wal = library / "metadata.db-wal"
    if wal.exists() and wal.stat().st_size:
        raise ValueError("Close Calibre and checkpoint its database before export")
    with sqlite3.connect(database.as_uri() + "?mode=ro&immutable=1", uri=True) as db:
        for key, folder, name in db.execute(
            "SELECT books.id, books.path, data.name FROM books JOIN data ON data.book=books.id "
            "WHERE upper(data.format)='EPUB' ORDER BY books.id"
        ):
            path = (library / folder / (name + ".epub")).resolve()
            if not path.is_relative_to(library):
                unreadable += 1
                continue
            try:
                matches[content_hash(path)].append(key)
            except OSError:
                unreadable += 1
    rows, unresolved = [], []
    items = progress["items"]
    counts = Counter(item["document"]["content_hash"] for item in items)
    duplicate_hashes = {digest for digest, count in counts.items() if count > 1}
    for item in items:
        identity = item["document"]
        digest = identity["content_hash"]
        candidates = matches.get(digest, [])
        if identity.get("identity_hash_version", 1) != 1:
            reason = "unsupported_identity_version"
        elif digest in duplicate_hashes or len(candidates) > 1:
            reason = "ambiguous_identity"
        elif not candidates:
            reason = "edition_not_present"
        else:
            percent = float(item["percent"])
            if not math.isfinite(percent) or not 0 <= percent <= 1:
                raise ValueError("progress percent must be finite and between 0 and 1")
            state = (
                "finished"
                if item.get("finished_at")
                else ("abandoned" if item.get("abandoned_at") else "reading")
            )
            rows.append(
                {
                    "calibre_id": candidates[0],
                    "quinio_percent": round(percent * 100, 4),
                    "quinio_status": state,
                    "quinio_updated_at": item["client_updated_at"],
                }
            )
            continue
        unresolved.append({"content_hash": digest, "reason": reason})
    return {
        "version": 1,
        "rows": sorted(rows, key=lambda row: row["calibre_id"]),
        "unresolved": unresolved,
        "unreadable_epubs": unreadable,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--library", type=Path, required=True)
    parser.add_argument("--progress", type=Path, required=True)
    parser.add_argument("--export", type=Path, help="write an importable CSV after preview")
    args = parser.parse_args()
    result = preview(args.library, json.loads(args.progress.read_text()))
    if args.export:
        with args.export.open("x", newline="") as stream:
            writer = csv.DictWriter(
                stream,
                fieldnames=["calibre_id", "quinio_percent", "quinio_status", "quinio_updated_at"],
            )
            writer.writeheader()
            writer.writerows(result["rows"])
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
