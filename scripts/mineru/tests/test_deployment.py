import unittest

from scripts.mineru.deployment import Config
from scripts.mineru.patches import Options, fingerprint, verify
from scripts.mineru.probe import router_ready


class ConfigTest(unittest.TestCase):
    def test_builds_isolated_workers_and_explicit_router_upstreams(self):
        config = Config.read({"MINERU_WORKERS": "2", "MINERU_WORKER_CONCURRENCY": "2"})
        first, second = config.workers
        self.assertEqual(first.url, "http://127.0.0.1:30101")
        self.assertIn("30102", second.command)
        self.assertIn("--preload-models", first.command)
        self.assertEqual(first.command[-2:], ["--concurrency", "2"])
        self.assertNotEqual(first.directory, second.directory)
        self.assertEqual(config.router[-6:], ["--local-gpus", "none", "--upstream-url", first.url,
                                               "--upstream-url", second.url])

    def test_rejects_unbounded_settings(self):
        for name, value in (("MINERU_WORKERS", "13"), ("MINERU_WORKERS", "0"), ("MINERU_WORKER_CONCURRENCY", "3")):
            with self.subTest(name=name, value=value), self.assertRaises(ValueError):
                Config.read({name: value})

    def test_router_requires_full_schedulable_capacity(self):
        responses = {
            "/v1/health": {"status": "ok", "features": {"sources": ["upload"], "task_output_formats": ["default"]}},
            "/v1/models": {"data": [{"id": "mineru"}]},
            "/v1/tiers": {"data": [{"id": "standard"}]},
            "/v1/usage": {"limits": {"max_concurrent_jobs": 2}},
        }
        fetch = lambda url: responses[url.removeprefix("http://test")]
        self.assertTrue(router_ready("http://test", 2, fetch))
        self.assertFalse(router_ready("http://test", 4, fetch))


class PatchTest(unittest.TestCase):
    def test_options_have_independent_signatures(self):
        base = fingerprint(Options())
        signatures = {fingerprint(Options(**{option: value})) for option, value in
                      (("compact_json", True), ("zip_stored", True), ("output_whitelist", True),
                       ("opencv_resize", True), ("layout_batch", 2))}
        self.assertEqual(len(signatures), 5)
        self.assertNotIn(base, signatures)

    def test_fail_closed_on_missing_or_wrong_expected_fingerprint(self):
        options = Options(zip_stored=True)
        self.assertEqual(verify(options, fingerprint(options)), fingerprint(options))
        for expected in ("", fingerprint(Options())):
            with self.assertRaisesRegex(ValueError, "fingerprint"):
                verify(options, expected)
