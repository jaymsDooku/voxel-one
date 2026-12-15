import json
from pathlib import Path
import shutil
import tempfile
import unittest

from physics_perf import ARCHIVE, BUDGETS, Sample, change, combine, meets, summarize


class PhysicsPerformanceTest(unittest.TestCase):
    def test_archive(self):
        meta, rows, (_, evidence) = summarize(ARCHIVE)
        self.assertEqual("14966da4f429d8f42f8ca4d2ebb40662514e52b7", meta["revision"])
        self.assertNotEqual(evidence["OVERLOADED"], evidence["BYPASS"])
        self.assertEqual({
            "collider 1024": 2458546, "grid-reused 1024": 884217,
            "crossing overloaded": 381517, "crossing reinforced": 443029,
            "mixed-full 4": 297880, "mixed-bands 4": 355467, "islands route": 168034,
        }, {key: rows[key].p95 for key in BUDGETS})
        self.assertTrue(all(row.p99 is None for row in rows.values()))

    def test_units_and_medians(self):
        self.assertEqual("2.000 → 1.001 (-0.999, -49.95%)", change(2000, 1001))
        self.assertEqual(Sample(2, 5, 8, 20), combine([
            Sample(1, 5, 9, 30), Sample(3, 4, 8, 10), Sample(2, 6, 7, 20)]))

    def test_inclusive_limits(self):
        for budget in BUDGETS.values():
            ns, size = budget
            sample = Sample(1, ns, None, size)
            self.assertTrue(meets(sample, budget))
            self.assertFalse(meets(sample._replace(p95=ns+1), budget))
            if size:
                self.assertFalse(meets(sample._replace(allocation=size+1), budget))

    def test_invalid_runs(self):
        with tempfile.TemporaryDirectory() as tmp:
            prefix = Path(tmp) / "base"
            for source in ARCHIVE.parent.glob("base-*"):
                shutil.copy(source, tmp)
            report = Path(tmp) / "base-3.json"
            original = report.read_text()
            for mutate in [
                lambda d: d.update(seed=99), lambda d: d.update(cpu="other"),
                lambda d: d.update(modifiedTrackedSources=True),
                lambda d: d["measurements"].pop(),
                lambda d: d["measurements"].append(d["measurements"][0]),
                lambda d: d["measurements"][0].update(p95Ns=-1),
                lambda d: d["measurements"][0].update(p99Ns=999),
            ]:
                data = json.loads(original)
                mutate(data)
                report.write_text(json.dumps(data))
                with self.assertRaises(ValueError):
                    summarize(prefix)
            shutil.copy(Path(tmp) / "base-2.json", report)
            with self.assertRaisesRegex(ValueError, "duplicate scaling"):
                summarize(prefix)
            report.write_text(original)
            log = Path(tmp) / "base-3.log"
            log.write_text(log.read_text().replace("n=4200", "n=420"))
            with self.assertRaisesRegex(ValueError, "invalid benchmark"):
                summarize(prefix)
            log.unlink()
            with self.assertRaises(FileNotFoundError):
                summarize(prefix)


if __name__ == "__main__":
    unittest.main()
