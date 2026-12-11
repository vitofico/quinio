#!/usr/bin/env python3
"""Bounded AI-process experiment: fake provider, synthetic ledger, no network/DB.

The production generate, provider-call, daily admission and refund methods run
unchanged. Identity lookup, cache persistence and audit storage are substituted.
This measures process-local coalescing/control flow, NOT PostgreSQL correctness.
"""

from __future__ import annotations

import argparse
import asyncio
import fcntl
import json
import logging
import subprocess
import sys
import tempfile
import time
from contextlib import contextmanager
from datetime import UTC, datetime
from pathlib import Path
from types import SimpleNamespace
from typing import Any

from sqlalchemy.exc import IntegrityError
from sqlalchemy.sql import Select, Update
from sqlalchemy.sql.elements import TextClause

from quinio_server.api.ai_schemas import DocumentIdentity, MetadataBundle
from quinio_server.core.ai.service import InsightOrchestrator
from quinio_server.db.models import AIUsageDaily, BookInsight

TIMEOUT = 15


class Ledger:
    def __init__(self, root: Path):
        self.root = root
        self.path = root / "ledger.json"

    @contextmanager
    def transaction(self):
        with self.path.open("r+") as stream:
            fcntl.flock(stream, fcntl.LOCK_EX)
            state = json.load(stream)
            yield state
            stream.seek(0)
            json.dump(state, stream)
            stream.truncate()
            stream.flush()

    def snapshot(self):
        with self.transaction() as state:
            return dict(state)

    def entered(self):
        with self.transaction() as state:
            state["provider_calls"] += 1

    def begin(self):
        stream = self.path.open("r+")
        fcntl.flock(stream, fcntl.LOCK_EX)
        return stream, json.load(stream)


class SyntheticSession:
    """Only the SQL shapes used by real daily admission/refund are supported."""

    def __init__(self, ledger: Ledger):
        self.ledger = ledger
        self.stream = None
        self.state = None
        self.usage = None
        self.insight = None

    async def begin(self):
        if self.stream is None:
            self.stream, self.state = await asyncio.to_thread(self.ledger.begin)

    async def execute(self, statement, params=None):
        if isinstance(statement, TextClause):
            assert "pg_advisory_xact_lock" in str(statement)
            await self.begin()
            return None
        if isinstance(statement, Select):
            assert statement.column_descriptions[0]["entity"] is AIUsageDaily
            assert self.state is not None
            self.usage = AIUsageDaily(
                user_id="synthetic-reader",
                day=datetime.now(UTC).date(),
                count=self.state["daily_count"],
                regen_count=0,
            )
            return SimpleNamespace(scalar_one_or_none=lambda: self.usage)
        if isinstance(statement, Update):
            assert statement.table.name == "ai_usage_daily" and self.state is not None
            # The production refund uses greatest(count - 1, 0). Only normal
            # generation is exercised; regen and monthly windows are excluded.
            self.state["daily_count"] = max(0, self.state["daily_count"] - 1)
            return None
        raise AssertionError(f"Unsupported synthetic statement: {type(statement).__name__}")

    def add(self, row):
        assert isinstance(row, AIUsageDaily | BookInsight)
        if isinstance(row, AIUsageDaily):
            self.usage = row
        else:
            self.insight = row

    async def flush(self):
        if self.insight is not None:
            await self.begin()
            assert self.state is not None
            if self.state["cache"] is not None:
                raise IntegrityError("synthetic live-cache unique constraint", {}, ValueError())
            self.insight.id = 1
            self.insight.generated_at = datetime.now(UTC)

    async def commit(self):
        if self.stream is None:
            return
        assert self.state is not None
        if self.usage is not None:
            self.state["daily_count"] = self.usage.count
        if self.insight is not None:
            row = self.insight
            self.state["cache"] = {
                "id": row.id,
                "metadata_id": row.metadata_id,
                "content_hash": row.content_hash,
                "identity_hash_version": row.identity_hash_version,
                "model_id": row.model_id,
                "prompt_version": row.prompt_version,
                "tone": row.tone,
                "language": row.language,
                "payload": row.payload,
                "sources": row.sources,
                "generated_at": row.generated_at.isoformat(),
            }
        self.stream.seek(0)
        json.dump(self.state, self.stream)
        self.stream.truncate()
        self.stream.flush()
        self.close()

    async def refresh(self, row):
        pass

    def close(self):
        if self.stream is not None:
            self.stream.close()
        self.stream = self.state = self.usage = self.insight = None


class SyntheticIdentity(DocumentIdentity):
    def alias_dict(self):
        return {}  # One canonical synthetic key; aliases are outside this measurement.


class FakeProvider:
    def __init__(self, ledger: Ledger, fail: bool):
        self.ledger, self.fail = ledger, fail

    async def chat_structured(self, *, schema, **kwargs):
        await asyncio.to_thread(self.ledger.entered)
        deadline = time.monotonic() + TIMEOUT
        while not (self.ledger.root / "release").exists():
            if time.monotonic() > deadline:
                raise TimeoutError("synthetic provider barrier")
            await asyncio.sleep(0.01)
        if self.fail:
            raise RuntimeError("synthetic provider failure")
        return schema.model_validate({"intro": "Synthetic fixture", "confidence": "low"})


class ProbeOrchestrator(InsightOrchestrator):
    async def _resolve_canonical(self, session, ident, **kwargs):
        return ident, False

    async def _cache_lookup(self, session, ident, **kwargs):
        cached = (await asyncio.to_thread(session.ledger.snapshot))["cache"]
        if cached is None:
            return None
        return BookInsight(
            **{**cached, "generated_at": datetime.fromisoformat(cached["generated_at"])}
        )

    async def _log_generation(self, *args, **kwargs):
        pass  # Audit persistence, not coalescing or quota admission, is substituted.


async def worker(root: Path, count: int, fail: bool):
    ledger = Ledger(root)
    provider: Any = FakeProvider(ledger, fail)
    orchestrator = ProbeOrchestrator(
        ai=provider,
        retriever_factory=lambda session: None,
        sources_enabled=(),
        model_id="synthetic-provider",
        prompt_version="probe",
        max_concurrency=2,
        ai_timeout_s=TIMEOUT,
        rate_per_min=1000,
        daily_budget=100,
    )

    async def request():
        session: Any = SyntheticSession(ledger)
        try:
            await orchestrator.generate(
                session,
                SyntheticIdentity(content_hash="synthetic-book"),
                MetadataBundle(title="Synthetic fixture", language="en"),
                user_id="synthetic-reader",
            )
            return "success"
        except Exception as error:
            return type(error).__name__
        finally:
            session.close()

    print(json.dumps(await asyncio.gather(*(request() for _ in range(count)))), flush=True)


def wait_for(ledger: Ledger, calls: int):
    deadline = time.monotonic() + TIMEOUT
    while ledger.snapshot()["provider_calls"] < calls:
        if time.monotonic() > deadline:
            raise TimeoutError(f"Waiting for {calls} synthetic calls")
        time.sleep(0.01)


def launch(root: Path, count=1, fail=False):
    return subprocess.Popen(
        [
            sys.executable,
            __file__,
            "--worker",
            str(root),
            "--requests",
            str(count),
            *(["--fail"] if fail else []),
        ],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )


def experiment(label: str, *, processes=1, requests=1, fail=False, interrupt=False):
    with tempfile.TemporaryDirectory(prefix="quinio-ai-process-") as temporary:
        root = Path(temporary)
        ledger = Ledger(root)
        ledger.path.write_text(json.dumps({"provider_calls": 0, "daily_count": 0, "cache": None}))
        children = []
        outcomes = []
        interrupted_exit = None
        try:
            children = [launch(root, requests, fail) for _ in range(processes)]
            wait_for(ledger, processes)
            if interrupt:
                victim = children.pop()
                victim.terminate()
                victim.wait(timeout=TIMEOUT)
                interrupted_exit = victim.returncode
                # The reservation committed before the provider barrier. A hard
                # interruption cannot execute the production exception/refund path.
                children.append(launch(root))
            (root / "release").touch()
            for child in children:
                stdout, stderr = child.communicate(timeout=TIMEOUT)
                if child.returncode:
                    raise RuntimeError(f"Synthetic worker failed: {stderr}")
                outcomes.extend(json.loads(stdout))
            state = ledger.snapshot()
            return {
                "case": label,
                "processes": processes,
                "requests_per_process": requests,
                "provider_calls": state["provider_calls"],
                "daily_count": state["daily_count"],
                "cached_results": int(state["cache"] is not None),
                "outcomes": sorted(outcomes),
                "interrupted_exit": interrupted_exit,
            }
        finally:
            for child in children:
                if child.poll() is None:
                    child.kill()
                    child.wait(timeout=TIMEOUT)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--worker", type=Path, help=argparse.SUPPRESS)
    parser.add_argument("--requests", type=int, default=1, help=argparse.SUPPRESS)
    parser.add_argument("--fail", action="store_true", help=argparse.SUPPRESS)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.worker is not None:
        asyncio.run(worker(args.worker, args.requests, args.fail))
        return
    results = [
        experiment("same_process", requests=4),
        experiment("two_processes", processes=2),
        experiment("handled_provider_failure", fail=True),
        experiment("terminated_after_reservation", interrupt=True),
    ]
    expected = [(1, 1, 1), (2, 2, 1), (1, 0, 0), (2, 2, 1)]
    for result, counts in zip(results, expected, strict=True):
        assert (
            result["provider_calls"],
            result["daily_count"],
            result["cached_results"],
        ) == counts, result
    assert results[0]["outcomes"] == ["success"] * 4
    assert results[1]["outcomes"] == ["IntegrityError", "success"]
    assert results[2]["outcomes"] == ["RuntimeError"]
    assert results[3]["outcomes"] == ["success"] and results[3]["interrupted_exit"] != 0
    report = {
        "scope": "Production insight/daily quota control flow with synthetic storage adapters",
        "results": results,
        "limitations": [
            "No PostgreSQL, HTTP transport, real provider, or real reader data tested.",
            "File ledger approximates one-key cache uniqueness and committed daily quota rows.",
            "Monthly billing, profiles, aliases, and provider-adapter retries are not measured.",
            "SIGTERM models process loss; actual provider cancellation/charging are unmeasured.",
        ],
    }
    encoded = json.dumps(report, indent=2) + "\n"
    if args.output:
        args.output.write_text(encoded)
    print(encoded, end="")


if __name__ == "__main__":
    logging.basicConfig(level=logging.ERROR)
    main()
