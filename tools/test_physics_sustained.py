import copy
import json
from pathlib import Path
import tempfile
import unittest
from uuid import uuid4

from physics_sustained import BASE, LIMITS, Sample, combine, compare, meets, summarize, unique, validate


class SustainedTest(unittest.TestCase):
    def setUp(self):
        self.data = json.loads(Path(f"{BASE}-1.json").read_text())

    def test_archive_and_outlier(self):
        metadata, ids, rows = summarize(BASE)
        self.assertTrue(metadata["revision"].startswith("0967ba8"))
        self.assertEqual(3, len(ids))
        self.assertEqual(14, len(rows))
        self.assertEqual(Sample(2, 4, 6, 8), combine([
            Sample(2, 3, 6, 8), Sample(1, 4, 5, 7), Sample(1000, 5000, 9000, 900)]))

    def test_limits(self):
        for name, (_, p95, p50, size) in LIMITS.items():
            row = Sample(p50 or 1, p95, p95 + 1, size or 0)
            self.assertTrue(meets(name, row))
            self.assertFalse(meets(name, row._replace(p95=p95 + 1)))
            if p50:
                self.assertFalse(meets(name, row._replace(p50=p50 + 1)))
            if size:
                self.assertFalse(meets(name, row._replace(allocation=size + 1)))

    def test_corruption(self):
        for key, value in [("p50Ns", 0), ("p50Ns", True), ("p95Ns", 1), ("p99Ns", 1),
                           ("p50Bytes", -1), ("p50Bytes", 2.0), ("samples", 1440),
                           ("check", "ok"), ("phase", "hot"), ("task", "missing"), ("discarded", 1)]:
            data = copy.deepcopy(self.data)
            data["measurements"][0][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                validate(data)
        with self.assertRaises(ValueError):
            unique([("seed", 208), ("seed", 208)])
        rows = self.data["measurements"]
        for changes in [dict(seed=1), dict(processors=8), dict(revision="abc"), dict(district={}),
                        dict(measurements=rows[:-1]), dict(measurements=rows + rows)]:
            with self.assertRaises(ValueError):
                validate(self.data | changes)

    def test_run_mismatch(self):
        with tempfile.TemporaryDirectory() as tmp:
            prefix = Path(tmp) / "test"
            for changes in [dict(run=self.data["run"]), dict(revision="a" * 40), dict(cpu="other")]:
                for i in range(1, 4):
                    data = self.data | dict(run=str(uuid4()))
                    if i == 1 or "run" in changes:
                        data.update(changes)
                    Path(f"{prefix}-{i}.json").write_text(json.dumps(data))
                with self.assertRaises(ValueError):
                    summarize(prefix)
            with self.assertRaisesRegex(ValueError, "different environments"):
                for i in range(1, 4):
                    data = self.data | dict(cpu="other", run=str(uuid4()))
                    Path(f"{prefix}-{i}.json").write_text(json.dumps(data))
                compare(BASE, prefix)
