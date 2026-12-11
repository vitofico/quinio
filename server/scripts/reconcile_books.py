#!/usr/bin/env python3
"""Report/remove orphan hosted blobs with public hosting disabled.

Stop writers first (or mount a snapshot for a dry run). The explicit root must
contain existing incoming/ and store/ directories. No directories are created.
Database URLs come from the normal server configuration, never the command line.
"""

import argparse
import asyncio
import json
from pathlib import Path

from quinio_server.core.books import Folder, orphan_batches
from quinio_server.db.session import make_engine, make_session_factory


async def reconcile(root: Path, apply: bool) -> dict:
    folder = Folder(root)
    if not folder.store.is_dir() or not folder.incoming.is_dir():
        raise ValueError("root must contain the existing hosted incoming/ and store/ directories")
    engine = make_engine()
    count = 0
    try:
        async for batch in orphan_batches(make_session_factory(engine), folder):
            count += len(batch)
            if apply:
                # Offline: don't remove active/stale part files as a side effect.
                for account, name in batch:
                    (folder.store / account / name).unlink(missing_ok=True)
    finally:
        await engine.dispose()
    return {"root": str(root), "orphan_files": count, "removed": count if apply else 0}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", required=True, type=Path)
    parser.add_argument("--apply", action="store_true")
    parser.add_argument(
        "--confirm-root", type=Path, help="repeat the absolute volume root to authorize deletion"
    )
    args = parser.parse_args()
    root = args.root.resolve(strict=True)
    if args.apply and (args.confirm_root is None or args.confirm_root != root):
        parser.error("--apply requires --confirm-root with the exact absolute volume path")
    print(json.dumps(asyncio.run(reconcile(root, args.apply)), sort_keys=True))


if __name__ == "__main__":
    main()
