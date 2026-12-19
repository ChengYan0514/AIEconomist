"""Invoke a worker and translate its sanitized output into a run outcome."""
from __future__ import annotations

import inspect
from pathlib import Path

from .run_files import redact
from .run_state import read_json


def execute_task(root, task, workers, cancel, executor_fn):
    if executor_fn is None:
        code = workers.run(task, cancel)
    else:
        args = (root.name, root, Path(task["config"]), task["work"], task["mode"], task["maxCalls"])
        if len(inspect.signature(executor_fn).parameters) >= 7:
            args += (task["secrets"],)
        code = executor_fn(*args)
    for name in ("worker.log", "error.json"):
        _redact_file(root / name, task["secrets"].values())
    if code == 0 and (root / "result.json").is_file():
        return {"status": "SUCCEEDED", "stage": "DONE"}
    error = read_json(root / "error.json") or {}
    message = error.get("message") or "算法执行失败，请下载 worker.log 查看详情"
    return {"status": "FAILED", "errorCode": _classify_error(message), "errorMessage": message}


def _redact_file(path: Path, secrets) -> None:
    if path.is_file():
        text = path.read_text(encoding="utf-8", errors="replace")
        sanitized = redact(text, secrets)
        if sanitized != text:
            path.write_text(sanitized, encoding="utf-8")


def _classify_error(message: str) -> str:
    code = message.partition(":")[0]
    if code.startswith("MODEL_") or code in {"CONFIG_CHANGED", "CHECKPOINT_CHANGED", "INPUT_CHANGED",
                                            "STW_WARMUP_BUDGET_EXCEEDED", "EXECUTION_TIMEOUT",
                                            "WORKER_EXITED", "WORKER_CLEANUP_FAILED"}:
        return code
    return "ALGORITHM_FAILED"
