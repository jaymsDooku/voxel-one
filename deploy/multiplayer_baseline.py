#!/usr/bin/env python3
"""Run isolated NET-03 trials or validate their JSON Lines evidence."""
import argparse
import concurrent.futures
import json
import os
from pathlib import Path
from statistics import median
import subprocess
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
MATRIX = [(f, n) for f in ("spread", "market") for n in (1, 8, 16, 32)]
MATRIX += [("old", 8), ("render", 8), ("gateway", 1)]
REPEATS = range(1, 4)


def validate(rows):
    expected = {(f, n, i) for f, n in MATRIX for i in REPEATS}
    previous = 0
    for r in sorted(rows, key=lambda r: r["completedUnix"]):
        f, n, i = key = (r["fixture"], r["n"], r["repeat"])
        if key not in expected:
            raise ValueError(f"Duplicate or unexpected {key}")
        expected.remove(key)
        if r["completedUnix"] - r["seconds"] < previous:
            raise ValueError(f"Overlapping trial windows at {key}")
        previous = r["completedUnix"]
        moves = 40 if f == "gateway" else n * 200
        edits = {"market": max(1, n // 4) * 10, "gateway": 10}.get(f, 0)
        checks = [
            r["sessions"] == r["joinN"] == n,
            r["scheduled"] == r["dispatched"] == r["lagN"] == moves,
            r["BLOCK"] == r["editN"] == r["edits"] == edits,
            not r.get("INVALID_MOVEMENT") and not r.get("EDIT_DENIED"),
            r["COMMANDCount"] == r["MOVE"] + r["BLOCK"],
            r["CHECKPOINTCount"] >= 1 and r["CHECKPOINTWorkMs"] > 0,
            r["bytes"] >= r["moveBytes"] > 0,
            r["heapPeakMiB"] > 0 and r["cpuCores"] > 0,
            r["seconds"] >= 10 and r["tickN"] > 0,
        ]
        if f == "gateway":
            checks += [r["httpMoveN"] == moves, r["stateN"] == 10, r["httpResponseBytes"] > 0]
        else:
            checks += [r["MOVE"] == moves, r["pickedUp"] == edits, n == 1 or r["poseN"] > 0]
        if f == "render":
            for j in range(2):
                checks += [r[f"pixels{j}"] > 0, r[f"frame{j}_N"] > 0, r[f"age{j}_N"] > 0]
        for field, count in r.items():
            if field.endswith("N") and count:
                prefix = field[:-1]
                checks.append(0 <= r[prefix+"50"] <= r[prefix+"95"] <= r[prefix+"99"])
        if not all(checks):
            raise ValueError(f"Inspect incomplete trial {key}")
    if expected:
        raise ValueError(f"Missing {expected}")


def summary(rows):
    """Markdown with per-fixture totals and medians of the three trial statistics."""
    yield "| Fixture | Moves | Edits | Pose ms | Edit ms | Lag p95 | Tick p99 | CPU | Generator | Mbps | Move Mbps | Heap MiB | Save ms |"
    yield "|---|---:|---:|---|---|---:|---:|---:|---:|---:|---:|---:|---:|"
    for f, n in MATRIX:
        group = [r for r in rows if (r["fixture"], r["n"]) == (f, n)]

        def mid(key):
            return f"{median(r[key] for r in group):.2f}"

        def percentiles(key):
            if key + "95" not in group[0]:
                return "—"
            return "/".join(mid(key + p) for p in ("50", "95", "99"))

        def mbps(key):
            return f"{median(8e-6 * r[key] / r['seconds'] for r in group):.3f}"

        save = median(r["CHECKPOINTWorkMs"] / r["CHECKPOINTCount"] for r in group)
        fields = [f"{f} {n}", str(int(sum(r["MOVE"] for r in group))),
                  str(int(sum(r["BLOCK"] for r in group))),
                  percentiles("httpMove" if f == "gateway" else "pose"), percentiles("edit"),
                  mid("lag95"), mid("tick99"), mid("cpuCores"), mid("generatorCores"),
                  mbps("bytes"), mbps("moveBytes"), mid("heapPeakMiB"), f"{save:.2f}"]
        yield "| " + " | ".join(fields) + " |"


def run(directory):
    lock = directory / "active.lock"
    lock.touch()
    jar, = (ROOT / "target").glob("voxel-one-*-client.jar")
    cp = os.pathsep.join([str(ROOT / "target/integration-test-classes"), str(jar)])

    def trial(f, n, i):
        cmd = ["java", "-Xmx512m", "-cp", cp, "dev.jayms.net.Baseline", f, str(n), str(lock), str(i)]
        if f == "render":
            cmd = ["xvfb-run", "-a", "-s", "-screen 0 1280x800x24 +extension GLX", *cmd]
        path = directory / f"{f}-{n}-{i}"
        with path.open("x") as out:
            subprocess.run(cmd, cwd=ROOT, stdout=out, check=True, timeout=1200,
                           env=dict(os.environ, LIBGL_ALWAYS_SOFTWARE="1", MESA_SHADER_CACHE_DISABLE="true"))
        print(f"Completed {path.name}", flush=True)

    def series(cases):
        for i in REPEATS:
            for f, n in cases:
                trial(f, n, i)

    # Only admission and keepalives overlap. Every trial takes the same
    # exclusive file lock before finishing admissions, warm-up and sampling.
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        tasks = []
        for i in REPEATS:
            for f in ("spread", "market"):
                tasks.append(pool.submit(trial, f, 32, i))
                time.sleep(8)
        time.sleep(8)
        tasks.append(pool.submit(series, [(f, n) for n in (1, 8, 16) for f in ("spread", "market")]
                                 + [("old", 8)]))
        tasks.append(pool.submit(series, [("render", 8), ("gateway", 1)]))
        for task in tasks:
            task.result()


def collect(directory):
    rows = []
    for f, n in MATRIX:
        for i in REPEATS:
            path = directory / f"{f}-{n}-{i}"
            row = json.loads(path.read_text())
            row["completedUnix"] = path.stat().st_mtime
            rows.append(row)
    return rows


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--run", type=Path, metavar="NEW_OUTPUT")
    mode.add_argument("--check", type=Path, metavar="EVIDENCE")
    args = parser.parse_args()
    if args.check:
        data = [json.loads(line) for line in args.check.read_text().splitlines()]
    else:
        if args.run.exists():
            parser.error("Choose a new evidence file")
        with tempfile.TemporaryDirectory() as temp:
            run(Path(temp))
            data = collect(Path(temp))
        with args.run.open("x") as out:
            for row in data:
                print(json.dumps(row, separators=(",", ":")), file=out)
    validate(data)
    print(f"Validated {len(data)} trials")
    print(*summary(data), sep="\n")
