# Voxel One • Dense district replay

**Hardware qualification remains open.** Both software paths completed the route, edits and reloads. Neither met the speed targets. The runner had no discrete GPU. Its memory counters cannot establish full transient CPU or GPU budgets.

[Story #265](https://github.com/jaymsDooku/voxel-one/issues/265) · [PR #296](https://github.com/jaymsDooku/voxel-one/pull/296) · [Replay instructions](https://github.com/jaymsDooku/voxel-one/blob/0e77063e97f57b5a47b44685b01d2f7da6aca92f/docs/density.md)

## The scene

The 112 × 112 block district contains 24 buildings, a park and generated terrain. A separate audit read each of the 8,220,835,840 positions from the saved scene through the previous client, using the authored window’s occupied cells at each of 608 placements. It found **3,007,365,056 occupied positions**. The 117,247,936 authored cells make up 3.9%. The remaining 2,890,117,120 come from generated terrain.

The count includes buried and occluded material. The 490 fixed chunks and the larger moving set of active chunks overlap. Never add these counts or sum them across frames. The maximum recorded near-detail submission was 24,475 quads. A quad can represent many cells.

The fixed scene and one shared window definition used 145,061 distinct reachable octree nodes, estimated at 4,683,432 bytes. That estimate excludes the rest of the game. The 1 GiB packed slab experiment is separate.

## Test conditions

- Revision `0e77063e97f57b5a47b44685b01d2f7da6aca92f`, seed 748291, V3, Linux x86-64, OpenJDK 21.0.13, Mesa 25.0.7 llvmpipe, AMD EPYC 9V45 host, four logical CPUs available, 16 GiB process environment, 5 GiB Java heap limit.
- 1920 × 1080 measured framebuffer, Low profile, horizon 512, detail 64, 64 MiB distant cache, scale 1. No AA, shadows, automatic exposure, vertical sync or recording during timings.
- Three fresh processes per API. Each sampled 120 seconds after cold initialization and 16 settling frames. Frame intervals include presentation. The sign test reads a rendered pixel and checks the world value and committed mesh. Each run includes five changes with undo. Five samples make p95 the maximum for that run.
- CPU and GPU memory columns are partial diagnostic counters. Peaks may overlap. No totals were inferred by adding them.

## Results

| GL | Run | Cold to ready (s) | Warm frames | p50 (ms) | p95 (ms) | p99 (ms) | Edit p95 (ms) |
|---|---|---:|---:|---:|---:|---:|---:|
| 4.5 | 1 | 21.20 | 95 | 1227.8 | 1805.4 | 1960.2 | 4029.3 |
| 4.5 | 2 | 22.27 | 91 | 1290.5 | 1837.0 | 2215.0 | 5277.5 |
| 4.5 | 3 | 21.75 | 90 | 1294.1 | 1920.7 | 2190.8 | 4276.8 |
| 3.3 | 1 | 22.45 | 94 | 1265.8 | 1822.8 | 2141.6 | 4228.1 |
| 3.3 | 2 | 20.89 | 91 | 1281.5 | 1904.8 | 1996.5 | 4079.9 |
| 3.3 | 3 | 20.89 | 94 | 1241.7 | 1761.4 | 2049.4 | 7141.4 |

All six processes completed every route segment, passed 4,097 collision samples and 128 road seam checks, and logged zero wrong sign hits, frames with missing quadtree area or failed detail coverage. All 30 sign changes reached the requested colour. All reloads matched the expected final digest `2eeaa1db6a4abee57166a7b1d8d8b6310b5a58a27c7f02970b22e706e22e3bf6`. The automated TLS test separately checked the fixture's 29,224 overrides, the model fingerprint, reconnect and server restart. These checks cover the tested route and samples only.

The highest observed process RSS was 2713.5 MiB and the highest tracked mesh allocation was 68.2 MiB. Full accounting of transient voxel storage and copies is still required.

## Remaining evidence

Repeat the same route on an 8 GiB discrete GPU with 16 GiB RAM and a second GPU vendor, covering both graphics paths. Check warm p95 ≤16.7 ms, p99 <33.3 ms, local edit visibility p95 <100 ms, CPU voxel memory including transients ≤6 GiB and GPU voxel memory ≤3 GiB. Preserve the correctness checks. No conclusion about discrete GPU throughput follows from these software measurements.

[Per-run summary](https://raw.githubusercontent.com/jaymsDooku/voxel-one/development-progress/evidence/den012-summary.csv) · [Frame observations](https://raw.githubusercontent.com/jaymsDooku/voxel-one/development-progress/evidence/den012-frames.csv) · [Edit latencies](https://raw.githubusercontent.com/jaymsDooku/voxel-one/development-progress/evidence/den012-edits.csv) · [Independent spatial audit](https://raw.githubusercontent.com/jaymsDooku/voxel-one/development-progress/evidence/den012-audit.csv)
