"""Compare three warmed headless JVMs against another three. Python 3.10+."""
import argparse
import json
from pathlib import Path
import re
from statistics import median
import subprocess
from typing import NamedTuple

ROOT = Path(__file__).resolve().parents[1]
ARCHIVE = ROOT / "docs/physics-perf/base"
# Inclusive p95 nanoseconds and optional p50 bytes per batch.
BUDGETS = {
    "collider 1024": (600000, 400000),
    "grid-reused 1024": (650000, 850000),
    "crossing overloaded": (320000, None),
    "crossing reinforced": (360000, None),
    "mixed-full 4": (250000, None),
    "mixed-bands 4": (300000, None),
    "islands route": (160000, None),
}
BATCH = {"sparse", "collider", "grid-fresh", "grid-reused"}
SETTINGS = dict(primingRuns=1, seed=208, tickHz=120, warmup=120, samples=120,
                renderer="no context")
HOST = ("jvm", "os", "cpu", "processors", "maxHeapBytes")
TIMING = r" p50_ns=(\d+) p95_ns=(\d+)(?: p99_ns=(\d+))?"
ISLAND = re.compile(r"islands ([\w-]+) n=2405" + TIMING +
                    r" B_per_tick=(\d+) island_passes=(\d+) contact_visits=(\d+)")
CROSSING = re.compile(r"crossing=(\w+) n=4200" + TIMING)
REPLAY = re.compile(r"(EMPTY|OVERLOADED|REINFORCED) tick=840 .* obstruction=(-?\d+) .* sha256=([a-f0-9]{64})")


class Sample(NamedTuple):
    p50: int
    p95: int
    p99: int | None
    allocation: int | None


def require(ok, message):
    if not ok:
        raise ValueError(message)


def insert(mapping, key, value):
    require(key not in mapping, f"duplicate {key}")
    mapping[key] = value


def read_log(lines, rows):
    evidence = {}
    for line in lines:
        if m := ISLAND.fullmatch(line):
            name, p50, p95, p99, size, passes, visits = m.groups()
            insert(evidence, name, (passes, visits))
            insert(rows, "islands " + name, Sample(int(p50), int(p95), int(p99) if p99 else None, int(size)))
        elif m := CROSSING.fullmatch(line):
            name, p50, p95, p99 = m.groups()
            insert(rows, "crossing " + name, Sample(int(p50), int(p95), int(p99) if p99 else None, None))
        elif m := REPLAY.fullmatch(line):
            name, obstruction, digest = m.groups()
            if name == "OVERLOADED" and obstruction == "-1":
                name = "BYPASS"
            insert(evidence, name, digest)
        elif line.startswith(("crossing=", "islands ", "EMPTY ", "OVERLOADED ", "REINFORCED ")):
            raise ValueError(f"invalid benchmark line {line}")
    require(len(evidence) == 11, "missing island diagnostics or crossing replay")
    return evidence


def read_run(data, lines):
    for key, value in SETTINGS.items():
        require(type(data[key]) is type(value) and data[key] == value, f"incompatible {key}")
    for key in ("jvm", "os", "cpu"):
        require(isinstance(data[key], str) and data[key].strip(), f"invalid {key}")
    for key in ("processors", "maxHeapBytes"):
        require(type(data[key]) is int and data[key] > 0, f"invalid {key}")
    require(re.fullmatch("[a-f0-9]{40}", data["revision"]) and
            type(data["modifiedTrackedSources"]) is bool, "invalid revision or dirty flag")
    rows = {}
    for item in data["measurements"]:
        require(type(item["size"]) is int and isinstance(item["task"], str), "invalid workload")
        key = f'{item["task"]} {item["size"]}'
        insert(rows, key, Sample(item["p50Ns"], item["p95Ns"], item.get("p99Ns"), item["p50Bytes"]))
    evidence = read_log(lines, rows)
    require(len(rows) == 53, "expected 42 scaling, 7 island and 4 crossing workloads")
    for key, sample in rows.items():
        times = sample[:2] if sample.p99 is None else sample[:3]
        require(all(type(v) is int and v > 0 for v in times) and sorted(times) == list(times),
                f"invalid percentiles for {key}")
        if not key.startswith("crossing "):
            require(type(sample.allocation) is int and sample.allocation >= 0, f"invalid allocation for {key}")
    require(len({row.p99 is None for row in rows.values()}) == 1, "partial p99 data")
    require(isinstance(data["checks"], list) and len(data["checks"]) == 18, "missing scaling checks")
    meta = {k: data[k] for k in (*HOST, "revision", "modifiedTrackedSources", *SETTINGS)}
    return meta, rows, (data["checks"], evidence)


def summarize(prefix):
    runs = []
    seen_scaling, seen_log = set(), set()
    for i in range(1, 4):
        stem = f"{prefix}-{i}"
        try:
            data = json.loads(Path(stem + ".json").read_text())
            lines = Path(stem + ".log").read_text().splitlines()
            if "{" in lines:
                start = lines.index("{")
                embedded = json.loads("\n".join(lines[start:lines.index("}", start) + 1]))
                require(data == embedded, "JSON does not match Maven log")
            meta, rows, checks = read_run(data, lines)
            if runs:
                require(meta == first_meta, "different source or environment")
                require(checks == first_checks, "inconsistent correctness evidence")
                require(rows.keys() == runs[0].keys(), "different workloads")
            else:
                first_meta, first_checks = meta, checks
            for group, seen in (("scaling", seen_scaling), ("log", seen_log)):
                signature = frozenset((k, v) for k, v in rows.items()
                                      if k.startswith(("islands ", "crossing ")) == (group == "log"))
                require(signature not in seen, f"duplicate {group} run")
                seen.add(signature)
            runs.append(rows)
        except (ValueError, KeyError, TypeError, AttributeError) as error:
            raise ValueError(f"{stem}: {error}") from error
    return meta, {k: combine([run[k] for run in runs]) for k in rows}, checks


def combine(samples):
    require(len({s.p99 is None for s in samples}) == 1, "inconsistent p99 coverage")
    return Sample(*(None if all(v is None for v in col) else median(col)
                    for col in zip(*samples)))


def meets(sample, budget):
    ns, size = budget
    return sample.p95 <= ns and (size is None or sample.allocation <= size)


def change(old, new):
    return f"{old/1000:.3f} → {new/1000:.3f} ({(new-old)/1000:+.3f}, {(new-old)/old:+.2%})"


def compare(base, candidate):
    before, old, reference = summarize(base)
    after, new, evidence = summarize(candidate)
    require(all(before[k] == after[k] for k in HOST), "host mismatch, repeat baseline on same machine")
    require(old.keys() == new.keys() and BUDGETS.keys() <= new.keys(), "incompatible workloads")
    print("Baseline", json.dumps(before))
    print("Candidate", json.dumps(after))
    print("Island 3 × 481 warm-up, 2405 samples. Crossing 2 × 840 warm-up, 4200 samples.")
    require(reference == evidence, "correctness evidence changed, inspect checks, diagnostics and hashes")
    print("Scaling checks, island diagnostics and four crossing hashes match.")
    print("Workload | unit | p50 µs (Δ µs, %) | p95 µs (Δ µs, %) | p99 µs | bytes | budget")
    misses = 0
    for key, row in new.items():
        previous = old[key]
        unit = "batch" if key.split()[0] in BATCH else "tick"
        p99 = " → ".join("n/a" if x is None else f"{x/1000:.3f}" for x in (previous.p99, row.p99))
        stat = "mean" if key.startswith("islands ") else "p50"
        size = "n/a" if row.allocation is None else f"{stat} {previous.allocation} → {row.allocation}"
        result = "-"
        if key in BUDGETS:
            budget = BUDGETS[key]
            passed = meets(row, budget)
            misses += not passed
            result = ("PASS" if passed else "MISS") + f" ≤{budget[0]/1000:g} µs"
            if budget[1]:
                result += f", ≤{budget[1]} B"
        print(key, unit, change(previous.p50, row.p50), change(previous.p95, row.p95),
              p99, size, result, sep=" | ")
    return misses


def capture(prefix, maven):
    for i in range(1, 4):
        stem = f"{prefix}-{i}"
        with open(stem + ".log", "x") as log:
            subprocess.run([maven, "-pl", "voxel-physics", "-am",
                            "-Dtest=PhysicsScalingBenchmark,CrossingBenchmark,IslandBenchmark",
                            "-Dsurefire.failIfNoSpecifiedTests=false", "-DargLine=-Xmx768m", "test"],
                           cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, check=True)
        with open(stem + ".json", "xb") as report:
            report.write((ROOT / "voxel-physics/target/physics-scaling.json").read_bytes())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("prefix", help="input prefix for PREFIX-{1,2,3}.{json,log}")
    parser.add_argument("--base", default=ARCHIVE)
    parser.add_argument("--run", action="store_true", help="capture into unused prefix before comparing")
    parser.add_argument("--maven", default="mvn")
    parser.add_argument("--gate", action="store_true", help="exit 1 on a budget miss")
    args = parser.parse_args()
    try:
        if args.run:
            capture(args.prefix, args.maven)
        misses = compare(args.base, args.prefix)
        return int(args.gate and misses > 0)
    except (ValueError, TypeError, OSError, subprocess.CalledProcessError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    raise SystemExit(main())
