import json
import shutil
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

from app import RunManager, RunRequest, create_app


class RunStorageTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.release = threading.Event()

        def execute(*args):
            self.release.wait(5)
            return 1

        self.manager = RunManager(Path(work.name), executor_fn=execute)
        self.addCleanup(self.manager.close)
        self.addCleanup(self.release.set)

    def submit(self, work, resume=None):
        return self.manager.submit(RunRequest(runId=work, workId=work, blocks=[], resumeEngineRunId=resume))

    def test_rapid_submissions_do_not_repeat_retention_scan(self):
        expired = self.manager.runs_dir / "old"
        expired.mkdir()
        (expired / "state.json").write_text('{"status":"FAILED","finishedAt":1}')
        self.submit("first")
        self.assertFalse(expired.exists())
        with patch.object(Path, "iterdir", side_effect=AssertionError("duplicate full scan")):
            self.submit("second")

    def test_slow_checkpoint_copy_does_not_block_unrelated_cancellation(self):
        run = self.submit("first")
        previous = self.manager.runs_dir / "prior"
        previous.mkdir()
        (previous / "state.json").write_text(json.dumps({"runId": "second", "workId": "second", "status": "FAILED"}))
        (previous / "usage.json").write_text('{"calls":2}')
        copying = threading.Event()
        finish = threading.Event()
        copy = shutil.copy2

        def slow_copy(*args):
            copying.set()
            finish.wait(5)
            return copy(*args)

        with patch.object(shutil, "copy2", slow_copy), ThreadPoolExecutor(2) as pool:
            pending = pool.submit(self.submit, "second", "prior")
            try:
                self.assertTrue(copying.wait(2))
                state = pool.submit(self.manager.cancel, run).result(timeout=1)
                self.assertEqual(state["status"], "CANCELLED")
            finally:
                finish.set()
            self.assertEqual(self.manager.status(pending.result())["usage"]["calls"], 2)

    def test_resume_keeps_reserved_calls_but_skips_checkpoints_if_input_changed(self):
        prior = self.manager.runs_dir / "prior"
        prior.mkdir()
        (prior / "state.json").write_text('{"runId":"r","workId":"r","status":"FAILED"}')
        (prior / "input.csv").write_text("earlier input")
        (prior / "usage.json").write_text('{"calls":7,"warmupCalls":1}')
        (prior / "profile.json").write_text("{}")

        resumed = self.submit("r", "prior")
        self.assertEqual(self.manager.status(resumed)["usage"], {"calls": 7, "warmupCalls": 1})
        self.assertFalse((self.manager.runs_dir / resumed / "profile.json").exists())

    def test_legacy_run_remains_readable_without_reusing_unattributed_checkpoints(self):
        prior = self.manager.runs_dir / "prior"
        prior.mkdir()
        (prior / "state.json").write_text('{"status":"SUCCEEDED","stage":"DONE"}')
        (prior / "result.json").write_text('{"rows":[]}')
        (prior / "usage.json").write_text('{"calls":7}')
        (prior / "worker.log").write_text("old log")

        self.assertEqual(self.manager.status("prior")["result"], {"rows": []})
        self.assertEqual(self.manager.artifact_path("prior", "worker.log").read_text(), "old log")
        events, finished = self.manager.event_replay("prior", None)
        self.assertTrue(finished)
        self.assertEqual(events[0]["event"], "terminal")
        self.assertNotIn("result", events[0]["data"])
        self.assertEqual(self.manager.status(self.submit("r", "prior"))["usage"]["calls"], 0)

    def test_retention_keeps_checkpoint_source_until_last_copy_finishes(self):
        self.submit("first")
        prior = self.manager.runs_dir / "prior"
        prior.mkdir()
        (prior / "state.json").write_text('{"runId":"r","workId":"r","status":"FAILED","finishedAt":1}')
        (prior / "usage.json").write_text('{"calls":7}')
        copying = threading.Event()
        finish = threading.Event()
        copy = shutil.copy2

        def pause(*args):
            copying.set()
            finish.wait(5)
            return copy(*args)

        with ThreadPoolExecutor(1) as pool:
            try:
                with patch.object(shutil, "copy2", pause):
                    pending = pool.submit(self.submit, "r", "prior")
                    self.assertTrue(copying.wait(2))
                self.submit("r", "prior")
                self.manager.next_cleanup = 0
                self.submit("next")
                self.assertTrue(prior.is_dir())
            finally:
                finish.set()
            self.assertEqual(self.manager.status(pending.result())["usage"]["calls"], 7)

        self.manager.next_cleanup = 0
        self.submit("last")
        self.assertFalse(prior.exists())

    def test_failed_retention_does_not_prevent_new_submission(self):
        old = self.manager.runs_dir / "expired"
        old.mkdir()
        (old / "state.json").write_text('{"status":"FAILED","finishedAt":1}')
        with patch.object(Path, "rename", side_effect=PermissionError("cleanup unavailable")):
            run = self.submit("new")
        self.assertEqual(self.manager.status(run)["engineRunId"], run)

    def test_storage_errors_preserve_http_responses(self):
        client = TestClient(create_app(self.manager))
        self.addCleanup(client.close)
        run = self.submit("first")
        for path, code, detail in (
            ("invalid-id", 400, "Invalid engineRunId"),
            ("unknown", 404, "Run not found"),
            (f"{run}/artifacts/result.json", 404, "Artifact not found"),
            (f"{run}/artifacts/runtime_config.yaml", 400, "Unsupported artifact name"),
        ):
            with self.subTest(path=path):
                response = client.get(f"/v1/runs/{path}")
                self.assertEqual(response.status_code, code)
                self.assertEqual(response.json(), {"detail": detail})
        response = client.post("/v1/runs", json={
            "runId": "first", "workId": "first", "blocks": [], "resumeEngineRunId": run,
        })
        self.assertEqual(response.status_code, 409)
        self.assertEqual(response.json(), {"detail": "Previous run is active or unavailable"})
