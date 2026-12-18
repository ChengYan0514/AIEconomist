import unittest

from scripts import check_env


class ConfigReferenceTest(unittest.TestCase):
    def test_unknown_missing_and_repeated_keys_are_reported(self):
        rows = "| `ENV_A` | 1 |\n| `ENV_A` | 2 |\n| `ENV_B` | 3 |"
        errors = check_env.check_reference(rows, {"ENV_A", "ENV_C"})
        self.assertEqual(len(errors), 3)
        for name in ("ENV_A", "ENV_B", "ENV_C"):
            self.assertTrue(any(name in error for error in errors))

    def test_mineru_version_and_dimension_are_not_ui_overrides(self):
        self.assertTrue({"PAPERFLOW_MINERU_URL", "PAPERFLOW_VECTOR_ENABLED"} <= check_env.UI_MANAGED_VARS)
        self.assertTrue({"PAPERFLOW_MINERU_DEPLOYMENT_VERSION", "VECTOR_EMBEDDING_DIM"}.isdisjoint(
            check_env.UI_MANAGED_VARS
        ))
