"""Start, check and stop the VLM, MinerU workers and Router in dependency order."""
import os
from pathlib import Path
import signal
import subprocess
import sys
from tempfile import TemporaryDirectory
import time

from .deployment import Config, READY, ROUTER, VLM
from .patches import Options, verify
from .probe import models_ready, router_ready, worker_ready
from .sample import parse_sample


class StopRequested(Exception):
    pass


class Supervisor:
    def __init__(self, config):
        self.config = config
        self.children = []
        self.stop_signal = None

    def request_stop(self, number, _frame):
        self.stop_signal = number

    def check(self):
        if self.stop_signal:
            raise StopRequested()
        for role, child in self.children:
            if (code := child.poll()) is not None:
                raise RuntimeError(f"MinerU {role} exited unexpectedly with status {code}")

    def start(self, role, command, directory):
        self.check()
        directory.mkdir(parents=True)
        env = dict(os.environ, TMPDIR=str(directory), PYTHONDONTWRITEBYTECODE="1")
        child = subprocess.Popen([sys.executable, "-m", f"{__package__}.start", role, *command],
                                 env=env, start_new_session=True)
        self.children.append((role, child))

    def wait_ready(self, description, probe, deadline):
        last = None
        while time.monotonic() < deadline:
            self.check()
            try:
                if probe():
                    self.check()
                    return
            except (OSError, ValueError, TypeError, AttributeError) as error:
                last = error
            time.sleep(0.5)
        raise TimeoutError(f"{description} failed readiness: {last or 'capabilities unavailable'}")

    def serve(self, directory):
        deadline = time.monotonic() + self.config.startup_seconds
        self.start("vlm", self.config.vlm, directory / "vlm")
        self.wait_ready("VLM model discovery", lambda: models_ready(VLM), deadline)
        for worker in self.config.workers:
            self.start("worker", worker.command, worker.directory)
            self.wait_ready(worker.url, lambda: worker_ready(worker), deadline)
        self.start("router", self.config.router, directory / "router")
        self.wait_ready("Router", lambda: router_ready(ROUTER, len(self.config.workers)), deadline)
        if self.config.sample:
            parse_sample(ROUTER, self.config.sample, directory / "sample.zip",
                         timeout=deadline - time.monotonic(), check=self.check)
        self.check()
        READY.touch()
        while True:
            self.check()
            time.sleep(0.5)

    def close(self):
        READY.unlink(missing_ok=True)
        if self.children and self.children[-1][0] == "router":
            # Close the listener first so it stops accepting new tasks.
            router = self.children[-1][1]
            forward(router, self.stop_signal or signal.SIGTERM)
            try:
                router.wait(timeout=3)
            except subprocess.TimeoutExpired:
                forward(router, signal.SIGKILL)
        for _, child in reversed(self.children):
            forward(child, self.stop_signal or signal.SIGTERM)
        deadline = time.monotonic() + 10
        for _, child in reversed(self.children):
            try:
                child.wait(timeout=max(0, deadline - time.monotonic()))
            except subprocess.TimeoutExpired:
                forward(child, signal.SIGKILL)
        for _, child in reversed(self.children):
            forward(child, signal.SIGKILL)
            child.wait()


def forward(child, number):
    try:
        os.killpg(child.pid, number)
    except ProcessLookupError:
        pass


def main():
    READY.unlink(missing_ok=True)
    verify(Options.read(os.environ), os.environ.get("MINERU_PATCH_FINGERPRINT", ""))
    with TemporaryDirectory(prefix="paperflow-mineru-") as root:
        directory = Path(root)
        supervisor = Supervisor(Config.read(os.environ, directory))
        for number in (signal.SIGTERM, signal.SIGINT):
            signal.signal(number, supervisor.request_stop)
        try:
            supervisor.serve(directory)
        except StopRequested:
            pass
        finally:
            supervisor.close()


if __name__ == "__main__":
    main()
