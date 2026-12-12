"""Both upload routes share size, digest and interruption checks."""

import asyncio
import hashlib

import pytest
from fastapi import Request

from quinio_server.api import upload
from quinio_server.api.convert import _pdf


@pytest.mark.asyncio
@pytest.mark.parametrize("pdf", [True, False])
@pytest.mark.parametrize(
    "case", ["slow", "interrupted", "long", "short", "digest", "valid", "plain"]
)
async def test_stream_guards(tmp_path, monkeypatch, pdf, case):
    body = b"%PDF-1.6\\ntext%%EOF" if case != "plain" else b"regular text"
    chunks = iter((body[:5], body[5:], b""))

    async def receive():
        chunk = next(chunks)
        if case == "slow":
            await asyncio.sleep(0.1)
        if case == "interrupted" and chunk == body[5:]:
            raise OSError("closed")
        return {"type": "http.request", "body": chunk, "more_body": bool(chunk)}

    request = Request({"type": "http"}, receive)
    monkeypatch.setattr(upload, "BODY_IDLE_S", 0.02 if case == "slow" else 10)
    path = tmp_path / "part"
    expected = len(body) + {"long": -1, "short": 1}.get(case, 0)
    digest = "0" * 64 if case == "digest" else hashlib.sha256(body).hexdigest()
    result = upload.receive(
        request, path, expected, digest, window=1024 if pdf else 0, signature=_pdf if pdf else None
    )
    if case == "interrupted":
        with pytest.raises(OSError):
            await result
    else:
        assert await result == {
            "long": "size_mismatch",
            "short": "size_mismatch",
            "slow": "upload_timed_out",
            "digest": "checksum_mismatch",
            "plain": "not_a_pdf" if pdf else None,
        }.get(case)
    if case == "valid":
        assert path.read_bytes() == body
