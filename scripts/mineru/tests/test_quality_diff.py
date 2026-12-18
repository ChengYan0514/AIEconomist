import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZIP_STORED, ZipFile

from scripts.mineru.quality_diff import compare


class QualityDiffTest(unittest.TestCase):
    def test_zip_encoding_and_optional_middle_json_do_not_affect_parity(self):
        with TemporaryDirectory() as root:
            base = self.bundle(root, "baseline", middle=True)
            candidate = self.bundle(root, "candidate")
            self.assertEqual(compare(base, candidate), [])

    def test_detects_changed_order_pages_text_tables_images_and_references(self):
        with TemporaryDirectory() as root:
            base = self.bundle(root, "baseline")
            changed = self.bundle(root, "candidate", changed=True)
            changes = compare(base, changed)
            for field in ("pages", "reading order", "text", "tables", "images", "block references"):
                self.assertTrue(any(field in detail for detail in changes), changes)

    def test_missing_referenced_image_fails_even_if_both_versions_omit_it(self):
        with TemporaryDirectory() as root:
            bundle = self.bundle(root, "baseline", missing=True)
            self.assertTrue(any("missing" in difference for difference in compare(bundle, bundle)))

    def bundle(self, root, name, *, changed=False, missing=False, middle=False):
        path = Path(root) / f"{name}.zip"
        blocks = [{"type": "text", "content": "old" if not changed else "new"},
                  {"type": "table", "content": "<table/>" if not changed else "<table><tr/></table>",
                   "image_source": "images/table.png", "block_ref": "a" if not changed else "b"}]
        if changed:
            blocks.reverse()
        with ZipFile(path, "w", ZIP_STORED) as bundle:
            bundle.writestr("structured_content.json", json.dumps({"pages": [{"page_idx": int(changed), "blocks": blocks}]}))
            if not missing:
                bundle.writestr("images/table.png", b"different" if changed else b"image")
            if middle:
                bundle.writestr("middle_json.json", "{}")
        return path
