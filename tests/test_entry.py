"""Regression checks for assembly of the single libxposed entry class."""
import hashlib
from pathlib import Path
import tempfile
import unittest

from patches.entry import render


ROOT = Path(__file__).resolve().parents[1]


class EntryTests(unittest.TestCase):
    def test_entry_matches_reviewed_hash(self):
        records = (ROOT / "baselines/r47.sha256").read_text().splitlines()
        expected, = [line.split()[0] for line in records if line.endswith("/HyperGmsEntry.java")]
        actual = hashlib.sha256(render(ROOT / "module").encode()).hexdigest()
        self.assertEqual(actual, expected)

    def test_invalid_includes_fail(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            template = folder / "HyperGmsEntry.java"
            (folder / "ok.java.inc").write_text("method\n")
            for names in [[], ["ok.java.inc"] * 2, ["../outside.java.inc"], ["bad.txt"]]:
                with self.subTest(names=names):
                    template.write_text("".join(f"    // @include {name}\n" for name in names))
                    with self.assertRaises(ValueError):
                        render(folder)
            template.write_text("    // @include missing.java.inc\n")
            with self.assertRaises(FileNotFoundError):
                render(folder)
