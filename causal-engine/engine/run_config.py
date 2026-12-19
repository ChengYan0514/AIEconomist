"""Per-run request, model overrides and worker payload."""
from __future__ import annotations

import os
from pathlib import Path
from typing import Any

import yaml
from pydantic import BaseModel, Field

from .provider_compat import (
    resolve_chat_compat,
    resolve_embedding_compat,
    resolve_thinking_extra_body,
)

ENGINE_DIR = Path(__file__).resolve().parent
CONFIG_TEMPLATE = Path(os.environ.get("CAUSAL_ENGINE_CONFIG", ENGINE_DIR / "config.yaml")).resolve()
DEFAULT_MAX_CALLS = int(os.environ.get("CAUSAL_MAX_CALLS", "2000"))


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


def load_effective_config(model_override: ModelConfigOverride | None = None) -> dict[str, Any]:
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


def prepare_task(root: Path, req: RunRequest) -> dict[str, Any]:
    config = root / "runtime_config.yaml"
    config.write_text(yaml.safe_dump(load_effective_config(req.modelConfig)), encoding="utf-8")
    return {
        "root": str(root), "config": str(config), "work": req.workId,
        "mode": "STANDARDIZED" if req.ingestionMode == "STANDARDIZED" else "PR_COMPAT",
        "maxCalls": req.maxCalls, "secrets": _resolve_secret_env(req.modelConfig),
    }
