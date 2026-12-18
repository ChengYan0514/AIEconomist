import json
import multiprocessing
import os
import tempfile
import time
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

import httpx
import numpy as np
from openai import APIConnectionError
from sklearn.metrics.pairwise import cosine_similarity
from sklearn.preprocessing import normalize

from engine.provider_compat import EmbeddingCompatAdapter
from engine.scripts.common import get_openai_client
from engine.scripts.map import top_matches
from engine.stw_cache import load_matrix, matrix_key
from engine.task import CallBudget, CallLimit


def response(tokens=3):
    return SimpleNamespace(model="test-model", usage=SimpleNamespace(total_tokens=tokens))


def status_error(code, message="test"):
    error = RuntimeError(message)
    error.status_code = code
    return error


def crash_during_call(directory):
    budget = CallBudget(3, directory)
    budget.request(lambda: os._exit(19), dict, lambda *_: False)


def initialize_cache(directory, index, start, result):
    root = Path(directory)
    start.wait(10)
    budget = CallBudget(10, root / str(index))

    def fill():
        with (root / "initializations").open("a") as count:
            count.write("1\n")
        time.sleep(0.1)
        yield np.array([[1, 2], [2, 1]], dtype=np.float32)

    matrix = load_matrix(root / "matrix", "terms", (2, 2), fill, budget)
    result.put((matrix.tolist(), matrix.flags.writeable))


class BudgetTest(unittest.TestCase):
    def test_sdk_retries_and_http_redirects_are_disabled(self):
        with patch("openai.OpenAI") as sdk:
            get_openai_client({"models": {"chat": {"sdk_max_retries": 9}}}, api_key="test")
            args = sdk.call_args.kwargs
            self.assertEqual(args["max_retries"], 0)
            self.assertFalse(args["http_client"].follow_redirects)
            args["http_client"].close()

    def test_single_layer_classification_and_actual_call_accounting(self):
        cases = [
            ([status_error(429), response()], None, 2),
            ([APIConnectionError(request=httpx.Request("POST", "https://model.example")), response()], None, 2),
            ([status_error(503), status_error(503), status_error(503)], "MODEL_TRANSIENT_ERROR", 3),
            ([status_error(429)] * 3, "MODEL_RATE_LIMIT", 3),
            ([status_error(422, "invalid input")], "MODEL_PARAMETER_ERROR", 1),
            ([status_error(401)], "MODEL_PARAMETER_ERROR", 1),
            ([ValueError("invalid payload")], "MODEL_CALL_FAILED", 1),
        ]
        for attempts, error, count in cases:
            with self.subTest(error=error), tempfile.TemporaryDirectory() as tmp:
                budget = CallBudget(10, tmp)
                budget.cancel.wait = Mock()
                outbound = Mock(side_effect=attempts)
                if error:
                    with self.assertRaisesRegex(RuntimeError, error):
                        budget.request(outbound, dict, lambda *_: False)
                else:
                    budget.request(outbound, dict, lambda *_: False)
                self.assertEqual(outbound.call_count, count)
                self.assertEqual(json.loads((Path(tmp) / "usage.json").read_text())["calls"], count)

    def test_compatibility_downgrades_and_batch_splits_are_each_reserved(self):
        with tempfile.TemporaryDirectory() as tmp:
            budget = CallBudget(12, tmp)
            requests = []

            def embed(**kw):
                requests.append(kw)
                if "encoding_format" in kw:
                    raise status_error(400, "unknown encoding_format")
                if len(kw["input"]) > 2:
                    raise status_error(422, "batch size must be <= 2")
                return SimpleNamespace(data=[SimpleNamespace(index=i, embedding=[i + 1])
                                             for i in reversed(range(len(kw["input"])))],
                                       usage=SimpleNamespace(total_tokens=len(kw["input"])))

            client = SimpleNamespace(embeddings=SimpleNamespace(create=embed))
            wrapped = budget.wrap(client, embedding_adapter=EmbeddingCompatAdapter())
            result = wrapped.embeddings.create(input=["a", "b", "c", "d"], encoding_format="float", warmup=True)
            self.assertEqual([r.embedding for r in result.data], [[1], [2], [1], [2]])
            self.assertEqual(len(requests), 4)
            self.assertEqual(budget.usage["calls"], 4)
            self.assertEqual(budget.usage["warmupCalls"], 4)
            self.assertEqual(budget.usage["warmupTokens"], 4)

    def test_worker_crash_leaves_reservation_and_does_not_charge_another_task(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            process = multiprocessing.get_context("spawn").Process(target=crash_during_call, args=(root,))
            process.start()
            process.join(15)
            self.assertEqual(process.exitcode, 19)
            outbound = Mock(return_value=response())
            resumed = CallBudget(1, root)
            with self.assertRaisesRegex(CallLimit, "MODEL_CALL_BUDGET_EXCEEDED"):
                resumed.request(outbound, dict, lambda *_: False)
            outbound.assert_not_called()
            independent = CallBudget(1, root / "another-task")
            independent.request(outbound, dict, lambda *_: False)
            outbound.assert_called_once()
            self.assertEqual(resumed.usage["tokens"], 0)
            self.assertEqual(independent.usage["tokens"], 3)

    def test_failed_warmup_stops_and_preserves_independent_counters(self):
        with tempfile.TemporaryDirectory() as tmp:
            budget = CallBudget(10, tmp, warmup_limit=2)
            budget.cancel.wait = Mock()
            outbound = Mock(side_effect=status_error(429))
            with self.assertRaisesRegex(CallLimit, "STW_WARMUP_BUDGET_EXCEEDED"):
                budget.request(outbound, dict, lambda *_: False, warmup=True)
            self.assertEqual(outbound.call_count, 2)
            # A new attempt in the same ledger cannot restart failed warmup indefinitely.
            resumed = CallBudget(10, tmp, warmup_limit=2)
            with self.assertRaises(CallLimit):
                resumed.request(outbound, dict, lambda *_: False, warmup=True)
            self.assertEqual(outbound.call_count, 2)
            resumed.request(response, dict, lambda *_: False)
            self.assertEqual(resumed.usage["calls"], 3)
            self.assertEqual(resumed.usage["warmupCalls"], 2)


class MatrixCacheTest(unittest.TestCase):
    def test_key_tracks_content_order_model_endpoint_version_and_dimensions(self):
        model = {"model": "A", "base_url": "http://example/v1", "service_version": "1"}
        terms = ["a", "b"]
        key = matrix_key("sha", terms, model, 2)
        variants = [
            ("other", terms, model, 2), ("sha", terms[::-1], model, 2),
            ("sha", terms, {**model, "model": "B"}, 2),
            ("sha", terms, {**model, "base_url": "http://example/v2"}, 2),
            ("sha", terms, {**model, "service_version": "2"}, 2),
            ("sha", terms, model, 3),
        ]
        for args in variants:
            self.assertNotEqual(matrix_key(*args), key)
        with patch("engine.stw_cache.NORMALIZATION_VERSION", "next"):
            self.assertNotEqual(matrix_key("sha", terms, model, 2), key)

    def test_cache_init_with_real_process_contention(self):
        with tempfile.TemporaryDirectory() as tmp:
            ctx = multiprocessing.get_context("spawn")
            start, result = ctx.Event(), ctx.Queue()
            workers = [ctx.Process(target=initialize_cache, args=(tmp, i, start, result)) for i in range(2)]
            for worker in workers:
                worker.start()
            try:
                start.set()
                matrices = [result.get(timeout=15) for _ in workers]
                self.assertEqual(matrices[0], matrices[1])
                self.assertFalse(matrices[0][1])
                self.assertEqual((Path(tmp) / "initializations").read_text(), "1\n")
                self.assertEqual((Path(tmp) / "matrix/terms.f32").stat().st_size, 16)
                self.assertEqual(list((Path(tmp) / "matrix").glob(".terms.*")), [])
            finally:
                for worker in workers:
                    worker.join(5)
                    if worker.is_alive():
                        worker.kill()
                        worker.join()

    def test_corruption_rebuilt_and_invalid_warmup_never_published(self):
        good = np.eye(2, dtype=np.float32)
        for bad in (b"short", np.array([[np.nan, 1], [0, 1]], np.float32).tobytes(),
                    np.zeros((2, 2), np.float32).tobytes()):
            with self.subTest(bad=bad), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                path = root / "terms.f32"
                path.write_bytes(bad)
                budget = CallBudget(10, root)
                with self.assertRaises(ValueError):
                    load_matrix(root, "terms", (2, 2), lambda: [np.zeros((2, 2), np.float32)], budget)
                self.assertEqual(path.read_bytes(), bad)
                rebuilt = load_matrix(root, "terms", (2, 2), lambda: [good], budget)
                np.testing.assert_array_equal(rebuilt, good)

    def test_top_one_ties_and_threshold_decisions_match_cosine_similarity(self):
        std = np.array([[1, 1, 0], [1, 1, 0], [-1, 0, 0], [0, 1, 1]], dtype=np.float32)
        queries = np.array([[2, 2, 0], [-1, 0, 0], [0, 1, 0], [0, 0, 0], [0, 1, 1]], dtype=np.float32)
        old = cosine_similarity(queries, std)
        expected_indices = old.argmax(axis=1)
        expected_scores = old.max(axis=1)
        batches = list(top_matches(queries, normalize(std), 2))
        indices, scores = (np.concatenate(items) for items in zip(*batches))
        np.testing.assert_array_equal(indices, expected_indices)
        np.testing.assert_array_equal(scores, expected_scores)
        for threshold in (0, 0.5, 0.70710677, 1):
            np.testing.assert_array_equal(scores >= threshold, expected_scores >= threshold)

    def test_chunked_tail_matches_dense_cosine_at_stw_scale(self):
        rng = np.random.default_rng(13)
        std = rng.normal(size=(6434, 64)).astype(np.float32)
        std[2] = std[1]
        queries = rng.normal(size=(163, 64)).astype(np.float32)
        queries[0] = std[1]
        expected = cosine_similarity(queries, std)
        batches = list(top_matches(queries, normalize(std), 8192))
        self.assertGreater(len(batches), 1)
        indices, scores = (np.concatenate(items) for items in zip(*batches))
        np.testing.assert_array_equal(indices, expected.argmax(axis=1))
        np.testing.assert_array_equal(scores, expected.max(axis=1))
