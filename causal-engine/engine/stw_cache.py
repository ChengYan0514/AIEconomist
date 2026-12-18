from __future__ import annotations

import fcntl
import hashlib
import json
import os
import tempfile
from pathlib import Path

import numpy as np
from sklearn.preprocessing import normalize

DTYPE = np.dtype("<f4")
NORMALIZATION_VERSION = "sklearn-l2-float32-v1"


def matrix_key(stw_hash, terms, model, dimension):
    identity = {
        "stwSha256": stw_hash,
        "terms": terms,
        "model": model["model"],
        "endpoint": model.get("base_url", "").strip().rstrip("/"),
        "serviceVersion": model.get("service_version"),
        "dimension": dimension,
        "normalization": NORMALIZATION_VERSION,
    }
    return hashlib.sha256(json.dumps(identity, sort_keys=True).encode()).hexdigest()


def validate(matrix, shape, *, reject_zero=True):
    if matrix.shape != shape:
        raise ValueError("Unexpected embedding dimensions")
    for offset in range(0, len(matrix), 512):
        batch = matrix[offset:offset + 512]
        norms = np.linalg.norm(batch, axis=1)
        if not np.isfinite(norms).all() or (reject_zero and np.any(norms == 0)):
            raise ValueError("Invalid embedding rows")


def load_matrix(directory, key, shape, fill, budget):
    directory = Path(directory)
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"{key}.f32"
    with (directory / f"{key}.lock").open("a") as lock:
        while True:
            budget.check_cancel()
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                budget.cancel.wait(0.1)
        try:
            return read_matrix(path, shape)
        except (OSError, ValueError):
            for abandoned in directory.glob(f".{key}.*"):
                abandoned.unlink()
            return build_matrix(path, shape, fill, budget)


def read_matrix(path, shape):
    if path.stat().st_size != shape[0] * shape[1] * DTYPE.itemsize:
        raise ValueError("Invalid STW matrix file size")
    matrix = np.memmap(path, dtype=DTYPE, mode="r", shape=shape)
    validate(matrix, shape)
    return matrix


def build_matrix(path, shape, fill, budget):
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix=f".{path.stem}.", delete=False) as out:
        temp = Path(out.name)
        try:
            rows = 0
            for batch in fill():
                validate(batch, (len(batch), shape[1]))
                normalize(batch).astype(DTYPE, copy=False).tofile(out)
                rows += len(batch)
            if rows != shape[0]:
                raise ValueError("Incomplete STW matrix")
            out.flush()
            os.fsync(out.fileno())
            budget.check_cancel()
            temp.replace(path)
        finally:
            temp.unlink(missing_ok=True)
    return read_matrix(path, shape)
