"""Check MinerU capabilities and Router registration after startup."""
import json
import os
from urllib.request import urlopen

from .deployment import Config, READY, ROUTER, VLM


def fetch_json(url):
    with urlopen(url, timeout=2) as response:
        body = response.read(256 * 1024 + 1)
        if len(body) > 256 * 1024:
            raise ValueError(f"Response too large from {url}")
        return json.loads(body)


def models_ready(base, fetch=fetch_json):
    return any(model.get("id") for model in fetch(base + "/v1/models").get("data", []))


def parser_ready(base, fetch=fetch_json):
    health = fetch(base + "/v1/health")
    features = health.get("features", {})
    return (health.get("status") == "ok"
            and "upload" in features.get("sources", [])
            and "default" in features.get("task_output_formats", [])
            and models_ready(base, fetch)
            and any(tier.get("id") for tier in fetch(base + "/v1/tiers").get("data", [])))


def capacity(base, fetch):
    return fetch(base + "/v1/usage").get("limits", {}).get("max_concurrent_jobs", 0)


def worker_ready(worker, fetch=fetch_json):
    return parser_ready(worker.url, fetch) and capacity(worker.url, fetch) == worker.concurrency


def router_ready(base, worker_count, fetch=fetch_json):
    # 4.1.3-v2 counts each healthy remote upstream as one in Router usage.
    return parser_ready(base, fetch) and capacity(base, fetch) == worker_count


def main():
    config = Config.read(os.environ)
    try:
        ready = (READY.is_file() and models_ready(VLM)
                 and router_ready(ROUTER, len(config.workers))
                 and all(worker_ready(worker) for worker in config.workers))
    except (OSError, ValueError, TypeError, AttributeError) as error:
        raise SystemExit(f"MinerU readiness check failed: {error}") from error
    if not ready:
        raise SystemExit("MinerU VLM, workers or Router are not ready")


if __name__ == "__main__":
    main()
