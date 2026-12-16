#!/usr/bin/env python3
"""Compare independent fixed-frame DenseCityReplay trials and untimed PNG references."""
import argparse
import csv
import json
import math
import re
import sys
from pathlib import Path
from statistics import median
from uuid import UUID

from PIL import Image, ImageChops

# DenseDistrict V3 canonical digests before the route and after the final blue edit.
FIXTURE = dict(seed="748291", generator="3", fixed_occupied="3007365056", record="false",
               input_sha="725b309c3f5d4bb34e53d99aa51ca38ef2ff15f5a850a75a372405cbdcb84c12")
QUALITY = dict(complete="true", seam_samples="128", collision_samples="4097", route_mask="7ff",
               wrong_hits="0", failed_frames="0", missing_frames="0", reload="true",
               save_sha="2eeaa1db6a4abee57166a7b1d8d8b6310b5a58a27c7f02970b22e706e22e3bf6")
HOST = """os.name os.arch os.version java.version java.vm.name gl_renderer gl_vendor gl_version
          forced33 cpus max_heap opaque_detail_requested late_sky_override simple_post_override
          voxel.visibility voxel.brickTraversal voxel.experimentalGpuDraw traceRGB""".split()
GRAPHICS = """AA ANISOTROPY AO ATMOSPHERE AUTO_EXPOSURE BLOOM CLOUDS CONTACT DETAIL DIAGNOSTICS
              DISPLAY_MODE DYNAMIC EXPOSURE FRAME_CAP GI HAZE HORIZON LOD MAX_SCALE MIN_SCALE MIPMAP
              REFLECTIONS RESOLUTION SCALE SCENERY SHADOWS SHADOW_DISTANCE TARGET TERRAIN_CACHE
              TEXTURE VSYNC WATER""".split()
PASSES = """gpu_smoothed_ms shadows_last_ms probes_last_ms terrain_last_ms water_last_ms post_last_ms
            atmosphere_smoothed_ms table_smoothed_ms atmosphere_last_ms table_last_ms""".split()
WORK = """active_cells active_chunks logical_nodes installed_quads visible_chunks submitted_detail_quads draws triangles
          far_submitted far_deferred temp_roots pending_pages detail_upload_bytes far_upload_bytes""".split()
COLD = ("fixture_ns", "preload_ns", "startup_to_warm_ns")
METRICS = ("p50_ms", "p95_ms", "p99_ms", "edit_p95_ms", "startup_to_warm_ms")
# Segment starts in hundredths, then position and camera angles, as in DenseDistrict.camera.
PATH = [(0, 6.5, 27.01, 21.5, -90, 0), (34, 6.5, 27.01, 21.5, -90, 0),
        (39, 8.5, 27.01, 21, -90, 0), (47, 8.5, 27.01, 12, -90, 0),
        (55, 8.5, 27.01, 12, 90, -6), (62, 8.5, 27.01, 21, 90, 0),
        (68, 16.5, 28, 21, 180, 0), (75, 16.5, 57, 21, 220, -42),
        (84, 36, 61, -3, 142, -38), (92, -12, 61, 8, 42, -42),
        (97, 8.5, 56, 21, -90, -45), (100, 8.5, 27.01, 21, -90, 0)]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def properties(path):
    result = {}
    for line in path.read_text(encoding="latin1").splitlines():
        if not line or line.startswith("#"):
            continue
        key, value = line.split("=", 1)
        require(key not in result and value.strip(), f"invalid property {key}")
        result[key] = value
    return result


def rows(path):
    with path.open(newline="") as stream:
        reader = csv.DictReader(stream, strict=True)
        require(reader.fieldnames and len(set(reader.fieldnames)) == len(reader.fieldnames), "bad header")
        for row in reader:
            require(None not in row and all(row.values()), f"incomplete row {reader.line_num}")
            yield row


def camera(i, n):
    segment = max(j for j, p in enumerate(PATH) if 100*i >= p[0]*n)
    a, b = PATH[segment:segment+2]
    t = (100*i/n-a[0]) / (b[0]-a[0])
    return segment, tuple(x+(y-x)*t for x, y in zip(a[1:], b[1:]))


def rank(values, p):
    return sorted(values)[(p*len(values)-1)//100]


def edits(path, actions, ends, timing):
    data = list(rows(path))
    n = len(ends)-1
    require(len(data) == actions, "wrong edit count")
    latency = []
    for i, row in enumerate(data):
        start, seen = int(row["start_index"]), int(row["visible_index"])
        deadline = 3*n*(i+1)//(10*actions) if i+1 < actions else (34*n+99)//100
        elapsed, delay = int(row["elapsed_ns"]), int(row["latency_ns"])
        blue = i % 2 == 0
        r, g, b = (int(row[c]) for c in "rgb")
        require(row["timing_valid"] == timing and int(row["action"]) == i
                and row["operation"] == ("blue" if blue else "undo")
                and 0 <= min(r,g,b) <= max(r,g,b) <= 255
                and (b > max(r,g)+20 if blue else r > max(g,b)+20)
                and start == 3*n*i//(10*actions) and start <= seen < deadline
                and delay > 0 and ends[start] <= elapsed-delay < ends[start+1]
                and ends[seen] < elapsed <= ends[seen+1], f"bad edit {i}")
        latency.append(delay/1e6)
    return rank(latency, 95)


def trial(directory, reference, seen):
    require(not (directory/"gpu.csv").exists(), "diagnostic capture")
    return validate_run(directory, "reference" if reference else "frames", seen)


def validate_run(directory, mode, seen):
    reference = mode == "reference"
    meta = properties(directory/"run.properties")
    report = properties(directory/"report.properties")
    uid = UUID(report["run_id"])
    require(uid not in seen, "reused trial")
    seen.add(uid)
    timing = "true" if mode == "frames" else "false"
    require(meta.pop("mode") == mode
            and meta.pop("timing_valid") == timing, "wrong timing mode")
    revision = meta.pop("revision")
    require(re.fullmatch("[0-9a-f]{7,40}", revision), "missing revision")
    require(all(meta.get(k) == v for k, v in FIXTURE.items()), "wrong fixture or recording")
    require(all(report.get(k) == v for k, v in QUALITY.items()), "failed functional report")
    require(all(k in meta for k in HOST) and all("graphics."+k in meta for k in GRAPHICS),
            "missing host, flags or settings")
    n, actions = int(meta["frames"]), int(meta["actions"])
    size = (int(meta["width"]), int(meta["height"]))
    cold = int(meta.pop("cold_frames"))
    require(min(size) > 0 and 34 <= n <= 1_000_000 and 3 <= actions <= 3*n//10 and actions % 2 and cold >= 16
            and int(report["warm_frames"]) == n and int(report["edits"]) == actions, "invalid counts")
    stats = {k[:-3]+"_ms": int(meta.pop(k))/1e6 for k in COLD}
    require(min(stats.values()) > 0 and stats["startup_to_warm_ms"] >= stats["fixture_ms"] + stats["preload_ms"],
            "invalid cold times")
    poses, work, shots = [], [], {}
    paths = dict.fromkeys(("late_sky","simple_post"),0)
    passes = {k: [] for k in PASSES}
    ends, wall = [0], []
    samples = [0, 0]
    previous = 0
    for index, row in enumerate(rows(directory/"frames.csv")):
        warm = index >= cold
        i = index-cold if warm else index
        if warm and not i:
            require(previous*1e-6 <= stats["startup_to_warm_ms"], "invalid cold duration")
            previous = 0
        elapsed, duration = int(row["elapsed_ns"]), int(row["wall_ns"])
        require((not warm or i < n) and row["phase"] == ("warm" if warm else "cold") and int(row["frame"]) == i+1
                and row["timing_valid"] == timing and duration > 0 and elapsed >= duration
                and (not index or elapsed == previous+duration), f"bad interval {index}")
        previous = elapsed
        require((int(row["render_width"]), int(row["render_height"])) == size, "render dimensions")
        chunks = int(row["active_chunks"])
        # Each chunk spans 256³ cells. A full octree has levels 0 through 8.
        require(0 < chunks <= 2**31-1 and int(row["active_cells"]) <= chunks * 256**3
                and 0 < int(row["logical_nodes"]) <= chunks * ((8**9-1)//7)
                and 0 <= int(row["temp_roots"]) <= 2**31-1, "invalid terrain counts")
        require(int(row["missing_area"]) == 0 and int(row["active_cells"]) > 2_000_000_000
                and int(row["active_windows"]) == 608 and 0 < int(row["visible_chunks"]) <= chunks
                and 0 < int(row["submitted_detail_quads"]) <= int(row["installed_quads"])
                and int(row["submitted_detail_bytes"]) == 216*int(row["submitted_detail_quads"])
                and int(row["installed_bytes"]) == 216*int(row["installed_quads"]), "incomplete detail")
        if not warm:
            continue
        for key in paths:
            require(row[key] in ("true", "false"), f"invalid {key}")
            paths[key] += row[key] == "true"
        segment, expected = camera(i,n)
        pose = tuple(float(row[k]) for k in ("x","y","z","yaw","pitch"))
        require(int(row["segment"]) == segment and all(abs(x-y) < .001 for x,y in zip(pose,expected)),
                f"wrong camera at {i}")
        poses.append(pose)
        shots[segment] = i
        work.append(tuple(int(row[k]) for k in WORK))
        require(min(work[-1]) >= 0, "negative work count")
        ends.append(elapsed)
        wall.append(duration/1e6)
        for j, key in enumerate(("gpu_samples","atmosphere_samples")):
            require(int(row[key]) >= samples[j], "decreasing GPU sample count")
            samples[j] = int(row[key])
        for key in PASSES:
            if row[key] != "NaN":
                value = float(row[key])
                require(math.isfinite(value) and value >= 0, "invalid GPU time")
                passes[key].append(value)
    require(len(wall) == n and len(shots) == 11, "missing warm frames")
    require(min(x[0] for x in work) == int(report["minimum_active_cells"]), "live census mismatch")
    expected_files = {f"reference-{k}-{i}.png" for k,i in shots.items()} if reference else set()
    require({p.name for p in directory.glob("reference-*.png")} == expected_files, "wrong reference files")
    stats.update({f"p{p}_ms": rank(wall,p) for p in (50,95,99)})
    stats["edit_p95_ms"] = edits(directory/"edits.csv",actions,ends,timing)
    stats["pass_medians_ms"] = {k: median(v) if v else None for k,v in passes.items()}
    stats.update(run_id=str(uid), cold_frames=cold, minimum_active_cells=int(report["minimum_active_cells"]),
                 path_frames=paths, work_totals={k:sum(x[j] for x in work) for j,k in enumerate(WORK)})
    return revision, meta, poses, work, stats, shots


def images(dirs, shots, size):
    result = []
    for segment,index in shots.items():
        name = f"reference-{segment}-{index}.png"
        with Image.open(dirs[0]/name) as a, Image.open(dirs[1]/name) as b:
            require(all(im.format == "PNG" and im.size == size and im.mode == "RGB" for im in (a,b)),
                    f"wrong image format or size for {name}")
            r,g,blue = ImageChops.difference(a,b).split()
            hist = ImageChops.lighter(ImageChops.lighter(r,g),blue).histogram()
            result.append(dict(file=name, pixels=sum(hist), changed=sum(hist[1:]), over_8=sum(hist[9:]),
                               peak_channel_delta=max(i for i,count in enumerate(hist) if count)))
    return result


def classify(changes):
    if len(changes) < 3:
        return "insufficient_pairs"
    if min(changes) > 5:
        return "repeatable_regression"
    if max(changes) < -5:
        return "repeatable_gain"
    return "mixed_or_within_band"


def compare(pairs, references):
    seen, trials = set(), []
    revisions = [None,None]
    settings = route = None
    for reference, dirs in [(False,p) for p in pairs] + [(True,references)]:
        stats, work = [], []
        for side,directory in enumerate(dirs):
            try:
                rev, meta, poses, counts, run, shots = trial(directory,reference,seen)
            except (KeyError, ValueError, TypeError, csv.Error, OSError) as error:
                raise ValueError(f"{directory}: {error}") from error
            if settings is None:
                settings, route = meta, poses
            if settings != meta:
                changed = sorted(k for k in settings.keys() | meta.keys() if settings.get(k) != meta.get(k))
                raise ValueError(f"{directory}: unmatched {changed}")
            require(route == poses, f"{directory}: poses differ")
            require(revisions[side] in (None,rev), f"{directory}: inconsistent revision")
            revisions[side] = rev
            work.append(counts)
            stats.append(run)
        differences = {k: sum(a[j]!=b[j] for a,b in zip(*work)) for j,k in enumerate(WORK)}
        if not reference:
            changes = {k: round(100*(stats[1][k]/stats[0][k]-1), 9) for k in METRICS}
            trials.append(dict(base=stats[0], head=stats[1], change_pct=changes,
                               slower_over_5pct=[k for k,v in changes.items() if v>5],
                               work_changed_frames=differences))
    views = images(references, shots, (int(settings["width"]),int(settings["height"])))
    review = any(v["changed"] for v in views) or any(differences.values()) or any(
        any(t["work_changed_frames"].values()) for t in trials)
    summary = {}
    for key in METRICS:
        entry = {}
        for side in ("base","head"):
            values = [p[side][key] for p in trials]
            entry[side] = dict(median=median(values), low=min(values), high=max(values))
        changes = [p["change_pct"][key] for p in trials]
        entry.update(paired_median_pct=median(changes), low_pct=min(changes), high_pct=max(changes),
                     classification=classify(changes))
        summary[key] = entry
    return dict(base_revision=revisions[0], head_revision=revisions[1], settings=settings,
                functional_checks=QUALITY, quality="review_required" if review else "matched_samples",
                pairs=trials, summary=summary, references=views, reference_work_changed_frames=differences,
                reference_ids=[s["run_id"] for s in stats],
                notes=["Positive deltas are slower. At least three pairs must all move beyond 5% in the same direction.",
                       "Images can vary with lighting, HUD and asynchronous streaming. Review every difference.",
                       "GPU medians include delayed, smoothed or stale values. Missing samples are null.",
                       "Terrain and sky query boundaries changed with late sky. Compare wall times across revisions."])


def main(args=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pair", nargs=2, type=Path, action="append", required=True, metavar=("BASE","HEAD"))
    parser.add_argument("--references", nargs=2, type=Path, required=True, metavar=("BASE_REF","HEAD_REF"))
    parser.add_argument("--out", type=Path, required=True)
    options = parser.parse_args(args)
    try:
        result = compare(options.pair,options.references)
        options.out.write_text(json.dumps(result,indent=2,allow_nan=False)+"\n")
    except (ValueError, OSError, OverflowError, Image.DecompressionBombError) as error:
        parser.error(str(error))
    print("Quality:", result["quality"])
    for key,entry in result["summary"].items():
        print(key,entry["classification"],f"{entry['paired_median_pct']:+.2f}%")
    return int(any(entry["classification"]=="repeatable_regression" for entry in result["summary"].values()))


if __name__ == "__main__":
    sys.exit(main())
