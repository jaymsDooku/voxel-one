"""Capture or compare three independent headless JVMs. Python 3.10+."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import sys
from uuid import UUID

from physics_perf import HOST, ROOT, Sample, combine, insert, require

BASE = ROOT / "docs/physics-perf/round2/base"
# Discarded episodes, inclusive p95 ns, optional p50 ns and p50 bytes.
LIMITS = {
    "water 1": (192, 6000, None, None),
    "water 2": (192, 12000, None, None),
    "water 4": (192, 24000, None, 4000),
    "sparse 1024": (12, 275000, 200000, 614400),
    "grid-reused 1024": (12, 550000, None, None),
    "mixed-full 4": (48, 150000, None, None),
    "mixed-bands 4": (48, 175000, None, None),
}
LEDGER = "Totals[basin=2.026889613829553, channel=49.17311131954193, retained=0.0] error=1.7043203115463257E-7"
DISTRICT = dict(districts=4, ticks=240, nearPerTick=8, middlePerTick=4, farPerTick=4,
                passes=20196, skipped=960, colliderVisits=960, ccdImpacts=0, exhaustions=0,
                peakPositionM=0.0043211206793785095, peakWaterM3=3.822526196017861E-6)
SETTINGS = dict(seed=208, tickHz=120, lead=120, window=120, processors=4, maxHeapBytes=768 << 20)


def unique(pairs):
    obj = {}
    for key, value in pairs:
        insert(obj, key, value)
    return obj


def validate(data):
    require(re.fullmatch("[a-f0-9]{40}", data["revision"]), "invalid revision")
    run = UUID(data["run"])
    require(str(run) == data["run"] and run.version == 4, "invalid JVM ID")
    for key, value in SETTINGS.items():
        require(type(data[key]) is int and data[key] == value, f"incompatible {key}")
    for key in ("jvm", "os", "cpu"):
        require(isinstance(data[key], str) and data[key].strip(), f"invalid {key}")
    require(re.match(r"OpenJDK .* VM 21\.", data["jvm"]), "expected OpenJDK 21")
    require(json.dumps(data["district"], sort_keys=True) == json.dumps(DISTRICT, sort_keys=True),
            "district replay changed")
    rows = {}
    for item in data["measurements"]:
        name, phase = item["task"], item["phase"]
        require(name in LIMITS and phase in ("early", "warm"), "unknown task or phase")
        check = LEDGER if name.startswith("water ") else 15618 if name.startswith("grid-") else True
        for key, value in dict(check=check, discarded=0 if phase == "early" else LIMITS[name][0],
                               samples=120 if phase == "early" else 1440).items():
            require(type(item[key]) is type(value) and item[key] == value, f"invalid {name} {key}")
        sample = Sample(item["p50Ns"], item["p95Ns"], item["p99Ns"], item["p50Bytes"])
        require(all(type(x) is int for x in sample) and 0 < sample.p50 <= sample.p95 <= sample.p99
                and sample.allocation >= 0, f"invalid sample for {name}")
        insert(rows, (name, phase), sample)
    require(len(rows) == 2 * len(LIMITS), "missing measurements")
    return rows


def summarize(prefix):
    runs, ids = [], set()
    for i in range(1, 4):
        data = json.loads(Path(f"{prefix}-{i}.json").read_text(), object_pairs_hook=unique)
        runs.append(validate(data))
        ids.add(data["run"])
        metadata = {k: data[k] for k in (*HOST, "revision")}
        if i == 1:
            reference = metadata
        require(metadata == reference, "incompatible source or environment")
    require(len(ids) == 3, "duplicate JVM")
    return reference, ids, {key: [run[key] for run in runs] for key in runs[0]}


def meets(name, sample):
    _, p95, p50, size = LIMITS[name]
    return (sample.p95 <= p95 and (p50 is None or sample.p50 <= p50)
            and (size is None or sample.allocation <= size))


def compare(base, prefix):
    old, previous, before = summarize(base)
    new, current, after = summarize(prefix)
    require(all(old[k] == new[k] for k in HOST), "different environments")
    require(Path(base).resolve() == Path(prefix).resolve() or previous.isdisjoint(current), "reused JVM")
    print("Baseline", old["revision"])
    print("Candidate", json.dumps(new))
    print("task | phase | p50 µs | p95 µs | p99 µs | median B | p95 range µs | Δp95 µs | budget")
    misses = 0
    for key, runs in after.items():
        name, phase = key
        row = combine(runs)
        spread = [s.p95 / 1000 for s in runs]
        delta = row.p95 - combine(before[key]).p95
        status = "-"
        if phase == "warm":
            status = "PASS" if meets(name, row) else "MISS"
            misses += status == "MISS"
        print(name, phase, *(f"{x / 1000:.3f}" for x in row[:3]), row.allocation,
              f"{min(spread):.3f}–{max(spread):.3f}", f"{delta / 1000:+.3f}", status, sep=" | ")
    return misses


def capture(prefix, maven):
    report = ROOT / "voxel-physics/target/physics-sustained.json"
    for i in range(1, 4):
        target = Path(f"{prefix}-{i}.json")
        require(not target.exists(), f"{target} already exists")
        report.unlink(missing_ok=True)
        subprocess.run([maven, "-pl", "voxel-physics", "-am", "test",
                        "-Dtest=PhysicsSustainedBenchmark", "-Dsurefire.failIfNoSpecifiedTests=false",
                        "-DargLine=-Xmx768m"], cwd=ROOT, check=True, stdout=sys.stderr)
        with target.open("xb") as dest:
            dest.write(report.read_bytes())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("prefix", help="prefix of three numbered JSON files")
    parser.add_argument("--base", default=BASE)
    parser.add_argument("--run", action="store_true")
    parser.add_argument("--maven", default="mvn")
    parser.add_argument("--gate", action="store_true", help="exit 1 on any warm budget miss")
    args = parser.parse_args()
    try:
        if args.run:
            capture(args.prefix, args.maven)
        misses = compare(args.base, args.prefix)
        return int(args.gate and misses > 0)
    except (KeyError, TypeError, AttributeError, ValueError, OSError, subprocess.CalledProcessError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    raise SystemExit(main())
