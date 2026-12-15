"""Check a single full NET-06 trace against the measured four-core staging profile."""
import json
from pathlib import Path
import sys


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def verify(path):
    rows = [json.loads(line) for line in path.read_text().splitlines()]

    def all_of(phase):
        return [row["data"] for row in rows if row["phase"] == phase]

    def one(phase):
        (record,) = all_of(phase)
        return record

    require(rows[-1]["phase"] == "complete" and one("complete")["passed"], "missing successful end")
    require(one("run")["mode"] == "full" and not one("source")["dirty"], "wrong launch")
    require(len(all_of("warmupMinute")) == 10 and len(all_of("steadyMinute")) == 120, "duration")
    require([r["active"] for r in all_of("wave")[:16]] == list(range(4, 65, 4)), "waves")
    require(all_of("login64")[0]["n"] == 64 and all(r["p95"] <= 5000 for r in all_of("login64")), "joins")
    for i, row in enumerate(all_of("steadyMinute"), 1):
        require(row["minMoves"] == 1200*i and row["lagMs"]["n"] == 76800*i, "movement cadence")
        require(row["host"]["minActive"] == 64, "lost session")

    steady = one("steady")
    host = steady["host"]
    require(host["MOVE"] == 9216000 and host["CHECKPOINT"] >= 120 and not host["rejects"], "server")
    require(steady["generator"]["seconds"] >= 7200, "short run")
    cores = host["server"]["cores"] + steady["generator"]["cores"]
    require(host["server"]["cores"] < 2.8 and cores < 2.8, "CPU")
    for phase, seconds, pairs in [("steady", 7200, 32), ("impaired", 61, 31)]:
        row = one(phase)
        require(row["host"]["BLOCK"] == row["editMs"]["n"] == seconds*16, "edit count")
        require(not row["outstanding"] and not row["pending"], "outstanding work")
        require(row["editMs"]["p95"] <= 150 and row["editMs"]["p99"] <= 300, "edit latency")
        require(not row["invalid"] and row["poseMs"]["n"] == (seconds*20-6)*pairs*2, "samples")
        require(row["poseMs"]["p95"] <= 200 and row["host"]["tickMs"]["p99"] <= 35, "pose/tick")
        require(row["lagMs"]["p99"] < 50, "dispatch")
    fault = one("impaired")["host"]
    require(fault["active"] == 63 and fault["rejects"] == {"OUTPUT_QUEUE": 1}, "fault")
    require(one("gateway64")["editN"] == 10 and one("gateway64")["edit95"] <= 500, "mobile")
    require(one("defaultRefusal") == "Server full or stopping.", "default cap")
    require([r["sessions"] for r in all_of("recovered")] == [64, 32], "replacement")
    require(all_of("verifiedSave") == [{"cells": 408, "drops": 0, "inventories": n}
                                       for n in (65, 66)], "persistence")
    require(len(all_of("drain")) == 4 and all(d["active"] == d["reserved"] == d["writers"] == 0
                                              for d in all_of("drain")), "shutdown")
    print(f'{one("source")["revision"]} passed, combined {cores:.3f} of 4 cores')


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
