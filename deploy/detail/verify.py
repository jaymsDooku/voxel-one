"""Check a complete, unmodified NET-09 trace independently of the Java runner."""
import json
import math
import re
import sys
from pathlib import Path


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def unique(pairs):
    require(len(dict(pairs)) == len(pairs), "duplicate JSON key")
    return dict(pairs)


def number(value):
    n = float(value)
    require(math.isfinite(n), "invalid number")
    return n


def verify(path):
    rows = iter(json.loads(line, object_pairs_hook=unique, parse_constant=number,
                           parse_float=number) for line in path.read_text().splitlines())

    def event(name):
        row = next(rows)
        require(row["phase"] == name, f"expected {name}")
        return row["data"]

    source = event("source")
    require(source["dirty"] is False and re.fullmatch("[a-f0-9]{40}", source["revision"]), "source")
    require(event("run")["mode"] == "full", "not a full trial")

    def waves(limit):
        for i in range(limit - 60, limit + 1, 4):
            wave = event("wave")
            require(wave["active"] == i and wave["interactiveMs"] > 0, "wave")
        login = event(f"login{limit}")
        require(login["n"] == 64 and 0 < login["p95"] <= 5000, "login")

    identities = []

    def phase(name, players, seconds):
        event(name + "Start")
        last = 0
        for minute in range(1, seconds // 60 + 1):
            row = event(name + "Minute")
            h = row["host"]
            require(h["minActive"] == h["active"] == h["reserved"] == h["writers"] == players, "sessions")
            require(h["rejects"] == {} and last < h["MOVE"] <= minute * 1200 * players, "activity")
            last = h["MOVE"]
            require(row["minMoves"] == 1200 * minute and row["lagMs"]["n"] == 1200 * minute * players,
                    "dispatch")
            require(row["invalid"] == 0 and len(row["decoded"]) == players, "sample gaps")
            require(all(r[2:] == [0, 0, 0, 63] for r in row["decoded"]), "cross-group traffic or roster")
            require(60 * minute - 1 <= row["generator"]["seconds"] <= 60 * minute + 10, "elapsed")
        require(0 <= event(name + "DrainMs") <= 10100, "drain")
        data = event(name)
        h = data["host"]
        require(seconds <= data["generator"]["seconds"] <= seconds + 12, "duration")
        require(h["minActive"] == h["active"] == h["reserved"] == h["writers"] == players, "active")
        require(h["MOVE"] == data["lagMs"]["n"] == players * seconds * 20, "moves")
        require(h["BLOCK"] == data["edits"] == data["editMs"]["n"] == players * seconds // 16, "edits")
        require(h["CHECKPOINT"] >= seconds // 60 and h["rejects"] == {}, "checkpoint/rejects")
        require(data["invalid"] == data["pending"] == data["outstanding"] == 0, "unresolved")
        require(data["poseMs"]["n"] == data["farPoseMs"]["n"] == players * (seconds - 1) * 20, "age")
        require(h["TICK"] == h["tickMs"]["n"] > 0, "ticks")
        views, near, far, overflow = h["visibility"]
        require(views > 0 and near == 24 * views and far == 39 * views and overflow == 0, "visibility")
        if name != "warmup":
            require(data["editMs"]["p95"] <= 150 and data["editMs"]["p99"] <= 300, "edits late")
            require(data["poseMs"]["p95"] <= 200 and data["lagMs"]["p99"] < 50, "movement late")
            require(h["tickMs"]["p99"] <= 35 and 0 < h["server"]["cores"] < 2.8, "headroom")
        ids = [r[0] for r in data["decoded"]]
        require(sorted(ids) == list(range(1, players + 1)), "identities")
        if not identities:
            identities.extend(ids)
        require(identities == ids[:64], "observers changed")
        rates = []
        movement = receipts = 0
        for index, (peer, moves, foreign, respawns, distance, visible) in enumerate(data["decoded"]):
            require(foreign == respawns == distance == 0 and visible == 63, "isolation")
            a, b, ordered, own, correction, reset = h["delivered"][str(peer)]
            require(a >= 44 * 24 * seconds * 16 and b >= 44 * 39 * seconds * 4, "cadence")
            require(ordered == 44 * seconds * (3 if index % 16 == 0 else 4), "ordered poses")
            require(own > 0 and correction >= 0 and reset == 0, "private traffic")
            total = a + b + ordered + own
            require(total == moves * 44, "decoded bytes")
            movement += total
            receipts += correction
            rates.append(total / seconds)
        sent = h["sentBytes"]
        require(movement == sent["MOVE"] and receipts == sent["EDIT_RESULT"] > 0, "sent bytes")
        require(all(not sent.get(k) for k in ("JOIN", "LEAVE", "RESPAWN")), "churn")
        return rates

    waves(64)
    phase("warmup", 64, 600)
    before = phase("baseline", 64, 600)
    waves(128)
    after = phase("steady", 128, 7200)
    growth = max(after[i] / before[i] - 1 for i in range(64))
    require(growth < 0.10 and abs(event("maxGrowth") - growth) < 1e-12, "growth")
    drain = event("drain")
    require(drain["active"] == drain["reserved"] == drain["writers"] == 0, "drain")
    end = event("complete")
    marker = object()
    require(end["mode"] == "full" and end["passed"] is True and next(rows, marker) is marker, "exit")
    print(f'{source["revision"]} 128 clients, 7200 s, maximum growth {growth:.5%}')


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
