"""Check a complete set of short Sandbox samples. No capacity decision."""
import json
from pathlib import Path
import sys


def require(condition, context):
    if not condition:
        raise ValueError(context)


def verify(path):
    rows = [json.loads(line) for line in Path(path).read_text().splitlines()]
    require([r["phase"] for r in rows] == ["source", "run", "admit", "measured", "challenge", "complete"], path)
    source, run, admit, data, challenge, complete = [r["data"] for r in rows]
    n, phones = run["n"], run["mobile"]
    require(not source["dirty"] and len(source["revision"]) == 40, "source")
    seconds = run["seconds"]
    require(complete["n"] == n and seconds >= 8 and run["warm"] >= 4, "scenario")
    require(run["rttMs"] == 50 and run["seed"] == 42 and phones == (n+4)//5, "fixture")
    require(admit["desktopMs"]["n"] == n-phones and admit["mobileMs"]["n"] == phones, "admissions")
    require(data["sessions"] == dict(sessions=n, writers=n), "lost connection")
    require(challenge["restored"] == data["final"] == dict(cells=n//4, inventories=n), "authority")
    require(challenge["hiddenBlock"] == (n>64) and data["edits"] == n*seconds//4 and data["pickupsWon"] == data["blocked"] == n*seconds//8, "interaction")
    for key in ("pickups", "collisions", "editCollisionNs", "pickupNs", "ranked", "rankNs", "refreshNs", "busyNs"):
        require(data[key]["n"] > 0 and data[key]["sum"] > 0, key)
    for key, samples in (("receiptMs", n*seconds//4), ("stateMs", 2*seconds*phones), ("desktopLagMs", 20*seconds*(n-phones-1)), ("observerLagMs",20*seconds), ("phoneLagMs", 10*seconds*phones)):
        require(data[key]["n"] == samples, key)
    graphics = data["graphics"]
    require(graphics["pixels"] > 0 and graphics["renderer"], "blank")
    for key in ("drawNs", "intervalNs"):
        require(graphics[key]["n"] == 20*seconds and graphics[key]["p95"] > 0, key)
    for key, samples in (("desktop", 20*seconds), ("phone", 2*seconds)):
        view = data[key]
        require(view["unmatched"] == 0 and view["shortfall"]["max"] == 0, key)
        for tier, size in (("full", 24), ("simple", min(40,n-25))):
            summary = view[tier]
            require(summary["n"] == samples and summary["min"] == summary["max"] == size, tier)
            require(view[tier+"AgeMs"]["n"] == samples*size and view[tier+"Changes"] > 0, tier)
    late = data["late"]
    require(late["total"] == sum(late[k] for k in ("break","placement","collision")), "deadline counts")
    print(n, "participants checked at",data["desktopHz"],"Hz,", late["total"], "deadline failures,", data["outstanding"], "outstanding before drain")
    return n, source["revision"]


if __name__ == "__main__":
    results = [verify(path) for path in sys.argv[1:]]
    require(sorted(n for n, _ in results) == [64,128,256], "matrix")
    require(len(set(revision for _, revision in results)) == 1, "inconsistent revisions")
