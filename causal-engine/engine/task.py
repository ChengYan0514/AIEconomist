from __future__ import annotations

import json
import threading
from contextlib import ExitStack
from pathlib import Path
from types import SimpleNamespace

from openai import APIConnectionError

from .provider_compat import ChatCompatAdapter, EmbeddingCompatAdapter, _error_status
from .run_files import atomic_json, redact
from .scripts.common import extract_token_usage, get_openai_client


class CallLimit(RuntimeError):
    pass


class TaskCancelled(RuntimeError):
    pass


class ClientCleanupFailed(RuntimeError):
    pass


class CallBudget:
    def __init__(self, maximum, root, warmup_limit=2000, cancel=None):
        self.maximum = maximum
        self.warmup_limit = warmup_limit
        self.path = Path(root) / "usage.json"
        self.cancel = cancel or threading.Event()
        self.lock = threading.Lock()
        self.usage = {"calls": 0, "tokens": 0, "modelVersions": [], "warmupCalls": 0, "warmupTokens": 0}
        if self.path.exists():
            self.usage.update(json.loads(self.path.read_text(encoding="utf-8")))
        self._save()

    def _save(self):
        atomic_json(self.path, self.usage, durable=True)

    def check_cancel(self):
        if self.cancel.is_set():
            raise TaskCancelled("TASK_CANCELLED")

    def reserve(self, warmup):
        with self.lock:
            self.check_cancel()
            if self.usage["calls"] >= self.maximum:
                raise CallLimit("MODEL_CALL_BUDGET_EXCEEDED")
            if warmup and self.usage["warmupCalls"] >= self.warmup_limit:
                raise CallLimit("STW_WARMUP_BUDGET_EXCEEDED")
            self.usage["calls"] += 1
            if warmup:
                self.usage["warmupCalls"] += 1
            self._save()

    def _record(self, result, warmup, secrets):
        usage = extract_token_usage(result) or {}
        tokens = usage.get("total_tokens", 0)
        model = redact(str(getattr(result, "model", "") or ""), secrets)
        with self.lock:
            self.usage["tokens"] += tokens
            if warmup:
                self.usage["warmupTokens"] += tokens
            if model:
                self.usage["modelVersions"] = sorted({*self.usage["modelVersions"], model})
            self._save()

    def request(self, create, prepare, downgrade, *, warmup=False, secrets=()):
        transient = 0
        for _ in range(8):  # bounds compatibility changes as well as transient attempts
            kw = prepare()
            self.reserve(warmup)
            try:
                result = create(**kw)
            except Exception as exc:
                status = _error_status(exc)
                if status in (400, 422) and downgrade(exc, kw):
                    continue
                if status == 429:
                    code = "MODEL_RATE_LIMIT"
                elif isinstance(exc, (APIConnectionError, ConnectionError, TimeoutError)) or (
                    status is not None and (status >= 500 or status == 408)
                ):
                    code = "MODEL_TRANSIENT_ERROR"
                elif status is not None and 400 <= status < 500:
                    raise RuntimeError(f"MODEL_PARAMETER_ERROR: HTTP {status}") from None
                else:
                    raise RuntimeError("MODEL_CALL_FAILED") from None
                transient += 1
                if transient >= 3:
                    raise RuntimeError(code) from None
                self.cancel.wait(0.25 * 2 ** (transient - 1))
            else:
                self._record(result, warmup, secrets)
                return result
        raise RuntimeError("MODEL_COMPATIBILITY_EXHAUSTED")

    def wrap(self, client, chat_adapter=None, embedding_adapter=None, secrets=()):
        def chat(**kw):
            def prepare():
                nonlocal expect_json, expect_array
                if chat_adapter is None:
                    return kw
                prepared, expect_json, expect_array = chat_adapter.prepare(kw)
                return prepared

            expect_json = expect_array = False
            response = self.request(client.chat.completions.create, prepare,
                                    chat_adapter.downgrade_on_error if chat_adapter else no_downgrade,
                                    secrets=secrets)
            if response.choices and response.choices[0].message.content:
                message = response.choices[0].message
                if secrets:
                    message.content = redact(message.content, secrets)
            return chat_adapter.normalize_response(response, expect_json, expect_array) if chat_adapter else response

        def embed(*, warmup=False, **kw):
            def send(raw):
                return self.request(client.embeddings.create, lambda: adapter.prepare(raw),
                                    adapter.retry_or_split, warmup=warmup, secrets=secrets)

            adapter = embedding_adapter or EmbeddingCompatAdapter()
            return adapter.invoke(send, kw, managed=True)

        return SimpleNamespace(chat=SimpleNamespace(completions=SimpleNamespace(create=chat)),
                               embeddings=SimpleNamespace(create=embed))


def no_downgrade(error, sent):
    return False


class TaskContext:
    def __init__(self, config, root, budget, factory, secrets):
        self.config = config
        self.root = root
        self.budget = budget
        self.factory = factory
        self.secrets = secrets or {}
        self.clients = {}
        self.cleanup = ExitStack()

    def client(self, kind):
        if kind not in self.clients:
            cfg = self.config["models"][kind]
            raw = (self.factory(self.config, kind) if self.factory else
                   get_openai_client(self.config, kind, self.secrets.get(cfg.get("api_key_env", "OPENAI_API_KEY"))))
            if hasattr(raw, "close"):
                self.cleanup.callback(raw.close)
            chat = ChatCompatAdapter(cfg.get("compat"), cfg.get("extra_body")) if kind == "chat" else None
            embedding = EmbeddingCompatAdapter(cfg.get("compat")) if kind == "embedding" else None
            self.clients[kind] = self.budget.wrap(raw, chat, embedding, tuple(self.secrets.values()))
        return self.clients[kind]

    def close(self):
        try:
            self.cleanup.close()
        except Exception as exc:
            raise ClientCleanupFailed("WORKER_CLEANUP_FAILED") from exc
