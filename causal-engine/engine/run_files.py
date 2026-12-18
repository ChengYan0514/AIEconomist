from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path

ALGORITHM_REVISION = "6f822017cb513604c4a9b778b13f75697bafead2-phase-g"


def sha(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as handle:
        for chunk in iter(lambda: handle.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def atomic_json(path, value, durable=False):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    with tmp.open("w", encoding="utf-8") as handle:
        json.dump(value, handle, ensure_ascii=False, sort_keys=True)
        if durable:
            handle.flush()
            os.fsync(handle.fileno())
    tmp.replace(path)
    if durable:
        fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


def redact(text, secrets):
    for secret in sorted(set(secrets), key=len, reverse=True):
        if secret and secret != "EMPTY":
            text = text.replace(secret, "[REDACTED]")
    return text
