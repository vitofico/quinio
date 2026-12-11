#!/usr/bin/env python3
"""Read-only full-entity versus projected affinity-query profile on a fixture DB.

Use the normal configured database URL and an explicit fixture --user-id. This
never seeds or changes data. Run after populating a large disposable account.
Results include fetch wall time and Python allocations, not PostgreSQL memory.
"""

import argparse
import asyncio
import gc
import json
import statistics
import time
import tracemalloc

from quinio_server.api.library import affinity_projection
from quinio_server.db.models import LibraryItem, Progress
from quinio_server.db.session import make_engine, make_session_factory


async def profile(user_id: str, repetitions: int) -> dict:
    engine = make_engine()
    factory = make_session_factory(engine)
    results = {}
    try:
        projected = affinity_projection(user_id)
        for name, statement in (
            ("entities", projected.with_only_columns(LibraryItem, Progress)),
            ("projection", projected),
        ):
            measurements = []
            for _ in range(repetitions):
                gc.collect()
                tracemalloc.start()
                started = time.perf_counter()
                async with factory() as session:
                    rows = (await session.execute(statement)).all()
                    elapsed = time.perf_counter() - started
                    _, peak = tracemalloc.get_traced_memory()
                    measurements.append(
                        {
                            "rows": len(rows),
                            "seconds": elapsed,
                            "peak_python_bytes": peak,
                            "orm_entities": len(session.identity_map),
                        }
                    )
                tracemalloc.stop()
                del rows
            results[name] = {
                "samples": measurements,
                "median_seconds": statistics.median(m["seconds"] for m in measurements),
                "median_peak_python_bytes": statistics.median(
                    m["peak_python_bytes"] for m in measurements
                ),
            }
    finally:
        tracemalloc.stop()
        await engine.dispose()
    return {"scope": "read-only fixture account; fetch only", "results": results}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--user-id", required=True)
    parser.add_argument("--repetitions", type=int, default=5)
    args = parser.parse_args()
    if not 1 <= args.repetitions <= 100:
        parser.error("repetitions must be between 1 and 100")
    print(json.dumps(asyncio.run(profile(args.user_id, args.repetitions)), indent=2))


if __name__ == "__main__":
    main()
