import csv
import json
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace

from engine.platform_entry import execute


class OfflineReplayTest(unittest.TestCase):
    def test_no_title_legacy_sign_and_missing_fields(self):
        for edges in ([], [{
            "claim": "A -> B", "cause": "A", "effect": "B", "evidence": "A had no impact on B.",
            "sign_of_impact": "null effect", "type_of_relationship": "direct effect",
            "causal_inference_method": "DID", "statistical_significance": None,
            "level_of_tentativeness": None, "is_main_contribution": False,
            "evidence_method_other_description": None, "sources_of_exogenous_variation": None,
        }]):
            with self.subTest(edges=edges), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                with (root / "input.csv").open("w") as f:
                    writer = csv.writer(f)
                    writer.writerow(["work_id", "block_id", "block_type", "block_text", "title_level", "block_seq"])
                    writer.writerow(["W1", "b1", "text", "A had no impact on B.", "", 0])
                requests = []

                def chat(**kw):
                    requests.append(kw)
                    return SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(
                        content=json.dumps({"edges": edges})))], model="replay")

                def factory(cfg, kind):
                    return SimpleNamespace(chat=SimpleNamespace(completions=SimpleNamespace(create=chat)))

                result = execute(Path(__file__).resolve().parents[1] / "engine/config.yaml",
                                 root, "W1", client_factory=factory)
                self.assertEqual(result["calls"], 1)
                self.assertEqual(len(requests), 1)
                schema = requests[0]["response_format"]["json_schema"]["schema"]
                allowed = schema["properties"]["edges"]["items"]["properties"]["sign_of_impact"]["enum"]
                self.assertIn("null_effect", allowed)
                self.assertNotIn("null effect", allowed)
                self.assertEqual(result["claimCount"], len(edges))
                if edges:
                    expected = {**edges[0], "sign_of_impact": "null_effect"}
                    self.assertEqual({k: result["rows"][0][k] for k in expected}, expected)
