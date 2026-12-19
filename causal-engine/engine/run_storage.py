"""Filesystem layout, checkpoint reuse, retention and artifact access."""
from __future__ import annotations

import csv
import shutil
import time
import uuid
from pathlib import Path

from .run_config import BlockInput, RunRequest
from .run_files import sha
from .run_state import (
    TERMINAL,
    InvalidRunRequest,
    RunConflict,
    RunDataNotFound,
    read_json,
)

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


class RunStorage:
    def __init__(self, work_dir: Path, retention_seconds: int):
        self.runs_dir = work_dir.resolve() / "runs"
        self.runs_dir.mkdir(parents=True, exist_ok=True)
        self.retention_seconds = retention_seconds

    def create(self) -> Path:
        root = self.run_dir(uuid.uuid4().hex)
        root.mkdir(mode=0o700)
        return root

    def run_dir(self, engine_run_id: str) -> Path:
        if not engine_run_id or not engine_run_id.isalnum():
            raise InvalidRunRequest("Invalid engineRunId")
        path = (self.runs_dir / engine_run_id).resolve()
        if not path.is_relative_to(self.runs_dir):
            raise InvalidRunRequest("Invalid engineRunId")
        return path

    def require_run_dir(self, engine_run_id: str) -> Path:
        path = self.run_dir(engine_run_id)
        if not path.is_dir():
            raise RunDataNotFound("Run not found")
        return path

    @staticmethod
    def write_input_csv(path: Path, work_id: str, blocks: list[BlockInput]) -> None:
        with path.open("w", encoding="utf-8", newline="") as handle:
            writer = csv.writer(handle)
            writer.writerow(["work_id", "block_id", "block_type", "block_text", "title_level", "block_seq"])
            for b in blocks:
                writer.writerow([work_id, b.blockId, b.blockType, b.blockText,
                                 "" if b.titleLevel is None else b.titleLevel, b.blockSeq])

    def expired(self):
        cutoff = time.time() - self.retention_seconds
        for root in self.runs_dir.iterdir():
            if root.is_symlink() or not root.is_dir():
                continue
            state = read_json(root / "state.json") or {}
            if state.get("status") in TERMINAL and state.get("finishedAt", cutoff) < cutoff:
                yield root

    @staticmethod
    def detach(root: Path) -> Path | None:
        # Rename under the same lock as resume validation. Recursive deletion can then
        # proceed without blocking unrelated runs. Retry failed removals on the next sweep.
        if root.name.startswith(".expired-"):
            return root
        try:
            return root.rename(root.with_name(".expired-" + root.name))
        except OSError:
            return None

    def resume_source(self, req: RunRequest) -> Path | None:
        previous_id = req.resumeEngineRunId
        if not previous_id or not previous_id.isalnum():
            return None
        prev_dir = self.run_dir(previous_id)
        state = read_json(prev_dir / "state.json")
        if not state:
            return None
        if state.get("status") not in TERMINAL:
            raise RunConflict("Previous run is active or unavailable")
        if state.get("runId") not in (None, req.runId) or state.get("workId") not in (None, req.workId):
            raise RunConflict("Previous run belongs to another task")
        # Earlier engines did not identify the logical task and used a different fingerprint.
        return prev_dir if state.get("runId") is not None else None

    @staticmethod
    def copy_resume(prev_dir: Path, target_dir: Path):
        # Copy reservations even when the new input invalidates all stage checkpoints.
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

    @staticmethod
    def available_artifact(root: Path, name: str, state: dict, active: bool) -> Path | None:
        if name == "result.json":
            if state.get("status") != "SUCCEEDED":
                return None
        elif name != "input.csv":
            if active or state.get("status") not in TERMINAL:
                return None
            if name == "worker.log" and not state.get("logReady", "runId" not in state):
                return None
        path = (root / ARTIFACT_PATHS[name]).resolve()
        return path if path.is_relative_to(root) and path.is_file() else None

    def artifacts(self, root: Path, state: dict, active: bool):
        items = []
        for name in ARTIFACT_PATHS:
            path = self.available_artifact(root, name, state, active)
            if path is not None:
                items.append({"name": name, "sizeBytes": path.stat().st_size, "sha256": sha(path)})
        return items
