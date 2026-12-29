import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from starlette.responses import FileResponse, Response

from quinio_server.api.middleware import (
    CompressionMiddleware,
    RequestIDMiddleware,
    RequestSizeMiddleware,
)

TEXT = "reading history " * 6000


@pytest.fixture
def client(tmp_path):
    (tmp_path / "app.js").write_text(TEXT)
    (tmp_path / "icon.png").write_text(TEXT)
    app = FastAPI()
    # The same order as the real app.
    app.add_middleware(CompressionMiddleware)
    app.add_middleware(RequestSizeMiddleware, max_bytes=1000)
    app.add_middleware(RequestIDMiddleware)

    @app.get("/quire/{name}")
    async def web(name: str):
        return FileResponse(tmp_path / name)

    @app.get("/library/v1/{size}")
    @app.get("/auth/v1/{size}")
    async def text(size: int):
        return Response(TEXT[:size], media_type="application/json")

    return TestClient(app)


def test_compresses_the_web_app_and_sync_answers(client):
    script = client.get("/quire/app.js")
    assert script.text == TEXT
    assert script.headers["content-encoding"] == "gzip"
    assert "Accept-Encoding" in script.headers["vary"]
    # A compressed copy must not be resumed with bytes of the original file.
    assert script.headers["etag"].startswith("W/")
    assert "accept-ranges" not in script.headers
    answer = client.get("/library/v1/5000")
    assert answer.text == TEXT[:5000]
    assert answer.headers["content-encoding"] == "gzip"
    assert int(answer.headers["content-length"]) < 1000


@pytest.mark.parametrize(
    "path,headers",
    [
        pytest.param("/library/v1/1000", {}, id="small"),
        pytest.param("/auth/v1/5000", {}, id="sign-in"),
        pytest.param("/quire/icon.png", {}, id="already-compressed"),
        pytest.param("/quire/app.js", {"Range": "bytes=0-4999"}, id="range"),
        pytest.param("/quire/app.js", {"Accept-Encoding": "identity"}, id="not-accepted"),
    ],
)
def test_leaves_other_answers_alone(client, path, headers):
    answer = client.get(path, headers=headers)
    assert answer.is_success
    assert "content-encoding" not in answer.headers
    assert int(answer.headers["content-length"]) == len(answer.content)
