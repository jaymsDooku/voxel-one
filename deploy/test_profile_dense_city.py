import tempfile
import unittest
from pathlib import Path

import compare_dense_city as replay
import profile_dense_city as profile
from test_compare_dense_city import fixture, write_csv, write_properties


class ProfileTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.run_dir = fixture(Path(tmp.name)/"trial", "a"*8)
        self.raw = self.run_dir/"gpu.csv"

    def capture(self):
        meta = self.run_dir/"run.properties"
        uid = replay.properties(self.run_dir/"report.properties")["run_id"]
        write_properties(meta, dict(replay.properties(meta), run_id=uid, mode="gpu", timestamp_bits=64, timing_valid="false"))
        for name in ("edits", "frames"):
            path = self.run_dir/(name+".csv")
            data = [dict(row, timing_valid="false") for row in replay.rows(path)]
            write_csv(path, data)
        return [dict(run_id=uid, phase=r["phase"], frame=r["frame"], segment=r["segment"], **{"pass": name},
                     status="ok", delay_frames=1, start_ns=1, end_ns=int(r["frame"])+1, elapsed_ns=r["frame"])
                for r in reversed(data) for name in profile.PASSES]

    def test_disabled_and_diagnostic_isolation(self):
        replay.trial(self.run_dir, False, set())
        self.assertFalse(self.raw.exists())
        self.raw.touch()
        with self.assertRaises(ValueError):
            replay.trial(self.run_dir, False, set())
        self.raw.unlink()
        self.capture()
        for reference in (True,False):
            with self.assertRaises(ValueError):
                replay.trial(self.run_dir, reference, set())

    def test_validate_identity_and_distributions(self):
        data = self.capture()
        write_csv(self.raw,data)
        summary = profile.summarize(self.run_dir)
        self.assertEqual(summary["phases"]["warm"]["FAR"]["p95_ns"],33)
        self.assertEqual(summary["phases"]["cold"]["FAR"]["p95_ns"],16)
        self.assertFalse(summary["hardware_qualified"])
        self.assertEqual(summary["capture"],"complete_required_warm")
        for bad in ([dict(data[0], run_id="foreign")]+data[1:], data[:-1], data+[data[-1]], [dict(data[0],segment=5)]+data[1:],
                    [dict(data[0],elapsed_ns=0)]+data[1:], [dict(data[0],delay_frames=2)]+data[1:]):
            write_csv(self.raw,bad)
            with self.assertRaises(ValueError):
                profile.summarize(self.run_dir)

    def test_no_qualification_from_driver_strings(self):
        self.assertEqual(profile.device("NVIDIA Corporation","GeForce RTX","4.6"),"hardware_candidate")
        self.assertEqual(profile.device("NVIDIA","GeForce RTX Virtual","4.6"),"unknown")
        self.assertEqual(profile.device("Mesa","unknown","4.6"),"unknown")
        for renderer in ("llvmpipe", "softpipe", "Google SwiftShader", "Software Rasterizer"):
            self.assertEqual(profile.device("Mesa", renderer,"3.3"),"software")


if __name__ == "__main__":
    unittest.main()
