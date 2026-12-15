# FT-001 · Compare fixed camera routes and attribute frame costs

[Story #305](https://github.com/jaymsDooku/voxel-one/issues/305) · [PR #312](https://github.com/jaymsDooku/voxel-one/pull/312)

FT-001 adds a fixed route and separate reference captures. Four 100-frame software trials passed. With unchanged game code, median p95 was 366.0 ms on the base and 371.5 ms on the candidate. This establishes a noise baseline, with no speedup claimed.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 7517.9 (7413.9–7622.0) | 7639.8 (7499.1–7780.4) | +1.6% |
| Warm p50 | 267.5 (259.1–275.9) | 260.4 (258.3–262.5) | -2.7% |
| Warm p95 | 366.0 (357.7–374.4) | 371.5 (359.6–383.4) | +1.5% |
| Warm p99 | 530.0 (447.4–612.7) | 402.0 (390.2–413.9) | -24.1% |
| Visible edit p95 | 982.3 (799.1–1165.5) | 786.3 (786.0–786.6) | -20.0% |
| Terrain query median | 6.2 (5.7–6.6) | 5.1 (5.1–5.1) | -17.2% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | +7.3% |
| Post query median | 6.1 (5.7–6.5) | 6.3 (6.1–6.4) | +3.3% |

Per-pair p95 changes were +2.4%, +0.5%.

## Test conditions

Base `32bb110760063ae03815ff7061aa66d3fc20439e` and candidate `e9912fa025ac5a331b9ab623d347a5f725bf2654`. Run order was f1a1, f1b1, f1b2, f1a2. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 8633 of 2534400 pixels differed. 1191 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 1075 pixels over the eight-level threshold. This secondary metric is diagnostic only.

The standalone replay scheduling tests and all 14 focused Maven tests passed. The captured lobby view at index 54 matched exactly. Most visual variation was in the overhead views as distant terrain streamed. The benchmark code lives outside the game jar.

A separate 1080p, 120-second GL 4.5 run of the original time-based harness at 32bb1107 missed the final edit acknowledgement despite a matching save. It is excluded from valid results. The GL 3.3 reference completed five actions with p95 1,852 ms. These are separate from the fixed comparisons.

[summary](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft1-summary.csv) · [frames](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft1-frames.csv) · [edits](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft1-edits.csv) · [images](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft1-images.csv)
