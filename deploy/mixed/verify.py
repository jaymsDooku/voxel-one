"""Validate complete raw mixed trial logs. Never promotes short pilots."""
import argparse
import json
import math
import re
from pathlib import Path


def require(condition, what):
    if not condition:
        raise ValueError(what)


def distribution(data, name, count=None):
    row = data[name]
    require(row["n"] > 0 and (count is None or row["n"] == count), name + " count")
    require(0 <= row["p50"] <= row["p95"] <= row["p99"] <= math.ceil(row["max"]), name)
    return row


def verify(path):
    rows = iter(json.loads(line) for line in path.read_text().splitlines())

    def take(phase):
        row = next(rows)
        require(row["phase"] == phase, "missing " + phase)
        return row["data"]

    source = take("source")
    run = take("run")
    require(run["mode"] == "full" and source["dirty"] is False, "pilots and dirty trees cannot certify")
    require(re.fullmatch("[0-9a-f]{40}", source["revision"]), "source revision")
    hardware = source["hardware"]
    require(hardware["network"] == "loopback" and hardware["heapPerJvm"] == "3g", "host")
    require(hardware["cpuQuota"] == "400000 100000" and hardware["memory"] == "17179869184", "trial resource budget")
    n, phones, game = run["n"], run["mobile"], run["game"]
    require((game, n) in {("sandbox", 256), ("city", 128), ("city", 256)}, "scenario")
    require(phones*128 == 26*n and run["seed"] == 42 and run["fixture"] == 1222*n//16, "dataset")
    desktop = n-phones
    login = take("admit")
    require(distribution(login, "desktopMs", desktop)["p95"] <= 5000, "desktop spawn")
    require(distribution(login, "mobileMs", phones)["p95"] <= 5000, "mobile spawn")
    for phase, seconds in [("warmup", 600), ("steady", 7200)]:
        first = take(phase+"Start")["http"]
        samples = [take(phase+"Sample") for _ in range(seconds//60)]
        for i, sample in enumerate(samples, 1):
            require(sample["seconds"] == 60*i and sample["minActive"] == n, "minute")
            require(sample["http"]["sessions"] == phones and not sample["rejects"], "admission")
        end = take(phase)
        require(end["seconds"] == seconds and not end["rejects"], "window")
        require(all(end[k] == n for k in ("active","reserved","minActive","writers")), "connections")
        for process in ("server","generator","gateway"):
            proc = end[process]
            require(seconds <= proc["seconds"] < seconds+5 and 0 < proc["cores"] <= 4, process)
            require(proc["heapBytes"] > 0 and proc["postGcBytes"] > 0, process+" heap")
        http = end["http"]
        require(http["sessions"] == phones and http["failures"] == 0, "phone sessions")
        require(0 < http["heartbeatGapNs"] < 15e9 and http["peakQueue"] <= 128, "heartbeat or queue")
        require(0 < http["omitted"]-first["omitted"] <= http["hits"]-first["hits"], "cache reuse")
        require(0 < http["visits"]-first["visits"] <= 49005*(http["misses"]-first["misses"]), "cache work")
        require(end["minCells"] >= 1089 and 0 < end["minBaselineBytes"] <= 8_000_000, "terrain")
        require(http["moves"]-first["moves"] >= phones*seconds*3.9, "backend movement")
        require(end["MOVE"] >= desktop*20*seconds+phones*seconds*3.9, "server movement")
        require(end["BLOCK"] == n//32*seconds, "server edits")
        for k in ("MOVE","EDIT_RESULT","CHUNK_PAGE","CITY_OVERVIEW","CITY_LOCAL"):
            require(end["sentBytes"][k] > 0, k)
        require("CITY_STATE" not in end["sentBytes"], "legacy broadcast")
        if game == "city":
            require(end["history"] == seconds//5 and end["roads"] == 1, "city work")
            require(end["newRoadCells"] > 0 and end["historyReplyId"] == end["historyId"] == end["history"]+(1000 if phase=="steady" else 0), "history sequence")
            require(end["sentBytes"]["CITY_RESULT"] > 0 and end["sentBytes"]["HISTORY_REPLY"] > 0, "city replies")
        edits = distribution(end, "desktopEditMs", n//64*seconds)
        mobile = distribution(end, "mobileEditMs", n//64*seconds)
        dispatch = distribution(end, "mobileDispatchMs", n//64*seconds)
        accepted = distribution(end, "mobileAcceptedMs", n//64*seconds)
        distribution(end, "pickupAfterAckMs", n//128*seconds)
        for quantile in ("p50","p95","p99","max"):
            require(dispatch[quantile] <= accepted[quantile] <= mobile[quantile], "scheduled mobile receipt ordering")
        pose = distribution(end, "nearPoseMs", desktop*(seconds-1)*20)
        lag = distribution(end, "desktopLagMs", desktop*seconds*20)
        distribution(end, "mobileLagMs", phones*seconds*10)
        distribution(end, "moveMs", phones*seconds*10)
        distribution(end, "stateMs", phones*seconds*10//15)
        distribution(end, "relayLagMs")
        tick = distribution(end, "tickMs", end["TICK"])
        if phase == "steady":
            require(edits["p95"] <= 150 and edits["p99"] <= 300 and mobile["p95"] <= 500, "edit latency")
            require(pose["p95"] <= 200 and lag["p99"] < 50, "movement latency")
            require(tick["p99"] <= 35 and end["CHECKPOINT"] >= 119, "simulation or checkpoint")
            require(end["server"]["cores"]+end["gateway"]["cores"] < 2.8, "service CPU")
    for phase in ("rejoin","restart"):
        check = take(phase)
        require(check["observer"] is True and check["slots"] == 36, phase)
        if phase == "rejoin":
            require(check["blocked"] is True and check["oldTokenStatus"] == 401 and check["stalledSeconds"] == 3, "fault")
        drain = take("drain")
        require(drain["server"] == {"sessions":0,"writers":0} and drain["gateway"]["http"]["sessions"] == 0, "leaks")
    require(take("complete") == {"game":game,"n":n} and next(rows,None) is None, "completion")
    return source["revision"], game, n


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("logs", type=Path, nargs="+")
    args = parser.parse_args()
    for trace in args.logs:
        print(*verify(trace), "passed")
