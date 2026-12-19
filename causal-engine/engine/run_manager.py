"""Queueing, cancellation and lifecycle of per-paper runs."""
from __future__ import annotations

import shutil
import threading
import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from typing import Any

from .process_workers import ProcessWorkers
from .run_config import RunRequest, prepare_task
from .run_execution import execute_task
from .run_files import redact
from .run_state import (
    TERMINAL,
    InvalidRunRequest,
    RunConflict,
    RunDataNotFound,
    after,
    read_json,
    save_state,
    snapshot,
)
from .run_storage import ARTIFACT_PATHS, RunStorage

CLEANUP_INTERVAL_SECONDS = 300


class RunManager:
    def __init__(self, work_dir: Path, executor_fn=None, *, mode="pool",
                 max_workers=2, timeout=3600, retention_seconds=168 * 3600) -> None:
        self.storage = RunStorage(work_dir, retention_seconds)
        self.runs_dir = self.storage.runs_dir
        self.next_cleanup = 0
        self.copying = Counter()
        self.lock = threading.Lock()
        self.active = {}
        self.listeners = {}
        self.executor = ThreadPoolExecutor(max_workers=max_workers, thread_name_prefix="causal-run")
        self.workers = ProcessWorkers(max_workers, mode, timeout)
        self.executor_fn = executor_fn

    def submit(self, req: RunRequest) -> str:
        self._cleanup_expired()
        root = self.storage.create()
        engine_id = root.name
        try:
            self.storage.write_input_csv(root / "input.csv", req.workId, req.blocks)
            task = prepare_task(root, req)
            if req.resumeEngineRunId:
                self._resume(req, root)
            with self.lock:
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
        root = self.storage.require_run_dir(engine_run_id)
        state = read_json(root / "state.json") or {"status": "FAILED", "stage": "PREPARE"}
        view = snapshot(root, state)
        view["result"] = read_json(root / "result.json") if view["status"] == "SUCCEEDED" else None
        return view

    def _resume(self, req, target):
        with self.lock:
            if req.resumeEngineRunId in self.active:
                raise RunConflict("Previous run is active or unavailable")
            source = self.storage.resume_source(req)
            if source is None:
                return
            self.copying[source.name] += 1
        try:
            self.storage.copy_resume(source, target)
        finally:
            with self.lock:
                self.copying[source.name] -= 1
                if not self.copying[source.name]:
                    del self.copying[source.name]

    def _cleanup_expired(self):
        with self.lock:
            if time.monotonic() < self.next_cleanup:
                return
            self.next_cleanup = float("inf")
        try:
            for root in self.storage.expired():
                with self.lock:
                    if root.name in self.active or root.name in self.copying:
                        continue
                    retired = self.storage.detach(root)
                if retired is not None:
                    shutil.rmtree(retired, ignore_errors=True)
        finally:
            with self.lock:
                self.next_cleanup = time.monotonic() + CLEANUP_INTERVAL_SECONDS

    def event_replay(self, engine_id, cursor):
        root = self.storage.require_run_dir(engine_id)
        with self.lock:
            state = read_json(root / "state.json")
            if not state:
                raise RunDataNotFound("Run not found")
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
        root = self.storage.require_run_dir(engine_run_id)
        with self.lock:
            state = read_json(root / "state.json") or {}
            if state.get("status") in ("QUEUED", "RUNNING"):
                (root / ".cancel").touch()
                token = self.active.get(engine_run_id)
                if token is not None:
                    token.set()
                state.update(status="CANCELLED", finishedAt=time.time())
                self._write_state(root, state)
        return self.status(engine_run_id)

    def reconcile_interrupted(self):
        for root in self.runs_dir.iterdir():
            if root.is_symlink() or not root.is_dir():
                continue
            with self.lock:
                state = read_json(root / "state.json")
                if state and state["status"] not in TERMINAL and root.name not in self.active:
                    state.update(status="FAILED", finishedAt=time.time(), errorCode="WORKER_INTERRUPTED",
                                 errorMessage="引擎进程中断，可重试复用已完成阶段")
                    self._write_state(root, state)

    def close(self):
        with self.lock:
            for engine_id, token in self.active.items():
                (self.storage.run_dir(engine_id) / ".cancel").touch()
                token.set()
        self.executor.shutdown(wait=True)
        self.workers.close()

    def _artifact_state(self, engine_id):
        root = self.storage.require_run_dir(engine_id)
        with self.lock:
            return root, read_json(root / "state.json") or {}, engine_id in self.active

    def artifacts(self, engine_run_id: str) -> list[dict[str, Any]]:
        return self.storage.artifacts(*self._artifact_state(engine_run_id))

    def artifact_path(self, engine_run_id: str, name: str) -> Path:
        if name not in ARTIFACT_PATHS:
            raise InvalidRunRequest("Unsupported artifact name")
        root, state, active = self._artifact_state(engine_run_id)
        path = self.storage.available_artifact(root, name, state, active)
        if path is None:
            raise RunDataNotFound("Artifact not found")
        return path

    def _execute(self, engine_id, root, task, cancel):
        outcome = {"status": "FAILED", "errorCode": "ENGINE_ERROR"}
        log_ready = False
        try:
            with self.lock:
                state = read_json(root / "state.json")
                if cancel.is_set():
                    return
                state.update(status="RUNNING")
                self._write_state(root, state)
            outcome = execute_task(root, task, self.workers, cancel, self.executor_fn)
            log_ready = True
        except Exception as exc:  # noqa: BLE001 - record unexpected worker failures before exiting the thread
            message = redact(str(exc), task["secrets"].values())[:400]
            outcome = {"status": "FAILED", "errorCode": "ENGINE_ERROR", "errorMessage": message}
        finally:
            with self.lock:
                self.active.pop(engine_id, None)
                state = read_json(root / "state.json")
                if state:
                    state["logReady"] = log_ready
                    if state["status"] not in TERMINAL:
                        if cancel.is_set():
                            outcome = {"status": "CANCELLED"}
                        state.update(outcome, finishedAt=time.time())
                    self._write_state(root, state, persist=True)

    def _write_state(self, root, state, persist=False):
        if save_state(root, state, persist=persist):
            for notify in self.listeners.get(root.name, ()):
                notify()
