from __future__ import annotations

import json
import os
import queue
import selectors
import subprocess
import sys
import time
from pathlib import Path

from .run_files import atomic_json

WORKER_ENV = ("PATH", "LANG", "LC_ALL", "SSL_CERT_FILE", "REQUESTS_CA_BUNDLE")
BASE_DIR = Path(__file__).resolve().parents[1]


class ProcessWorker:
    def __init__(self):
        self.process = None

    def _start(self):
        env = {key: os.environ[key] for key in WORKER_ENV if key in os.environ}
        env.update(dict.fromkeys(("OPENBLAS_NUM_THREADS", "OMP_NUM_THREADS",
                                 "MKL_NUM_THREADS", "NUMEXPR_NUM_THREADS"), "2"))
        env.update(PYTHONUNBUFFERED="1", PYTHONDONTWRITEBYTECODE="1")
        self.process = subprocess.Popen(
            [sys.executable, "-m", "engine.worker", str(os.getpid())], cwd=BASE_DIR, env=env,
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
        )

    def run(self, task, cancel, timeout):
        if self.process is None or self.process.poll() is not None:
            self.close()
            self._start()
        process = self.process
        process.stdin.write(json.dumps(task).encode() + b"\n")
        process.stdin.flush()
        deadline = time.monotonic() + timeout
        with selectors.DefaultSelector() as selector:
            selector.register(process.stdout, selectors.EVENT_READ)
            while not cancel.is_set() and time.monotonic() < deadline:
                if selector.select(timeout=min(0.1, max(0, deadline - time.monotonic()))):
                    reply = process.stdout.readline()
                    if reply:
                        return int(reply)
                    return self.fail(task, "WORKER_EXITED")
        return self.fail(task, "TASK_CANCELLED" if cancel.is_set() else "EXECUTION_TIMEOUT")

    def fail(self, task, code):
        self.close()
        atomic_json(Path(task["root"]) / "error.json", {"message": code})
        return 2

    def close(self):
        process = self.process
        if process is None:
            return
        self.process = None
        try:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=0.5)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
        finally:
            process.stdin.close()
            process.stdout.close()


class ProcessWorkers:
    def __init__(self, size, mode, timeout):
        if mode not in ("pool", "subprocess"):
            raise ValueError("CAUSAL_ENGINE_WORKER_MODE must be pool or subprocess")
        self.resident = mode == "pool"
        self.timeout = timeout
        self.idle = queue.SimpleQueue()
        self.workers = [ProcessWorker() for _ in range(size)]
        for worker in self.workers:
            self.idle.put(worker)

    def run(self, task, cancel):
        worker = self.idle.get()
        try:
            if cancel.is_set():
                return 1
            code = worker.run(task, cancel, self.timeout)
            if code == 2 or not self.resident:
                worker.close()
            return code
        except BaseException:
            worker.close()
            raise
        finally:
            self.idle.put(worker)

    def close(self):
        for worker in self.workers:
            worker.close()
