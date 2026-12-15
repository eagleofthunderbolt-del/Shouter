import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from validate_memory_gate import GateError, validate_manifest


class MemoryGateTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.manifest_path = self.root / "memory-header.json"
        self.manifest = {
            "role": "IMPLEMENTER",
            "task_id": "TEST-1",
            "retrieved_at": "2026-12-15T10:00:00Z",
            "sources": {},
        }
        for name in ("decisions", "state", "failed"):
            content = f"authoritative {name} record\\n"
            (self.root / f"{name}.md").write_text(content, encoding="utf-8")
            self.manifest["sources"][name] = {
                "path": f"{name}.md",
                "sha256": hashlib.sha256(content.encode()).hexdigest(),
                "quote": f"authoritative {name} record",
            }
        self.write()

    def tearDown(self):
        self.tmp.cleanup()

    def write(self):
        self.manifest_path.write_text(json.dumps(self.manifest), encoding="utf-8")

    def test_valid_manifest(self):
        self.assertEqual(len(validate_manifest(self.manifest_path, self.root)), 3)

    def test_missing_source_blocks(self):
        (self.root / "failed.md").unlink()
        with self.assertRaisesRegex(GateError, "source unavailable"):
            validate_manifest(self.manifest_path, self.root)

    def test_fabricated_quote_blocks(self):
        self.manifest["sources"]["state"]["quote"] = "invented quotation"
        self.write()
        with self.assertRaisesRegex(GateError, "quote does not exactly match"):
            validate_manifest(self.manifest_path, self.root)

    def test_stale_snapshot_blocks(self):
        (self.root / "decisions.md").write_text("changed record\\n", encoding="utf-8")
        with self.assertRaisesRegex(GateError, "hash mismatch"):
            validate_manifest(self.manifest_path, self.root)

    def test_invalid_role_blocks(self):
        self.manifest["role"] = "OBSERVER"
        self.write()
        with self.assertRaisesRegex(GateError, "role must be"):
            validate_manifest(self.manifest_path, self.root)

    def test_path_traversal_blocks(self):
        self.manifest["sources"]["state"]["path"] = "../state.md"
        self.write()
        with self.assertRaisesRegex(GateError, "must stay inside"):
            validate_manifest(self.manifest_path, self.root)


if __name__ == "__main__":
    unittest.main()
