import json
import os
import re
import signal
import tempfile
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch

from engine.process_workers import ProcessWorkers
from engine.task import ClientCleanupFailed
from engine.worker import run_task

from fastapi.testclient import TestClient

from app import BlockInput, ChatModelOverride, ModelConfigOverride, RunManager, RunRequest, create_app

TERMINAL = {"SUCCEEDED", "FAILED", "CANCELLED"}


def wait_for(action, timeout=12):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = action()
        if value:
            return value
        time.sleep(0.02)
    raise AssertionError("Timed out waiting for test condition")


class ModelServer:
    def __init__(self):
        self.received = {}
        self.blocked = {}

        class Handler(BaseHTTPRequestHandler):
            def do_POST(handler):
                body = json.loads(handler.rfile.read(int(handler.headers["Content-Length"])))
                model = body["model"]
                self.received[model] = (handler.path, handler.headers.get("Authorization"), body)
                if model in self.blocked:
                    self.blocked[model].wait(12)
                status = 401 if model == "reject" else 200
                output = {
                    "id": "test", "model": model, "object": "chat.completion",
                    "choices": [{"index": 0, "message": {"role": "assistant", "content": '{"edges":[]}'},
                                 "finish_reason": "stop"}],
                    "usage": {"total_tokens": 7, "prompt_tokens": 5, "completion_tokens": 2},
                }
                payload = json.dumps(output).encode()
                handler.send_response(status)
                handler.send_header("Content-Type", "application/json")
                handler.send_header("Content-Length", str(len(payload)))
                handler.end_headers()
                try:
                    handler.wfile.write(payload)
                except (BrokenPipeError, ConnectionResetError):
                    pass

            def log_message(self, *args):
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def block(self, model):
        self.blocked[model] = threading.Event()

    def close(self):
        for event in self.blocked.values():
            event.set()
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()

    def request(self, model, *, limit=8, resume=None):
        base = f"http://127.0.0.1:{self.server.server_port}/{model}/v1"
        return RunRequest(
            runId=f"task-{model}", workId=f"W-{model}", maxCalls=limit, resumeEngineRunId=resume,
            blocks=[BlockInput(blockId="b1", blockType="text", blockText=f"Input exclusively for {model}.", blockSeq=0)],
            modelConfig=ModelConfigOverride(chat=ChatModelOverride(
                baseUrl=base, model=model, apiKey=f"unique-credential-{model}", thinkingStyle="NONE")),
        )


class WorkerExecutionTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.work = Path(tmp.name)
        self.provider = ModelServer()
        self.addCleanup(self.provider.close)

    def manager(self, **options):
        manager = RunManager(self.work, **options)
        self.addCleanup(manager.close)
        return manager

    def terminal(self, manager, engine_id):
        def get_terminal():
            state = manager.status(engine_id)
            return state if state["status"] in TERMINAL else None

        return wait_for(get_terminal)

    def pid(self, engine_id):
        log = self.work / "runs" / engine_id / "worker.log"

        def read():
            return re.search(r"Worker PID (\d+)", log.read_text()) if log.exists() else None

        return int(wait_for(read).group(1))

    def test_two_workers_isolate_papers_credentials_cancellation_and_resumed_budget(self):
        manager = self.manager(mode="pool", max_workers=2)
        self.provider.block("alpha")
        self.provider.block("beta")
        alpha = manager.submit(self.provider.request("alpha", limit=1))
        beta = manager.submit(self.provider.request("beta"))
        wait_for(lambda: len(self.provider.received) == 2)
        self.assertNotEqual(self.pid(alpha), self.pid(beta))
        for name in ("alpha", "beta"):
            path, auth, body = self.provider.received[name]
            self.assertEqual(path, f"/{name}/v1/chat/completions")
            self.assertEqual(auth, f"Bearer unique-credential-{name}")
            self.assertIn(f"Input exclusively for {name}.", body["messages"][1]["content"])
        self.assertEqual(manager.status(alpha)["usage"]["calls"], 1)
        self.assertEqual(manager.cancel(alpha)["status"], "CANCELLED")
        self.provider.blocked["beta"].set()
        done = self.terminal(manager, beta)
        self.assertEqual((done["result"]["workId"], done["usage"]["calls"], done["usage"]["tokens"]), ("W-beta", 1, 7))
        self.assertNotIn("result.json", {item["name"] for item in manager.artifacts(alpha)})
        wait_for(lambda: any(item["name"] == "worker.log" for item in manager.artifacts(alpha)))
        resumed = manager.submit(self.provider.request("alpha", limit=1, resume=alpha))
        failed = self.terminal(manager, resumed)
        self.assertEqual((failed["status"], failed["errorCode"]), ("FAILED", "MODEL_CALL_BUDGET_EXCEEDED"))
        self.assertEqual(failed["usage"]["calls"], 1)
        self.assertEqual(failed["usage"]["tokens"], 0)
        raw = manager.artifact_path(beta, "stage1_raw_responses.jsonl").read_text()
        self.assertNotIn("unique-credential", raw)
        self.assertNotIn("alpha", raw)
        self.assertNotIn("alpha", manager.artifact_path(beta, "worker.log").read_text())

    def test_pool_reuses_successful_process_and_subprocess_mode_does_not(self):
        for mode in ("pool", "subprocess"):
            with self.subTest(mode=mode):
                manager = self.manager(mode=mode, max_workers=1)
                first = manager.submit(self.provider.request(f"{mode}-one"))
                self.assertEqual(self.terminal(manager, first)["status"], "SUCCEEDED")
                second = manager.submit(self.provider.request(f"{mode}-two"))
                self.assertEqual(self.terminal(manager, second)["status"], "SUCCEEDED")
                self.assertEqual(self.pid(first) == self.pid(second), mode == "pool")
                self.assertEqual(manager.status(second)["usage"]["modelVersions"], [f"{mode}-two"])

    def test_timeout_and_worker_exit_recycle_only_that_process(self):
        manager = self.manager(mode="pool", max_workers=1, timeout=3)
        self.provider.block("slow")
        slow = manager.submit(self.provider.request("slow"))
        wait_for(lambda: "slow" in self.provider.received)
        timed_out = self.terminal(manager, slow)
        self.assertEqual(timed_out["errorCode"], "EXECUTION_TIMEOUT")
        self.assertEqual(timed_out["usage"]["calls"], 1)
        self.provider.block("crash")
        crash = manager.submit(self.provider.request("crash"))
        wait_for(lambda: "crash" in self.provider.received)
        self.assertNotEqual(self.pid(slow), self.pid(crash))
        os.kill(self.pid(crash), signal.SIGKILL)
        crashed = self.terminal(manager, crash)
        self.assertEqual(crashed["errorCode"], "WORKER_EXITED")
        self.assertEqual(crashed["usage"]["calls"], 1)
        result = manager.submit(self.provider.request("after-crash"))
        self.assertEqual(self.terminal(manager, result)["status"], "SUCCEEDED")
        self.assertNotEqual(self.pid(crash), self.pid(result))

    def test_cleanup_failure_requests_worker_recycle(self):
        workers = ProcessWorkers(1, "pool", 3)
        self.addCleanup(workers.close)
        worker = workers.workers[0]
        task = {"root": str(self.work), "config": "test", "work": "W-cleanup", "mode": "PR_COMPAT",
                "maxCalls": 1, "secrets": {}}
        with patch("engine.worker.execute", side_effect=ClientCleanupFailed("WORKER_CLEANUP_FAILED")):
            with patch.object(worker, "run", side_effect=lambda job, *_: run_task(job)):
                with patch.object(worker, "close") as close:
                    self.assertEqual(workers.run(task, threading.Event()), 2)
                    close.assert_called_once()
        self.assertEqual(json.loads((self.work / "error.json").read_text())["message"], "WORKER_CLEANUP_FAILED")

    def test_invalid_credential_cannot_spill_into_next_task(self):
        manager = self.manager(mode="pool", max_workers=1)
        rejected = manager.submit(self.provider.request("reject"))
        denied = self.terminal(manager, rejected)
        self.assertEqual(denied["errorCode"], "MODEL_PARAMETER_ERROR")
        self.assertEqual(denied["usage"]["calls"], 1)
        next_task = manager.submit(self.provider.request("valid"))
        self.assertEqual(self.terminal(manager, next_task)["status"], "SUCCEEDED")
        self.assertEqual(self.provider.received["valid"][1], "Bearer unique-credential-valid")
        self.assertNotIn("unique-credential-reject", manager.artifact_path(rejected, "worker.log").read_text())


class EventTransportTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.release = threading.Event()

        def execute(engine_id, root, config, work, mode, limit):
            self.release.wait(4)
            error = work == "W-error"
            path = root / ("error.json" if error else "result.json")
            path.write_text(json.dumps({"message": "MODEL_RATE_LIMIT"} if error else {"workId": work}))
            return 1 if error else 0

        self.manager = RunManager(Path(work.name), executor_fn=execute)
        self.addCleanup(self.manager.close)
        self.addCleanup(self.release.set)
        self.client = TestClient(create_app(self.manager))
        self.addCleanup(self.client.close)

    def submit(self, work):
        created = self.client.post("/v1/runs", json={"runId": work, "workId": work, "blocks": []})
        return created.json()["engineRunId"]

    def test_replay_header_has_priority_and_terminal_events_close_stream(self):
        for work, event, status in (("W-success", "terminal", "SUCCEEDED"), ("W-error", "error", "FAILED"),
                                    ("W-cancel", "cancelled", "CANCELLED")):
            with self.subTest(work=work):
                self.release.clear()
                run = self.submit(work)
                path = f"/v1/runs/{run}"
                if work == "W-cancel":
                    self.client.delete(path)
                self.release.set()
                wait_for(lambda: self.manager.status(run)["status"] == status)
                all_events = self.client.get(path + "/events?cursor=0")
                ids = [int(x) for x in re.findall(r"^id: (\d+)$", all_events.text, re.MULTILINE)]
                self.assertEqual(all_events.status_code, 200)
                self.assertEqual(ids, sorted(set(ids)))
                self.assertIn(f"event: {event}\n", all_events.text)
                self.assertIn(f'"status":"{status}"', all_events.text)
                self.assertNotIn('"result":', all_events.text)
                replay = self.client.get(path + "/events?cursor=999", headers={"Last-Event-ID": str(ids[-2])})
                self.assertEqual(replay.status_code, 200)
                self.assertEqual(re.findall(r"^id: (\d+)$", replay.text, re.MULTILINE), [str(ids[-1])])
                self.assertEqual(self.client.get(path + "/events?cursor=999").status_code, 409)
                self.assertEqual(self.client.get(path + "/events?cursor=-1").status_code, 400)

    def test_heartbeat_progress_coalescing_and_missing_history(self):
        run = self.submit("W-heartbeat")
        path = f"/v1/runs/{run}/events"
        root = self.manager.runs_dir / run
        wait_for(lambda: self.manager.status(run)["status"] == "RUNNING")
        with patch("engine.run_events.HISTORY_SIZE", 3):
            for phase in ("STAGE0", "STAGE1", "NORMALIZE", "MAP"):
                (root / "progress.json").write_text(json.dumps({"phase": phase}))
                self.manager.event_replay(run, None)
                self.manager.event_replay(run, None)
            self.assertEqual(self.client.get(path + "?cursor=1").status_code, 409)
        with patch("engine.run_events.HEARTBEAT_SECONDS", 0.04), patch("engine.run_events.PROGRESS_SECONDS", 0.02):
            with ThreadPoolExecutor(max_workers=1) as executor:
                request = executor.submit(self.client.get, path)
                wait_for(lambda: bool(self.manager.listeners.get(run)))
                time.sleep(0.1)
                sent_at = time.monotonic()
                self.release.set()
                result = request.result(timeout=2)
                self.assertLess(time.monotonic() - sent_at, 1)
        self.assertIn(": heartbeat\n\n", result.text)
        self.assertIn("event: terminal\n", result.text)
        self.assertEqual(result.text.count("event: progress"), 1)

    def test_restart_preserves_ids_cancel_and_reserved_usage(self):
        run = self.submit("W-restart")
        wait_for(lambda: self.manager.status(run)["status"] == "RUNNING")
        root = self.manager.runs_dir / run
        (root / "usage.json").write_text('{"calls":1,"tokens":0}')
        previous, _ = self.manager.event_replay(run, None)
        restarted = RunManager(root.parent.parent)
        self.addCleanup(restarted.close)
        restarted.reconcile_interrupted()
        state = restarted.status(run)
        self.assertEqual((state["status"], state["errorCode"]), ("FAILED", "WORKER_INTERRUPTED"))
        self.assertEqual(state["usage"]["calls"], 1)
        events, finished = restarted.event_replay(run, previous[-1]["id"])
        self.assertTrue(finished)
        self.assertEqual(events[-1]["event"], "error")
        self.assertGreater(events[-1]["id"], previous[-1]["id"])
