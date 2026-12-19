"""FastAPI adapter for per-paper causal extraction."""
from __future__ import annotations

from contextlib import asynccontextmanager
from typing import Any

from fastapi import FastAPI, Header
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse

from .run_config import DEFAULT_MAX_CALLS, RunRequest, load_effective_config
from .run_events import parse_cursor, stream
from .run_files import ALGORITHM_REVISION
from .run_manager import RunManager
from .run_state import InvalidRunRequest, RunConflict, RunDataNotFound


def create_api(mgr: RunManager, profile_version: str) -> FastAPI:
    @asynccontextmanager
    async def lifespan(_):
        mgr.reconcile_interrupted()
        try:
            yield
        finally:
            mgr.close()

    app = FastAPI(title="AI Economist Causal Engine", version="0.2.0", lifespan=lifespan)

    def error_response(code):
        async def respond(_, exc):
            return JSONResponse({"detail": str(exc)}, status_code=code)
        return respond

    app.add_exception_handler(InvalidRunRequest, error_response(400))
    app.add_exception_handler(RunDataNotFound, error_response(404))
    app.add_exception_handler(RunConflict, error_response(409))

    @app.get("/v1/health")
    def health() -> dict[str, Any]:
        cfg = load_effective_config()
        return {
            "status": "ok",
            "algorithmRevision": ALGORITHM_REVISION,
            "profileVersion": profile_version,
            "chatModel": cfg.get("models", {}).get("chat", {}).get("model", ""),
            "embeddingModel": cfg.get("models", {}).get("embedding", {}).get("model", ""),
            "defaultMaxCalls": DEFAULT_MAX_CALLS,
        }

    @app.post("/v1/runs", status_code=202)
    def create_run(req: RunRequest) -> dict[str, str]:
        return {"engineRunId": mgr.submit(req)}

    @app.get("/v1/runs/{engine_run_id}")
    def get_run(engine_run_id: str) -> dict[str, Any]:
        return mgr.status(engine_run_id)

    @app.get("/v1/runs/{engine_run_id}/events", responses={
        200: {"content": {"text/event-stream": {}}, "description": "Replay or stream run notifications"},
        400: {"description": "Invalid event cursor"},
        404: {"description": "Run not found"},
        409: {"description": "Event history unavailable"},
    }, response_class=StreamingResponse)
    def get_events(engine_run_id: str, cursor: str | None = None,
                   last_event_id: str | None = Header(default=None)) -> StreamingResponse:
        position = parse_cursor(last_event_id, cursor)
        pending, finished = mgr.event_replay(engine_run_id, position)
        return StreamingResponse(stream(mgr, engine_run_id, position, pending, finished),
                                 media_type="text/event-stream",
                                 headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"})

    @app.delete("/v1/runs/{engine_run_id}")
    def delete_run(engine_run_id: str) -> dict[str, Any]:
        return mgr.cancel(engine_run_id)

    @app.get("/v1/runs/{engine_run_id}/artifacts")
    def list_artifacts(engine_run_id: str) -> list[dict[str, Any]]:
        return mgr.artifacts(engine_run_id)

    @app.get("/v1/runs/{engine_run_id}/artifacts/{name}")
    def download_artifact(engine_run_id: str, name: str) -> FileResponse:
        return FileResponse(mgr.artifact_path(engine_run_id, name), filename=name, media_type="application/octet-stream")

    return app
