#!/usr/bin/env python3
"""Sample conversion process-tree RSS/count and retain normal quality reports.

Run with the converter's Python: scripts/benchmark.py corpus/corpus.example.toml
--out /tmp/benchmark. RSS is sampled, not an allocator or cgroup peak, and summed
RSS can count shared pages more than once. This does not impose worker limits.
"""

import argparse
import json
import os
import platform
import subprocess
import sys
import time
import tomllib
from pathlib import Path


def tree_usage(root: int) -> tuple[int, int]:
    snapshot = subprocess.run(
        ["ps", "-axo", "pid=,ppid=,rss="], capture_output=True, text=True, check=True
    )
    rows = [tuple(map(int, row.split())) for row in snapshot.stdout.splitlines()]
    found = {root}
    while True:
        children = {pid for pid, parent, _ in rows if parent in found}
        if children <= found:
            break
        found |= children
    return sum(rss * 1024 for pid, _, rss in rows if pid in found), len(found)


def benchmark(corpus: Path, out: Path) -> dict:
    tree_usage(os.getpid())  # Fail before spawning any tools if process sampling is unavailable.
    config = tomllib.loads(corpus.read_text())
    out.mkdir(parents=True, exist_ok=True)
    results = []
    for book in config["book"]:
        if book.get("split") == "holdout":
            continue
        # Numbered work directories avoid trusting corpus IDs as paths.
        work = out / str(len(results))
        work.mkdir()
        report = work / "report.json"
        command = [
            sys.executable,
            "-m",
            "quire_convert.cli",
            "convert",
            str((corpus.parent / book["path"]).resolve()),
            "--out",
            str(work / "book.epub"),
            "--report",
            str(report),
            "--job-root",
            str(work / "jobs"),
            "--allow-review",
        ]
        started = time.monotonic()
        peak_rss = peak_processes = 0
        with (work / "convert.log").open("wb") as log:
            proc = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT)
            while proc.poll() is None:
                rss, processes = tree_usage(proc.pid)
                peak_rss, peak_processes = max(peak_rss, rss), max(peak_processes, processes)
                time.sleep(0.1)
        data = json.loads(report.read_text()) if report.exists() else {}
        results.append(
            {
                "id": book["id"],
                "strata": book.get("strata", []),
                "exit_code": proc.returncode,
                "seconds": round(time.monotonic() - started, 3),
                "sampled_peak_tree_rss_bytes": peak_rss,
                "sampled_peak_processes": peak_processes,
                "outcome": data.get("outcome"),
                "issue_counts": data.get("issue_counts"),
                "coverage": data.get("coverage"),
                "stage_seconds": data.get("stage_seconds"),
            }
        )
        result = {
            "platform": platform.platform(),
            "python": sys.version,
            "sample_interval_s": 0.1,
            "worker_limits_enforced": False,
            "results": results,
        }
        (out / "benchmark.json").write_text(json.dumps(result, indent=2) + "\n")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("corpus", type=Path)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    result = benchmark(args.corpus.resolve(), args.out.resolve())
    print(json.dumps({"books": len(result["results"]), "report": str(args.out / "benchmark.json")}))


if __name__ == "__main__":
    main()
