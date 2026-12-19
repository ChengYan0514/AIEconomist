"""Deployment settings and ASGI entry point for the causal engine."""
from __future__ import annotations

import os
from pathlib import Path

from fastapi import FastAPI

from engine.provider_compat import resolve_thinking_extra_body
from engine.run_api import create_api
from engine.run_config import (
    BlockInput,
    ChatModelOverride,
    EmbeddingModelOverride,
    ModelConfigOverride,
    RunRequest,
)
from engine.run_config import (
    load_effective_config as _load_effective_config,
)
from engine.run_manager import RunManager

__all__ = [
    "BlockInput",
    "ChatModelOverride",
    "EmbeddingModelOverride",
    "ModelConfigOverride",
    "RunManager",
    "RunRequest",
    "_load_effective_config",
    "app",
    "create_app",
    "resolve_thinking_extra_body",
]

BASE_DIR = Path(__file__).resolve().parent
WORK_DIR = Path(os.environ.get("CAUSAL_ENGINE_WORK_DIR", BASE_DIR / "var")).resolve()
PROFILE_VERSION = os.environ.get("CAUSAL_PROFILE_VERSION", "1")
MAX_WORKERS = max(1, int(os.environ.get("CAUSAL_ENGINE_MAX_WORKERS", "2")))
RETENTION_SECONDS = max(3600, int(os.environ.get("CAUSAL_ENGINE_RETENTION_HOURS", "168")) * 3600)
WORKER_MODE = os.environ.get("CAUSAL_ENGINE_WORKER_MODE", "pool")
TASK_TIMEOUT = max(1, int(os.environ.get("CAUSAL_ENGINE_TASK_TIMEOUT_SECONDS", "3600")))


def create_app(manager: RunManager | None = None) -> FastAPI:
    manager = manager or RunManager(
        WORK_DIR, mode=WORKER_MODE, max_workers=MAX_WORKERS, timeout=TASK_TIMEOUT,
        retention_seconds=RETENTION_SECONDS,
    )
    return create_api(manager, PROFILE_VERSION)


app = create_app()
