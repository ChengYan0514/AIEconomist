"""Deployment settings for the MinerU 4.1.3-v2 image."""
from dataclasses import dataclass
from pathlib import Path

VLM = "http://127.0.0.1:30000"
ROUTER = "http://127.0.0.1:8000"
READY = Path("/tmp/paperflow-mineru-ready")


def bounded(env, name, default, maximum):
    raw = env.get(name, str(default))
    if not raw.isdecimal() or not 1 <= int(raw) <= maximum:
        raise ValueError(f"{name} must be between 1 and {maximum}")
    return int(raw)


@dataclass(frozen=True)
class Worker:
    port: int
    directory: Path
    concurrency: int

    @property
    def url(self):
        return f"http://127.0.0.1:{self.port}"

    @property
    def command(self):
        return ["mineru-kit", "api-server", "--host", "127.0.0.1", "--port", str(self.port),
                "--vlm-server-url", VLM, "--upload-dir", str(self.directory / "uploads"),
                "--preload-models", "--concurrency", str(self.concurrency)]


@dataclass(frozen=True)
class Config:
    workers: tuple[Worker, ...]
    startup_seconds: int
    sample: Path | None

    @classmethod
    def read(cls, env, directory=Path("/tmp/paperflow-mineru")):
        count = bounded(env, "MINERU_WORKERS", 1, 12)
        concurrency = bounded(env, "MINERU_WORKER_CONCURRENCY", 1, 2)
        startup = bounded(env, "MINERU_STARTUP_SECONDS", 600, 3600)
        sample = env.get("MINERU_SAMPLE_PDF", "")
        workers = tuple(Worker(30101 + index, directory / f"worker-{index + 1}", concurrency)
                        for index in range(count))
        return cls(workers, startup, Path(sample) if sample else None)

    @property
    def vlm(self):
        return ["mineru-kit", "vlm-server", "--engine", "vllm", "--host", "127.0.0.1", "--port", "30000"]

    @property
    def router(self):
        command = ["mineru-router", "--host", "0.0.0.0", "--port", "8000", "--local-gpus", "none"]
        for worker in self.workers:
            command.extend(["--upstream-url", worker.url])
        return command
