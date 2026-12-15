import csv
import json
import tempfile
import unittest
import uuid
from pathlib import Path

from PIL import Image

import compare_dense_city as replay


def write_properties(path, values):
    path.write_text("".join(f"{k}={v}\n" for k,v in values.items()))


def write_csv(path, data):
    with path.open("w", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=data[0])
        writer.writeheader()
        writer.writerows(data)


def fixture(directory, revision, reference=False, ns=100):
    directory.mkdir()
    timing = str(not reference).lower()
    meta = {k:"default" for k in replay.HOST}
    meta.update({"graphics."+k:"OFF" for k in replay.GRAPHICS})
    meta.update(replay.FIXTURE, revision=revision, timing_valid=timing, width=8, height=6,
                mode="reference" if reference else "frames", frames=34, actions=3,
                cold_frames=16, fixture_ns=40, preload_ns=50, startup_to_warm_ns=5000)
    write_properties(directory/"run.properties",meta)
    report = dict(replay.QUALITY, run_id=uuid.uuid4(), warm_frames=34, edits=3, minimum_active_cells=3007365056)
    write_properties(directory/"report.properties",report)
    rows, shots = [], {}
    for phase,count in (("cold",16),("warm",34)):
        for i in range(count):
            segment,pose = replay.camera(i if phase=="warm" else 0,34)
            shots[segment] = i
            row = dict.fromkeys(replay.PASSES,"NaN")
            row.update(dict.fromkeys(replay.WORK,1))
            row.update(dict(zip(("x","y","z","yaw","pitch"),pose)))
            row.update(phase=phase, frame=i+1, elapsed_ns=(i+1)*ns, wall_ns=ns, timing_valid=timing,
                       active_cells=3007365056, active_chunks=810, logical_nodes=209139, temp_roots=0,
                       active_windows=608, segment=segment, render_width=8,
                       render_height=6, missing_area=0, installed_bytes=216, submitted_detail_bytes=216,
                       gpu_samples=0, atmosphere_samples=0, late_sky="false", simple_post="false")
            rows.append(row)
    write_csv(directory/"frames.csv",rows)
    write_csv(directory/"edits.csv",[
        dict(action=i, operation="undo" if i==1 else "blue", timing_valid=timing, start_index=i*3,
             visible_index=i*3, elapsed_ns=i*3*ns+60, latency_ns=50, r=255 if i==1 else 0,
             g=0, b=0 if i==1 else 255) for i in range(3)])
    if reference:
        for k,i in shots.items():
            Image.new("RGB",(8,6)).save(directory/f"reference-{k}-{i}.png")
    return directory


class CompareTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.base,self.head = [fixture(self.root/name,name*8) for name in "ab"]
        self.refs = [fixture(self.root/(name+"-ref"),name*8,True) for name in "ab"]

    def compare(self):
        return replay.compare([(self.base,self.head)],self.refs)

    def test_images_and_review(self):
        self.assertEqual(self.compare()["quality"],"matched_samples")
        image = Image.new("RGB",(8,6))
        image.putpixel((3,4),(9,4,0))
        image.save(self.refs[1]/"reference-10-33.png")
        report = self.compare()
        self.assertEqual(report["quality"],"review_required")
        self.assertEqual(report["references"][-1]["over_8"],1)
        Image.new("RGB",(7,6)).save(self.refs[1]/"reference-10-33.png")
        with self.assertRaises(ValueError):
            self.compare()
        (self.refs[1]/"reference-10-33.png").unlink()
        with self.assertRaises(ValueError):
            self.compare()

    def test_terrain_work_requires_review_even_when_images_match(self):
        path = self.head/"frames.csv"
        data = list(replay.rows(path))
        for key in ("temp_roots", "active_chunks", "logical_nodes"):
            with self.subTest(key=key):
                changed = dict(data[-1], **{key: int(data[-1][key])+1})
                write_csv(path, data[:-1]+[changed])
                result = self.compare()
                self.assertEqual(result["quality"], "review_required")
                differences = result["pairs"][0]["work_changed_frames"]
                self.assertEqual(differences[key], 1)
                self.assertEqual(sum(differences.values()), 1)

    def test_duplicate_and_swapped_modes(self):
        with self.assertRaises(ValueError):
            replay.compare([(self.base,self.head)]*2,self.refs)
        with self.assertRaises(ValueError):
            replay.compare([self.refs],(self.base,self.head))

    def test_bad_metadata(self):
        for path,changes in [(self.head/"run.properties",dict(gl_version="3.3", mode="seconds",
                record="true", revision="c"*8, fixed_occupied="1", input_sha="bad", traceRGB="true",
                **{"graphics.AA":"TAA"})),
                (self.head/"report.properties",dict(complete="false",wrong_hits="1",reload="false",
                route_mask="3ff",edits="2",save_sha="bad",seam_samples="127"))]:
            data = replay.properties(path)
            for key,value in changes.items():
                write_properties(path,dict(data,**{key:value}))
                with self.subTest(key=key), self.assertRaises(ValueError):
                    self.compare()
            write_properties(path,data)
        path.unlink()
        with self.assertRaises(ValueError):
            self.compare()

    def test_bad_rows(self):
        for filename,changes in [("frames.csv",dict(frame=33,wall_ns=0,elapsed_ns=0,x="NaN",pitch=4,
                timing_valid="false",missing_area=2,segment=8,render_width=7,submitted_detail_quads=0,
                temp_roots=-1,active_chunks=0,logical_nodes=0)),
                ("edits.csv",dict(action=1,latency_ns=-1,start_index=5,visible_index=12,b=1,operation="undo"))]:
            path = self.head/filename
            data = list(replay.rows(path))
            for key,value in changes.items():
                write_csv(path,data[:-1]+[dict(data[-1],**{key:value})])
                with self.subTest(key=key), self.assertRaises(ValueError):
                    self.compare()
            write_csv(path,data[:-1])
            with self.assertRaises(ValueError):
                self.compare()
            write_csv(path,data)

    def test_regression_and_noise(self):
        self.assertEqual(replay.rank(list(range(1,101)),95),95)
        self.assertEqual(replay.classify([-8,-6,-12]),"repeatable_gain")
        self.assertEqual(replay.classify([8,6,5]),"mixed_or_within_band")
        self.assertEqual(replay.classify([8,6]),"insufficient_pairs")
        out = self.root/"out.json"
        args = ["--references",*map(str,self.refs),"--out",str(out)]
        for i in range(3):
            args.extend(["--pair",str(fixture(self.root/f"a{i}","a"*8)),
                         str(fixture(self.root/f"b{i}","b"*8,ns=110))])
        self.assertEqual(replay.main(args),1)
        self.assertAlmostEqual(json.loads(out.read_text())["summary"]["p95_ms"]["paired_median_pct"],10)


if __name__ == "__main__":
    unittest.main()
