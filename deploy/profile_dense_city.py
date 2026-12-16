#!/usr/bin/env python3
"""Validate a diagnostic DenseCityReplay run and summarize issuing-frame GPU times."""
import argparse
import json
import re
from collections import Counter
from pathlib import Path

from compare_dense_city import rank, require, rows, validate_run

PASSES = "SHADOWS PROBES SKY SEED FAR DETAIL MODELS WATER POST".split()
REQUIRED = {"SKY", "FAR", "DETAIL", "MODELS", "WATER", "POST"}
STATES = "ok invalid tail absent dropped unsupported".split()


def device(vendor, renderer, version):
    driver = f"{vendor} {renderer} {version}".lower()
    if re.search(r"llvmpipe|softpipe|swiftshader|swrast|software|gdi generic|lavapipe|mesa x11", driver):
        return "software"
    if re.search(r"virtio|virgl|virtual|vmware|angle|zink|remote|parallels|d3d12", driver):
        return "unknown"
    for make, model in (("nvidia", "geforce|quadro|rtx"), ("amd|ati technologies", "radeon"),
                        ("intel", "iris|uhd|arc |hd graphics")):
        if re.search(make, vendor.lower()) and re.search(model, renderer.lower()):
            return "hardware_candidate"
    return "unknown"


def interval(row, bits, remaining):
    state = row["status"]
    delay = int(row["delay_frames"])
    require(state in STATES and (state == "unsupported") == (bits == 0), "inconsistent query support")
    require(0 <= delay <= remaining and (delay > 0) == (state in ("ok", "invalid", "tail")), "invalid delay")
    require(state != "tail" or delay == remaining, "premature tail")
    raw = row["start_ns"], row["end_ns"], row["elapsed_ns"]
    if raw == ("-", "-", "-"):
        require(state != "ok", "missing timestamps")
        return None
    start, end = map(int, raw[:2])
    require(0 <= start < 2**bits and 0 <= end < 2**bits, "invalid counter")
    elapsed = end-start
    if 0 < elapsed < 2**63:
        require(state == "ok" and str(elapsed) == raw[2], "incorrect duration")
        return elapsed
    require(state == "invalid" and raw[2] == "-", "unmarked invalid timestamp")
    return None


def summarize(directory):
    revision, meta, _, _, stats, _ = validate_run(directory, "gpu", set())
    require(meta["run_id"] == stats["run_id"], "mismatched run metadata")
    bits = int(meta["timestamp_bits"])
    require(0 <= bits <= 64, "invalid timestamp precision")
    frames = list(rows(directory/"frames.csv"))
    expected = {(r["phase"], r["frame"]): (r["segment"], len(frames)-i, set(PASSES))
                for i, r in enumerate(frames)}
    counts = {(phase, name): Counter(dict.fromkeys(STATES, 0))
              for phase in ("cold", "warm") for name in PASSES}
    delays = {key: [] for key in counts}
    samples = {key: [] for key in counts}
    for row in rows(directory/"gpu.csv"):
        require(row["run_id"] == stats["run_id"], "foreign GPU sample")
        phase, name = row["phase"], row["pass"]
        segment, remaining, unseen = expected[phase, row["frame"]]
        require(row["segment"] == segment and name in unseen, "wrong segment, duplicate or unknown pass")
        unseen.remove(name)
        value = interval(row, bits, remaining)
        key = phase, name
        counts[key][row["status"]] += 1
        if row["status"] in ("ok", "invalid"):
            delays[key].append(int(row["delay_frames"]))
        if value is not None:
            samples[key].append(value)
    require(all(not unseen for _, _, unseen in expected.values()), "missing query rows")
    result = {"cold": {}, "warm": {}}
    for (phase, name), counter in counts.items():
        key = phase, name
        values = samples[key]
        attempted = sum(counter.values())-counter["absent"]-counter["unsupported"]
        result[phase][name] = dict(counts=counter, frames=sum(counter.values()),
                                   coverage=len(values)/attempted if attempted else None,
                                   delayed_over_one=sum(d > 1 for d in delays[key]),
                                   max_delay_frames=max(delays[key], default=None),
                                   **{f"p{p}_ns": rank(values,p) if values else None for p in (50,95,99)})
    complete = all(v["counts"]["ok"] == v["frames"] for k,v in result["warm"].items() if k in REQUIRED)
    return dict(revision=revision, run_id=stats["run_id"], settings=meta, phases=result,
                device=device(meta["gl_vendor"],meta["gl_renderer"],meta["gl_version"]),
                capture="unsupported" if bits == 0 else "complete_required_warm" if complete else "partial",
                hardware_qualified=False, timing_valid=False)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    print(json.dumps(summarize(parser.parse_args().directory), indent=2))
