"""Streaming checks shared by hosted books and conversion uploads."""

import asyncio
import hashlib
import time
from collections.abc import Callable
from pathlib import Path

from fastapi import Request

WRITE_BATCH = 1 << 20
# A body that sends nothing for this long is dropped (408).
BODY_IDLE_S = 60.0
FLUSH_S = 15.0


async def receive(
    request: Request,
    part: Path,
    expected: int,
    sha256: str,
    *,
    window: int = 0,
    signature: Callable[[bytes, bytes], str | None] | None = None,
) -> str | None:
    """Stream the body to ``part``; the refusal code, or None when it is the file
    the record was created for. Writes at least every ``FLUSH_S`` while bytes
    arrive, so the part file shows the upload is alive (``Folder.begin_upload``)."""
    digest = hashlib.sha256()
    received = 0
    head = b""
    tail = b""
    pending: list[bytes] = []
    buffered = 0
    flushed = time.monotonic()
    body = aiter(request.stream())
    fh = await asyncio.to_thread(open, part, "wb")
    try:
        while True:
            try:
                chunk = await asyncio.wait_for(anext(body), BODY_IDLE_S)
            except StopAsyncIteration:
                break
            except TimeoutError:
                return "upload_timed_out"
            if not chunk:
                continue
            received += len(chunk)
            if received > expected:
                return "size_mismatch"
            digest.update(chunk)
            pending.append(chunk)
            buffered += len(chunk)
            if window:
                head += chunk[: window - len(head)]
                tail = (tail + chunk[-window:])[-window:]
            if buffered >= WRITE_BATCH or time.monotonic() - flushed >= FLUSH_S:
                await asyncio.to_thread(_write, fh, pending)
                pending.clear()
                buffered = 0
                flushed = time.monotonic()
        await asyncio.to_thread(_write, fh, pending)
    finally:
        await asyncio.to_thread(fh.close)
    if received != expected:
        return "size_mismatch"
    if digest.hexdigest() != sha256:
        return "checksum_mismatch"
    return signature(head, tail) if signature else None


def _write(fh, chunks: list[bytes]) -> None:
    fh.write(b"".join(chunks))
    fh.flush()
