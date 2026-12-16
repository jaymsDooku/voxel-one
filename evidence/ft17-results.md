# FT-017 · Share ordered visible detail work between depth and colour

FT-017 shares one ordered detail selection across depth and colour. The profile avoided 102,330 chunk visits while preserving page draws. 1080p median p95 rose 3.3% on llvmpipe. Keep this opt-in for physical GPU trials.

## Decision and workload

Use `-Dvoxel.sharedDetail=true` for the candidate. Timings used the common 2dfe2f5d harness with tracing and direct scene targets off. The measured p95 did not improve consistently at either resolution. Keep the legacy path as default, including the fallback for arbitrary callbacks, unsupported modes and more than 8,192 loaded chunks.

Separate 1080p traces on 202ef6ca compared the same build with reuse disabled and enabled. The control visited 204,134 entries with 144,429 column probes. The shared path visited 102,330 with 102,330 column probes. Its own counters recorded 102,330 repeated visits and 42,369 probes avoided across 116 frames. Streaming makes the exact loaded population vary between runs. Both submitted 12,026 depth pages and 12,026 colour pages. Reuse reduces CPU preparation, leaving all required draws intact.

With both architecture switches enabled, additional capped 3.3 and modern 4.5 replays each recorded 116 shared selections, 116 direct finishes, zero finish blits and 12,026 draws per pass. The three HD traces and both combined-mode diagnostics returned 100/100 samples per active pass. All five were identified as software.

## 1080p trials

Median per-run p50 was 483.9 → 474.2 ms, p95 607.2 → 627.5, p99 655.9 → 690.5, edit p95 1068.8 → 1130.5 and startup 11913.4 → 12148.3. P95 changes were +2.2%, +6.3% and +1.7%. No repeatable gain.

## Verification

26 Java tests, standalone replay checks, nine Python tests and eight GL smoke runs passed. Each GL version checked 3,448,620 HDR and depth values in shared mode, including 14 paired seeded comparisons. Coverage included meshless and replaced pages, mutation, callback cleanup, depth ties, overflow, opaque and seed-disabled fallback. In separate references the major 360p difference in view 3 exactly matches two prior lighting states below row 60. In HD, view 0 differed in lighting and view 7 in distant terrain appearance during streaming. No missing coverage, failed hits or lost edits were recorded. See the image counts, 1080p hashes and same-state checks.

## 640×360 trials

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 6139.7 (5711.1–6180.0) | 6636.6 (5702.8–6683.3) | +8.1% |
| Warm p50 | 91.6 (91.3–99.2) | 97.7 (95.1–103.8) | +6.6% |
| Warm p95 | 152.1 (151.1–159.8) | 166.1 (145.4–170.1) | +9.3% |
| Warm p99 | 202.7 (165.8–213.1) | 212.2 (158.1–232.7) | +4.7% |
| Visible edit p95 | 329.4 (262.0–363.1) | 316.5 (271.2–405.3) | -3.9% |
| Terrain query median | 2.5 (2.1–2.7) | 2.5 (2.2–2.6) | -1.4% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | +5.1% |
| Post query median | 6.4 (6.2–7.0) | 6.9 (6.7–7.1) | +8.0% |

Per-pair p95 changes were +11.8%, -3.8%, +3.9%.

## Test conditions

Base `2dfe2f5dd2cb12f823aa0c83b284ffa908a4672c` and candidate `202ef6ca89402163a114fe8e049900606dade4c8`. Run order was f17a1, f17b1, f17b2, f17a2, f17a3, f17b3. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 198677 of 2534400 pixels differed. 123467 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 121118 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft17-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-comparison.json) · [ft17-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-summary.csv) · [ft17-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-frames.csv) · [ft17-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-edits.csv) · [ft17-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-images.csv) · [ft17-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-hd-summary.csv) · [ft17-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-hd-frames.csv) · [ft17-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-hd-edits.csv) · [ft17-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-base-data.zip) · [ft17-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-candidate-data.zip) · [ft17-hd-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-hd-comparison.json) · [ft17-hd-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-hd-images.csv) · [ft17-hd-refs-a.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-hd-refs-a.zip) · [ft17-hd-refs-b.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-hd-refs-b.zip) · [ft17-smoke.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-smoke.zip) · [ft17-traces.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft17-traces.zip)
