import json
from datetime import UTC, datetime
from unittest.mock import AsyncMock, MagicMock

from fastapi import FastAPI

from quinio_server.api.admin import storage_status
from quinio_server.core.convert import Folder


async def test_worker_presence_and_sweep_failure_recover_in_optional_feature_status(
    tmp_path,
):
    app = FastAPI()
    folder = Folder(tmp_path / "convert")
    folder.prepare()
    folder.last_sweep_at = datetime.now(UTC)
    app.state.convert_folder = folder
    session = AsyncMock()
    session.__aenter__.return_value = session
    result = MagicMock()
    result.one.return_value = (2, datetime.now(UTC))
    session.execute.return_value = result
    app.state.identity_factory = lambda: session

    status = await storage_status(app)
    assert status["convert"]["degraded"] is True
    assert status["convert"]["worker_present"] is False
    assert status["convert"]["pending_jobs"] == 2
    assert status["books"] == {"enabled": False}
    (folder.workers / "fixture.json").write_text(json.dumps({"engine": "fixture"}))
    assert (await storage_status(app))["convert"]["degraded"] is False
    folder.sweep_error = "OSError"
    assert (await storage_status(app))["convert"]["degraded"] is True
    folder.sweep_error = None
    assert (await storage_status(app))["convert"]["degraded"] is False
