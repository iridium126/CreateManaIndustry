"""Synthetic depth/input records test the summary contract, not performance."""
import csv
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("summarize_shadow_completion.py")


class ShadowCompletionTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        for process in range(7, 10):
            self.record(
                f"inputs-{process}/samples.csv",
                ("count", "mode", "variant", "comparison", "a_gpu_ms", "b_gpu_ms", "a_cpu_ms", "b_cpu_ms"),
                [(128, 2, "INPUTS", comparison, 2, 2, 1, 1)
                 for comparison in ("AA", "AB") for _ in range(64)])

    def record(self, relative, header, rows):
        path = self.root / relative
        path.parent.mkdir()
        with path.open("w", encoding="utf-8", newline="") as stream:
            writer = csv.writer(stream)
            writer.writerow(header)
            writer.writerows(rows)

    def summary(self, *args):
        subprocess.run([sys.executable, str(SCRIPT), "7", "--root", str(self.root), *args],
                       capture_output=True, text=True, check=True)
        return json.loads((self.root / "summary.json").read_text(encoding="utf-8"))

    def test_current_summary_needs_no_removed_depth_output(self):
        report = self.summary()
        self.assertEqual(set(report), {"inputs_gpu", "inputs_cpu"})
        self.assertEqual([cell["process"] for cell in report["inputs_gpu"]["cells"]], [7, 8, 9])

    def test_depth_data_are_only_read_when_explicitly_requested(self):
        for process in range(7, 10):
            self.record(
                f"depth-{process}/native-depth-collect.csv",
                ("count", "size", "comparison", "baseline_ms", "candidate_ms"),
                [(128, 512, comparison, 2, 2) for comparison in ("AA", "AB") for _ in range(64)])
        self.assertNotIn("native_depth_collect", self.summary())
        self.assertEqual(len(self.summary("--include-historical-depth")["native_depth_collect"]["cells"]), 3)
