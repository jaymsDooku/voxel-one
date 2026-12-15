"""Render the two PHY-023 JSON reports. Requires Matplotlib."""
import json
from pathlib import Path
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.ticker import FuncFormatter, NullLocator

source = Path(sys.argv[1] if len(sys.argv) > 1 else "docs/physics-scaling")
headless, compute = [json.loads((source / f"physics-{name}.json").read_text())
                     for name in ("scaling", "compute")]
if headless["revision"] != compute["revision"]:
    raise ValueError("Use reports from the same revision")

ink = "#1b3345"
plt.rcParams.update({"font.family": "DejaVu Sans", "text.color": ink,
                     "axes.labelcolor": ink, "xtick.color": ink, "ytick.color": ink,
                     "svg.fonttype": "none", "svg.hashsalt": "PHY-023"})
fig, charts = plt.subplots(3, 2, figsize=(13, 12))
fig.subplots_adjust(left=.09, right=.97, top=.832, bottom=.09, wspace=.25, hspace=.8)
fig.text(.06, .958, "Physics scaling", weight="bold", fontsize=24)
fig.text(.06, .933, f"Seed {headless['seed']}   /   {headless['samples']} measured ticks per point   /   "
         f"{headless['processors']} logical CPUs", fontsize=12)
# The native report appends the OpenGL version after the renderer name.
renderer = compute["renderer"].partition(" / ")[0]
fig.text(.06, .911, f"OpenGL renderer  •  {renderer}", fontsize=11)
fig.text(.06, .025, f"Revision {headless['revision'][:12]}   •   Independent worlds join every tick. "
         "Compute includes upload and blocking readback.", fontsize=10)


def chart(ax, title, xlabel, series, memory=False, log=False):
    ax.set_title(title, loc="left", pad=35, weight="bold", fontsize=13)
    offset = 2 if memory else 0
    for (data, task, label), color, marker in zip(series,
            ["#075a9c", "#bf4225", "#00826b", "#764ba2"][offset:], ["o", "s", "^", "D"][offset:]):
        rows = [r for r in data["measurements"] if r["task"] == task]
        values = [r["p50Bytes"]/1024 if memory else r["p95Ns"]/1000 for r in rows]
        ax.plot(range(len(rows)), values, label=label, lw=2.3, marker=marker, ms=6, color=color)
    ax.set_xticks(range(len(rows)), [f"{r['size']:,}" for r in rows])
    ax.set_xlabel(xlabel)
    ax.set_ylabel("Median allocated KiB" if memory else "p95 µs" + (" (log)" if log else ""))
    if log:
        ax.set_yscale("log")
        ax.yaxis.set_major_formatter(FuncFormatter(lambda n, _: f"{n:g}"))
        ax.yaxis.set_minor_locator(NullLocator())
    else:
        ax.set_ylim(bottom=0)
    ax.grid(axis="y", color="#d7e0e7")
    ax.set_axisbelow(True)
    ax.spines[:].set_visible(False)
    ax.legend(loc="lower left", ncol=len(series), bbox_to_anchor=(0,1.01),
              borderaxespad=0, frameon=False, columnspacing=1, fontsize=9)


h = headless
grid = [(h, "grid-fresh", "Fresh grid"), (h, "grid-reused", "Reused grid")]
mixed = [(h, "mixed-full", "Full rate"), (h, "mixed-bands", "Scheduled"), (h, "water", "Water alone")]
chart(charts[0,0], "Cell processing", "Cells", [(h, "sparse", "Octree"), (h, "collider", "Colliders")] + grid)
chart(charts[0,1], "Broadphase allocations", "Cells", grid, memory=True)
chart(charts[1,0], "Parallel stepping", "Independent worlds",
      [(h, f"islands-{n}", "Serial" if n == 1 else f"{n} workers") for n in (1,2,4)])
chart(charts[1,1], "District workload", "Districts", mixed)
chart(charts[2,0], "Headless integration", "Particles per batch",
      [(h, "cpu", "CPU"), (h, "fallback", "Automatic fallback")], log=True)
chart(charts[2,1], "OpenGL integration", "Particles per batch",
      [(compute, "cpu", "CPU"), (compute, "gl43", "Compute shader")], log=True)
fig.savefig(source / "curves.svg", metadata={"Date": None})
svg = source / "curves.svg"
svg.write_text("".join(line.rstrip() + "\n" for line in svg.read_text().splitlines()))
