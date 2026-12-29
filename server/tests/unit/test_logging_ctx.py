"""Structured logs carry the incoming request ID only during that request."""

import logging
import re
from logging.handlers import BufferingHandler

import httpx


async def test_request_id_on_child_logs_and_reset_after_response(monkeypatch):
    from quinio_server.config import get_settings
    from quinio_server.main import create_app

    monkeypatch.setenv("QUINIO_SERVER_DATABASE_URL", "postgresql+asyncpg://unused/fixture")
    monkeypatch.setenv("QUINIO_SERVER_CWA_BASE_URL", "http://fixture")
    get_settings.cache_clear()
    logger = logging.getLogger("quinio_server.test.request_scope")
    handler = BufferingHandler(capacity=10)
    root = logging.getLogger()
    root.addHandler(handler)
    try:
        app = create_app()

        @app.get("/test-log")
        async def emit():
            logger.warning("inside request")
            return {"ok": True}

        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app), base_url="http://fixture"
        ) as client:
            response = await client.get("/test-log", headers={"X-Request-ID": "fixture-request"})
        assert response.status_code == 200
        logger.warning("after request")
        assert [
            (r.getMessage(), r.request_id) for r in handler.buffer if r.name == logger.name
        ] == [
            ("inside request", "fixture-request"),
            ("after request", ""),
        ]
    finally:
        root.removeHandler(handler)
        handler.close()
        get_settings.cache_clear()


def test_a_log_line_has_the_time_and_the_request_id(monkeypatch, capsys):
    from quinio_server.core.logging_ctx import configure_logging, request_id_var

    root = logging.getLogger()
    monkeypatch.setattr(root, "handlers", [])
    monkeypatch.setattr(root, "level", root.level)
    configure_logging("INFO")
    configure_logging("INFO")
    logger = logging.getLogger("quinio_server.test.format")
    logger.info("starting")
    token = request_id_var.set("abc")
    try:
        logger.info("serving")
    finally:
        request_id_var.reset(token)
    starting, serving = capsys.readouterr().err.splitlines()
    stamp = r"\d{4}-\d\d-\d\d \d\d:\d\d:\d\d,\d{3} "
    assert re.fullmatch(stamp + r"INFO quinio_server\.test\.format \[\] starting", starting)
    assert re.fullmatch(stamp + r"INFO quinio_server\.test\.format \[abc\] serving", serving)
