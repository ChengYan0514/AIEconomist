"""HTTP sidecar for per-paper causal extraction."""
from __future__ import annotations

import csv
import inspect
import json
import os
import shutil
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any

import yaml
from fastapi import FastAPI, Header, HTTPException
from fastapi.responses import FileResponse, StreamingResponse
from pydantic import BaseModel, Field

from engine.process_workers import ProcessWorkers
from engine.run_events import TERMINAL, after, append_event, parse_cursor, stream
from engine.run_files import ALGORITHM_REVISION, atomic_json, redact, sha

BASE_DIR = Path(__file__).resolve().parent
ENGINE_DIR = BASE_DIR / "engine"
WORK_DIR = Path(os.environ.get("CAUSAL_ENGINE_WORK_DIR", BASE_DIR / "var")).resolve()
CONFIG_TEMPLATE = Path(os.environ.get("CAUSAL_ENGINE_CONFIG", ENGINE_DIR / "config.yaml")).resolve()
PROFILE_VERSION = os.environ.get("CAUSAL_PROFILE_VERSION", "1")
DEFAULT_MAX_CALLS = int(os.environ.get("CAUSAL_MAX_CALLS", "2000"))
MAX_WORKERS = max(1, int(os.environ.get("CAUSAL_ENGINE_MAX_WORKERS", "2")))
RETENTION_SECONDS = max(3600, int(os.environ.get("CAUSAL_ENGINE_RETENTION_HOURS", "168")) * 3600)
WORKER_MODE = os.environ.get("CAUSAL_ENGINE_WORKER_MODE", "pool")
TASK_TIMEOUT = max(1, int(os.environ.get("CAUSAL_ENGINE_TASK_TIMEOUT_SECONDS", "3600")))

ARTIFACT_PATHS: dict[str, str] = {
    "input.csv": "input.csv",
    "stage0_raw_responses.jsonl": "stage0_output/stage0_raw_responses.jsonl",
    "stage1_raw_responses.jsonl": "stage1_output/stage1_raw_responses.jsonl",
    "final_claims.csv": "final_claims.csv",
    "mapped_results.csv": "mapped_results.csv",
    "result.json": "result.json",
    "worker.log": "worker.log",
}

RESUME_ITEMS = (
    ".checkpoints", "profile.json", "raw", "cleaned",
    "stage0_input", "stage0_output", "stage1_input", "stage1_output",
    "final_claims.csv", "mapped_results.csv",
)

class BlockInput(BaseModel):
    blockId: str
    blockType: str
    blockText: str = ""
    titleLevel: int | None = None
    blockSeq: int


class ChatModelOverride(BaseModel):
    baseUrl: str | None = None
    model: str | None = None
    apiKey: str | None = None
    clearApiKey: bool = False
    enableThinking: bool = False
    thinkingStyle: str = "AUTO"


class EmbeddingModelOverride(BaseModel):
    baseUrl: str | None = None
    model: str | None = None
    apiKey: str | None = None
    clearApiKey: bool = False


class ModelConfigOverride(BaseModel):
    chat: ChatModelOverride | None = None
    embedding: EmbeddingModelOverride | None = None


class RunRequest(BaseModel):
    runId: str
    workId: str
    ingestionMode: str = "PR_COMPAT"
    maxCalls: int = Field(default=DEFAULT_MAX_CALLS, ge=1, le=50000)
    resumeEngineRunId: str | None = None
    blocks: list[BlockInput]
    modelConfig: ModelConfigOverride | None = None


from engine.provider_compat import (
    resolve_chat_compat,
    resolve_embedding_compat,
    resolve_thinking_extra_body,
)


def _load_effective_config(model_override: ModelConfigOverride | None = None) -> dict[str, Any]:
    cfg = yaml.safe_load(CONFIG_TEMPLATE.read_text(encoding="utf-8"))
    chat = cfg.setdefault("models", {}).setdefault("chat", {})
    emb = cfg["models"].setdefault("embedding", {})
    if os.environ.get("CAUSAL_CHAT_BASE_URL"):
        chat["base_url"] = os.environ["CAUSAL_CHAT_BASE_URL"]
    if os.environ.get("CAUSAL_CHAT_MODEL"):
        chat["model"] = os.environ["CAUSAL_CHAT_MODEL"]
    if os.environ.get("CAUSAL_EMBEDDING_BASE_URL"):
        emb["base_url"] = os.environ["CAUSAL_EMBEDDING_BASE_URL"]
    if os.environ.get("CAUSAL_EMBEDDING_MODEL"):
        emb["model"] = os.environ["CAUSAL_EMBEDDING_MODEL"]

    enable_thinking = os.environ.get("CAUSAL_ENABLE_THINKING", "false").strip().lower() == "true"
    thinking_style = os.environ.get("CAUSAL_THINKING_STYLE", "AUTO").strip().upper() or "AUTO"

    if model_override and model_override.chat:
        co = model_override.chat
        if co.baseUrl and co.baseUrl.strip():
            chat["base_url"] = co.baseUrl.strip()
        if co.model and co.model.strip():
            chat["model"] = co.model.strip()
        enable_thinking = bool(co.enableThinking)
        if co.thinkingStyle and co.thinkingStyle.strip():
            thinking_style = co.thinkingStyle.strip().upper()

    if model_override and model_override.embedding:
        eo = model_override.embedding
        if eo.baseUrl and eo.baseUrl.strip():
            emb["base_url"] = eo.baseUrl.strip()
        if eo.model and eo.model.strip():
            emb["model"] = eo.model.strip()

    extra_body = resolve_thinking_extra_body(
        str(chat.get("base_url") or ""),
        str(chat.get("model") or ""),
        enable_thinking,
        thinking_style,
    )
    if extra_body:
        chat["extra_body"] = extra_body
    else:
        chat.pop("extra_body", None)

    chat["compat"] = resolve_chat_compat(
        str(chat.get("base_url") or ""),
        str(chat.get("model") or ""),
        enable_thinking,
    )
    emb["compat"] = resolve_embedding_compat(
        str(emb.get("base_url") or ""),
        str(emb.get("model") or ""),
    )

    chat.pop("api_key", None)
    emb.pop("api_key", None)
    return cfg


def _resolve_secret_env(model_override: ModelConfigOverride | None) -> dict[str, str]:
    def pick(override_key: str | None, clear: bool, has_override_url: bool, env_name: str) -> str:
        if override_key and override_key.strip():
            return override_key.strip()
        if clear or has_override_url:
            return "EMPTY"
        return os.environ.get(env_name, "").strip() or "EMPTY"

    chat_ov = model_override.chat if model_override else None
    emb_ov = model_override.embedding if model_override else None
    return {
        "CAUSAL_CHAT_API_KEY": pick(
            chat_ov.apiKey if chat_ov else None,
            chat_ov.clearApiKey if chat_ov else False,
            bool(chat_ov and chat_ov.baseUrl and chat_ov.baseUrl.strip()),
            "CAUSAL_CHAT_API_KEY",
        ),
        "CAUSAL_EMBEDDING_API_KEY": pick(
            emb_ov.apiKey if emb_ov else None,
            emb_ov.clearApiKey if emb_ov else False,
            bool(emb_ov and emb_ov.baseUrl and emb_ov.baseUrl.strip()),
            "CAUSAL_EMBEDDING_API_KEY",
        ),
    }


def _redact_file(path: Path, secrets) -> None:
    if path.is_file():
        text = path.read_text(encoding="utf-8", errors="replace")
        sanitized = redact(text, secrets)
        if sanitized != text:
            path.write_text(sanitized, encoding="utf-8")


class RunManager:
    def __init__(self, work_dir: Path, executor_fn=None, *, mode=WORKER_MODE,
                 max_workers=MAX_WORKERS, timeout=TASK_TIMEOUT) -> None:
        self.runs_dir = work_dir.resolve() / "runs"
        self.runs_dir.mkdir(parents=True, exist_ok=True)
        self.lock = threading.Lock()
        self.active = {}
        self.listeners = {}
        self.executor = ThreadPoolExecutor(max_workers=max_workers, thread_name_prefix="causal-run")
        self.workers = ProcessWorkers(max_workers, mode, timeout)
        self.executor_fn = executor_fn

    def submit(self, req: RunRequest) -> str:
        mode = "STANDARDIZED" if req.ingestionMode == "STANDARDIZED" else "PR_COMPAT"
        engine_id = uuid.uuid4().hex
        root = self._run_dir(engine_id)
        root.mkdir(mode=0o700)
        try:
            self._write_input_csv(root / "input.csv", req.workId, req.blocks)
            config = root / "runtime_config.yaml"
            config.write_text(yaml.safe_dump(_load_effective_config(req.modelConfig)), encoding="utf-8")
            task = {"root": str(root), "config": str(config), "work": req.workId, "mode": mode,
                    "maxCalls": req.maxCalls, "secrets": _resolve_secret_env(req.modelConfig)}
            with self.lock:
                self._cleanup_expired()
                if req.resumeEngineRunId:
                    self._copy_resume(req, root)
                self._write_state(root, {"status": "QUEUED", "stage": "PREPARE", "workId": req.workId,
                                         "runId": req.runId, "createdAt": time.time()})
                cancel = self.active[engine_id] = threading.Event()
                try:
                    self.executor.submit(self._execute, engine_id, root, task, cancel)
                except RuntimeError:
                    self.active.pop(engine_id, None)
                    raise
        except Exception:
            shutil.rmtree(root)
            raise
        return engine_id

    def status(self, engine_run_id: str) -> dict[str, Any]:
        root = self._require_run_dir(engine_run_id)
        state = self._read_json(root / "state.json") or {"status": "FAILED", "stage": "PREPARE"}
        view = self._snapshot(root, state)
        view["result"] = self._read_json(root / "result.json") if view["status"] == "SUCCEEDED" else None
        return view

    def _snapshot(self, root, state):
        progress = self._read_json(root / "progress.json") or {}
        usage = self._read_json(root / "usage.json") or {"calls": 0, "tokens": 0, "modelVersions": []}
        status = state["status"]
        return {
            "engineRunId": root.name, "status": status,
            "stage": state["stage"] if status == "SUCCEEDED" else progress.get("phase", state["stage"]),
            "usage": usage, "errorCode": state.get("errorCode"), "errorMessage": state.get("errorMessage"),
        }

    def event_replay(self, engine_id, cursor):
        root = self._require_run_dir(engine_id)
        with self.lock:
            state = self._read_json(root / "state.json")
            if not state:
                raise HTTPException(status_code=404, detail="Run not found")
            if not state.get("events") or state["status"] not in TERMINAL:
                self._write_state(root, state)
            return after(state["events"], cursor), state["status"] in TERMINAL

    def subscribe(self, engine_id, callback):
        with self.lock:
            self.listeners.setdefault(engine_id, set()).add(callback)

    def unsubscribe(self, engine_id, callback):
        with self.lock:
            listeners = self.listeners[engine_id]
            listeners.remove(callback)
            if not listeners:
                del self.listeners[engine_id]

    def cancel(self, engine_run_id: str) -> dict[str, Any]:
        root = self._require_run_dir(engine_run_id)
        with self.lock:
            state = self._read_json(root / "state.json") or {}
            if state.get("status") in ("QUEUED", "RUNNING"):
                (root / ".cancel").touch()
                token = self.active.get(engine_run_id)
                if token is not None:
                    token.set()
                state.update(status="CANCELLED", finishedAt=time.time())
                self._write_state(root, state)
        return self.status(engine_run_id)

    def reconcile_interrupted(self):
        with self.lock:
            for root in self.runs_dir.iterdir():
                state = self._read_json(root / "state.json")
                if state and state["status"] not in TERMINAL and root.name not in self.active:
                    state.update(status="FAILED", finishedAt=time.time(), errorCode="WORKER_INTERRUPTED",
                                 errorMessage="引擎进程中断，可重试复用已完成阶段")
                    self._write_state(root, state)

    def close(self):
        with self.lock:
            for engine_id, token in self.active.items():
                (self._run_dir(engine_id) / ".cancel").touch()
                token.set()
        self.executor.shutdown(wait=True)
        self.workers.close()

    def artifacts(self, engine_run_id: str) -> list[dict[str, Any]]:
        run_dir = self._require_run_dir(engine_run_id)
        items = []
        for name, rel in ARTIFACT_PATHS.items():
            if not self._artifact_ready(run_dir, name):
                continue
            path = (run_dir / rel).resolve()
            if path.is_file() and path.is_relative_to(run_dir):
                items.append({"name": name, "sizeBytes": path.stat().st_size, "sha256": sha(path)})
        return items

    def artifact_path(self, engine_run_id: str, name: str) -> Path:
        if name not in ARTIFACT_PATHS:
            raise HTTPException(status_code=400, detail="Unsupported artifact name")
        run_dir = self._require_run_dir(engine_run_id)
        path = (run_dir / ARTIFACT_PATHS[name]).resolve()
        if not self._artifact_ready(run_dir, name) or not path.is_relative_to(run_dir) or not path.is_file():
            raise HTTPException(status_code=404, detail="Artifact not found")
        return path

    def _artifact_ready(self, root, name):
        if name == "input.csv":
            return True
        with self.lock:
            state = self._read_json(root / "state.json") or {}
            if name == "result.json":
                return state.get("status") == "SUCCEEDED"
            if name == "worker.log" and not state.get("logReady", "runId" not in state):
                return False
            return root.name not in self.active and state.get("status") in TERMINAL

    def _execute(self, engine_id, root, task, cancel):
        outcome = {"status": "FAILED", "errorCode": "ENGINE_ERROR"}
        log_ready = False
        try:
            with self.lock:
                state = self._read_json(root / "state.json")
                if cancel.is_set():
                    return
                state.update(status="RUNNING")
                self._write_state(root, state)
            if self.executor_fn is None:
                code = self.workers.run(task, cancel)
            else:
                args = (engine_id, root, Path(task["config"]), task["work"], task["mode"], task["maxCalls"])
                if len(inspect.signature(self.executor_fn).parameters) >= 7:
                    args += (task["secrets"],)
                code = self.executor_fn(*args)
            for name in ("worker.log", "error.json"):
                _redact_file(root / name, task["secrets"].values())
            log_ready = True
            if code == 0 and (root / "result.json").is_file():
                outcome = {"status": "SUCCEEDED", "stage": "DONE"}
            else:
                error = self._read_json(root / "error.json") or {}
                message = error.get("message") or "算法执行失败，请下载 worker.log 查看详情"
                outcome = {"status": "FAILED", "errorCode": self._classify_error(message), "errorMessage": message}
        except Exception as exc:
            message = redact(str(exc), task["secrets"].values())[:400]
            outcome = {"status": "FAILED", "errorCode": "ENGINE_ERROR", "errorMessage": message}
        finally:
            with self.lock:
                self.active.pop(engine_id, None)
                state = self._read_json(root / "state.json")
                if state:
                    state["logReady"] = log_ready
                    if state["status"] not in TERMINAL:
                        if cancel.is_set():
                            outcome = {"status": "CANCELLED"}
                        state.update(outcome, finishedAt=time.time())
                    self._write_state(root, state, persist=True)

    def _copy_resume(self, req: RunRequest, target_dir: Path) -> None:
        previous_id = req.resumeEngineRunId
        if not previous_id or not previous_id.isalnum():
            return
        prev_dir = self._run_dir(previous_id)
        state = self._read_json(prev_dir / "state.json") or {}
        if not state:
            return
        if previous_id in self.active or state.get("status") not in TERMINAL:
            raise HTTPException(status_code=409, detail="Previous run is active or unavailable")
        if state.get("runId") not in (None, req.runId) or state.get("workId") not in (None, req.workId):
            raise HTTPException(status_code=409, detail="Previous run belongs to another task")
        # Older engines did not record the logical run ID and use a different fingerprint.
        if state.get("runId") is None:
            return
        if (prev_dir / "usage.json").is_file():
            shutil.copy2(prev_dir / "usage.json", target_dir / "usage.json")
        previous_input = prev_dir / "input.csv"
        if not previous_input.is_file() or sha(previous_input) != sha(target_dir / "input.csv"):
            return
        for item in RESUME_ITEMS:
            src = prev_dir / item
            dst = target_dir / item
            if src.is_dir():
                shutil.copytree(src, dst)
            elif src.is_file():
                shutil.copy2(src, dst)

    def _cleanup_expired(self) -> None:
        cutoff = time.time() - RETENTION_SECONDS
        for child in self.runs_dir.iterdir():
            if not child.is_dir() or child.name in self.active:
                continue
            state = self._read_json(child / "state.json") or {}
            if state.get("status") in ("SUCCEEDED", "FAILED", "CANCELLED") and state.get("finishedAt", time.time()) < cutoff:
                shutil.rmtree(child, ignore_errors=True)

    def _run_dir(self, engine_run_id: str) -> Path:
        if not engine_run_id or not engine_run_id.isalnum():
            raise HTTPException(status_code=400, detail="Invalid engineRunId")
        path = (self.runs_dir / engine_run_id).resolve()
        if not path.is_relative_to(self.runs_dir):
            raise HTTPException(status_code=400, detail="Invalid engineRunId")
        return path

    def _require_run_dir(self, engine_run_id: str) -> Path:
        path = self._run_dir(engine_run_id)
        if not path.is_dir():
            raise HTTPException(status_code=404, detail="Run not found")
        return path

    @staticmethod
    def _write_input_csv(path: Path, work_id: str, blocks: list[BlockInput]) -> None:
        with path.open("w", encoding="utf-8", newline="") as handle:
            writer = csv.writer(handle)
            writer.writerow(["work_id", "block_id", "block_type", "block_text", "title_level", "block_seq"])
            for b in blocks:
                writer.writerow([work_id, b.blockId, b.blockType, b.blockText, "" if b.titleLevel is None else b.titleLevel, b.blockSeq])

    def _write_state(self, root, state, persist=False):
        changed = append_event(state, self._snapshot(root, state))
        if changed or persist:
            atomic_json(root / "state.json", state, durable=True)
        if changed:
            for notify in self.listeners.get(root.name, ()):
                notify()

    @staticmethod
    def _read_json(path: Path) -> dict[str, Any] | None:
        if not path.is_file():
            return None
        try:
            return json.loads(path.read_text(encoding="utf-8"))
        except Exception:
            return None

    @staticmethod
    def _classify_error(message: str) -> str:
        code = message.partition(":")[0]
        if code.startswith("MODEL_") or code in {"CONFIG_CHANGED", "CHECKPOINT_CHANGED", "INPUT_CHANGED",
                                                "STW_WARMUP_BUDGET_EXCEEDED", "EXECUTION_TIMEOUT",
                                                "WORKER_EXITED", "WORKER_CLEANUP_FAILED"}:
            return code
        return "ALGORITHM_FAILED"


def create_app(manager: RunManager | None = None) -> FastAPI:
    mgr = manager or RunManager(WORK_DIR)

    @asynccontextmanager
    async def lifespan(_):
        mgr.reconcile_interrupted()
        try:
            yield
        finally:
            mgr.close()

    app = FastAPI(title="AI Economist Causal Engine", version="0.2.0", lifespan=lifespan)

    @app.get("/v1/health")
    def health() -> dict[str, Any]:
        cfg = _load_effective_config()
        return {
            "status": "ok",
            "algorithmRevision": ALGORITHM_REVISION,
            "profileVersion": PROFILE_VERSION,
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


app = create_app()
