"""Worker protocol. Each process runs one request at a time and owns its temporary output streams."""
from __future__ import annotations

import json
import os
import sys
import threading
import time
import traceback
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

from .platform_entry import execute
from .run_files import atomic_json, redact
from .task import ClientCleanupFailed


class CancelFile:
    def __init__(self, path):
        self.path = path

    def is_set(self):
        return self.path.exists()

    def wait(self, seconds):
        deadline = time.monotonic() + seconds
        while not self.is_set():
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                return False
            time.sleep(min(remaining, 0.05))
        return True


def run_task(task):
    root = Path(task["root"])
    secrets = task["secrets"]
    with (root / "worker.log").open("w", encoding="utf-8", buffering=1) as log:
        with redirect_stdout(log), redirect_stderr(log):
            print(f"Worker PID {os.getpid()}")
            try:
                execute(task["config"], root, task["work"], task["mode"], task["maxCalls"],
                        secrets=secrets, cancel=CancelFile(root / ".cancel"))
                return 0
            except Exception as exc:
                values = tuple(secrets.values())
                log.write(redact(traceback.format_exc(), values))
                atomic_json(root / "error.json", {
                    "errorType": type(exc).__name__,
                    "message": redact(str(exc), values)[:500],
                })
                return 2 if isinstance(exc, ClientCleanupFailed) else 1


def exit_if_orphaned(parent):
    while os.getppid() == parent:
        time.sleep(0.1)
    os._exit(1)


def main():
    parent = int(sys.argv[1])
    threading.Thread(target=exit_if_orphaned, args=(parent,), daemon=True).start()
    for message in sys.stdin:
        code = run_task(json.loads(message))
        print(code, flush=True)
        if code == 2:
            break


if __name__ == "__main__":
    main()
