"""Check a complete set of short Sandbox samples. No capacity decision."""
import json
from pathlib import Path
import sys


def require(condition, context):
    if not condition:
        raise ValueError(context)


def verify(path):
    rows = [json.loads(line) for line in Path(path).read_text().splitlines()]
    if rows and rows[-1]["phase"]=="failure":
        print("Trial stopped",rows[-1]["data"])
    drain = [r for r in rows if r["phase"]=="failedDrain"]
    rows = [r for r in rows if r["phase"]!="failedDrain"]
    require([r["phase"] for r in rows] == ["source", "run", "admit", "window", "measured", "challenge", "complete"], path)
    source, run, admit, data, settled, challenge, complete = [r["data"] for r in rows]
    data.update(settled)
    require(len(drain)==int(data["failedDrain"]), "drain failure count")
    n, phones = run["n"], run["mobile"]
    require(not source["dirty"] and len(source["revision"]) == 40, "source")
    seconds = run["seconds"]
    require(complete["n"] == n and seconds >= 8 and run["warm"] >= 4, "scenario")
    require(run["rttMs"] == 50 and run["seed"] == 42 and phones == (n+4)//5, "fixture")
    require(data["phonesDrained"] == phones, "phone drain")
    diagnostic = data["diagnostic"]
    require(data["driverMs"] <= data["receiptCutoffMs"] <= data["elapsedMs"], "receipt timing")
    require(data["confirmedAtDriverEnd"] >= 0 and data["confirmedWhileWaiting"] >= 0
            and data["confirmedAtDriverEnd"] + data["confirmedWhileWaiting"] == diagnostic["completed"],
            "receipt cutoff counts")
    require(diagnostic["completed"]+data["outstanding"] == n*seconds*3//8, "outstanding count")
    require(data["outstanding"] == diagnostic["notSent"]+sum(diagnostic["pending"].values()), "unsent count")
    require(admit["desktopMs"]["n"] == n-phones and admit["mobileMs"]["n"] == phones, "admissions")
    require(data["sessions"] == dict(sessions=n, writers=n), "lost connection")
    require(challenge["restored"] == data["final"] == dict(cells=n//4, inventories=n), "authority")
    require(challenge["hiddenBlock"] == (n>64) and data["edits"] == n*seconds//4 and data["pickupsWon"] == data["blocked"] == n*seconds//8, "interaction")
    for key in ("planNs", "samePlayers", "pickups", "collisions", "editCollisionNs", "pickupNs", "ranked", "rankNs", "refreshNs", "busyNs"):
        require(data[key]["n"] > 0 and data[key]["sum"] > 0, key)
    reads = data["reads"]
    expected = sum(1 for i in range(3,n,4) if i//4%5 != 4
                   for tick in range(run["warm"]*10,(run["warm"]+seconds)*10)
                   if (tick-i) % (5 if i == 3 else 15) == 0)
    require(reads["attempts"] == expected, "reads")
    served = expected-reads["unavailable409"]-reads["busy503"]-reads["limited429"]
    require(all(v>=0 for v in reads.values()) and reads["probeMiss"]<=expected-served, "refusal counts")
    require(served>0 and 0<=reads["probeMiss"]<2*seconds, "refused reads")
    for key, samples in (("receiptMs", n*seconds//4), ("stateMs", served), ("desktopLagMs", 20*seconds*(n-phones-1)), ("observerLagMs",20*seconds), ("phoneLagMs", 10*seconds*phones)):
        require(data[key]["n"] == samples, key)
    graphics = data["graphics"]
    require(graphics["pixels"] > 0 and graphics["renderer"], "blank")
    for key in ("drawNs", "intervalNs"):
        require(graphics[key]["n"] == 20*seconds and graphics[key]["p95"] > 0, key)
    for key, samples in (("desktop", 20*seconds), ("phone", 2*seconds-reads["probeMiss"]), ("held", 10*seconds)):
        view = data[key]
        require(view["unmatched"] == 0 and view["shortfall"]["max"] == 0, key)
        for tier, size in (("full", 24), ("simple", min(40,n-25))):
            summary = view[tier]
            require(summary["n"] == samples and summary["min"] == summary["max"] == size, tier)
            sources = [view[tier+source+"SourceMs"] for source in ("Desktop","Gateway")]
            require(all(x["n"]>0 and x["p95"]>0 for x in sources), "missing source")
            require(sum(x["n"] for x in sources)==samples*size, "source counts")
            require(view[tier+"AgeMs"]["n"] == samples*size and view[tier+"Changes"] > 0, tier)
    late = data["late"]
    require(late["total"] == sum(late[k] for k in ("break","placement","collision")), "deadline counts")
    print(n, "participants checked at",data["desktopHz"],"Hz,", late["total"], "deadline failures,",
          data["outstanding"], "outstanding before drain, failedDrain", data["failedDrain"],
          "HTTP 409", reads["unavailable409"], "429", reads["limited429"], "503", reads["busy503"],
          "warm-up refusals", reads["warmMiss"])
    require(data["relayLagMs"]["n"] > 0, "missing relay lag samples")
    return n, (source["revision"],run["stress"],run["warm"],seconds,data["desktopHz"])


if __name__ == "__main__":
    results = [verify(path) for path in sys.argv[1:]]
    require(sorted(n for n, _ in results) == [64,128,256], "matrix")
    require(len(set(revision for _, revision in results)) == 1, "inconsistent revisions")
