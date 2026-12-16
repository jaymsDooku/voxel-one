# FT-015 · Trace GPU pass timings back to their source frames

FT-015 adds opt-in per-frame GPU timestamps. All seven active passes had full warm coverage on llvmpipe. No repeatable warm speedup. Full 1080p replays flagged slower startup, which did not reproduce in isolated startup checks.

## Trace and correctness

19 targeted Java tests, standalone replay checks and nine Python tests passed. Delayed and saturated queries, missing samples, cleanup, rejected mixed-run CSVs and diagnostic exclusion were covered. On a9f27ac1 all seven active stages returned 100/100 warm samples in each of the GL 4.5 and capped GL 3.3 small runs and the GL 4.5 HD run. Disabled shadows and probes were absent. At 1080p the six slowest DETAIL observations came from views 7 and 8. DETAIL p95 was 132.25 ms and POST p95 was 70.46 ms in one diagnostic replay. These intervals can include idle gaps. They cannot be summed or substituted for wall time. The validator identified software rendering. See docs/density.md for collection on physical hardware.

## 1080p wall timings with tracing disabled

Four pairs with the same ca965ef7 harness. Median per-run p50 was 493.1 → 489.2 ms, p95 650.4 → 661.9 ms, p99 733.3 → 724.4 ms and edit p95 1141.7 → 1262.0 ms. Individual p95 changes were +1.2%, −2.3%, +4.3% and +8.2%. No repeatable warm improvement. The primary three pairs and additional reverse-order pair are all included. No density, shader, draw order, LOD or resolution changes.

**Startup warning.** Startup through warm readiness increased in all four HD pairs from a median 11.98 s to 13.15 s. This crosses the screening threshold. In a separate six-pair startup-only check the difference did not repeat. A single precompiled replay launched both jars from the same directory through all 16 settling frames and stopped at warm readiness. The medians were 12.22 s and 12.29 s with three pairs in each direction. One earlier trial of this shortened external diagnostic failed during shutdown and was excluded before the six pairs. The full-replay startup signal remains unexplained. Monitor on physical hardware. Capture is disabled by default and the ordinary path does not allocate trace queries.

## Reference review

At 360p the dominant difference was the view 4 lighting state. Below the first 60 rows each side agrees with a previously observed state from FT-006 within seven pixels over threshold. At 1080p the larger differences were visible lighting transitions, especially in views 0 and 10. On repeating both builds, view 10 on the original build also became bright, and the largest difference moved to view 1. HUD, streaming, and asynchronous lighting varied in independent processes. There is no new rendering path in this PR with tracing off. The archives include the small PNGs, full resolution hashes, difference counts, run data and GPU traces. See the recheck archive for the fourth pair and repeated references.

## 640×360 wall timings with tracing disabled

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 5932.8 (5792.3–6518.6) | 5971.5 (5401.9–6751.7) | +0.7% |
| Warm p50 | 102.1 (100.3–103.7) | 96.5 (95.1–104.3) | -5.5% |
| Warm p95 | 175.6 (155.7–181.6) | 155.3 (143.8–159.3) | -11.6% |
| Warm p99 | 201.2 (184.6–260.9) | 166.1 (155.0–193.9) | -17.5% |
| Visible edit p95 | 249.9 (243.0–280.5) | 272.8 (220.9–316.0) | +9.1% |
| Terrain query median | 2.3 (2.3–2.5) | 2.5 (2.2–2.6) | +6.6% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | -8.6% |
| Post query median | 7.1 (6.9–7.3) | 6.9 (6.5–7.1) | -2.2% |

Per-pair p95 changes were -20.8%, -11.6%, +2.3%.

## Test conditions

Base `ca965ef7eaddfddcadc46d25e7b5be2e2b75b4cf` and candidate `a9f27ac10bdc72c7b1d9474f7d8ba4768fb06097`. Run order was f15a1, f15b1, f15b2, f15a2, f15a3, f15b3. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 92742 of 2534400 pixels differed. 28619 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 28182 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft15-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-comparison.json) · [ft15-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-summary.csv) · [ft15-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-frames.csv) · [ft15-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-edits.csv) · [ft15-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-images.csv) · [ft15-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-hd-summary.csv) · [ft15-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-hd-frames.csv) · [ft15-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-hd-edits.csv) · [ft15-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-base-data.zip) · [ft15-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-candidate-data.zip) · [ft15-hd-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-hd-comparison.json) · [ft15-hd-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-hd-images.csv) · [ft15-hd-refs-a.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-hd-refs-a.zip) · [ft15-hd-refs-b.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-hd-refs-b.zip) · [ft15-recheck.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-recheck.zip) · [ft15-cold.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-cold.csv) · [ft15-traces.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft15-traces.zip)
