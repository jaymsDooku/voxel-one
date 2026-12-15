# FT-010 · Reduce repeated work in atmospheric perspective

FT-010. Three 1080p pairs improved warm p95 from a median 671.3 to 608.7 ms (9.3%). Six 640×360 pairs improved median p95 from 167.2 to 155.0 ms (7.2%). Mesa software rendering. The default uses both exact lighting lookups.

The main voxel shader reads ordinary lighting directly and uses the existing tree for refined cells. A reserved alpha tag distinguishes them. When sky data is stored in a 96×128 atlas, integer arithmetic calculates the same row and layer using constant divisors. Other dimensions keep the existing address calculation. Opt out with `-Dvoxel.coarseLight=false`. The shader retains the original atmospheric shell, shadow decisions, eight sample positions, extinction and scattering.

### Decision and trade-offs

The first implementation at 7404af1b accelerated the detail draw but increased 1080p p95 by 3.9% and p99 by 11.4% over six pairs. The camera can leave the currently available lighting volume. At those positions each sky lookup accessed the atlas using variable integer divisions. Separate same-state diagnostics isolated this path. Stalls could also occur with the experiment disabled. We added and remeasured the exact atlas address calculation. Experimental LUT sharing and endpoint checks did not justify shipping.

For the final implementation the three 1080p p95 changes were −9.3%, −1.9% and −17.1%. Median p50 fell from 484.9 to 472.6 ms, p99 from 730.9 to 701.0 ms and cold start from 12,460.8 to 11,703.0 ms. Edit p95 rose from 1,184.7 to 1,203.6 ms (+1.6%). The six smaller pairs below include two small p95 increases. The comparison tool labels these mixed.

### Rendering checks

All 34 focused Maven checks, replay schedule, LightingParitySmoke and StreamingUploadSmoke passed. The upload harness has a fixed GL 3.3 label. The lighting probe confirms the two Mesa contexts. Tests cover row and layer boundaries, nonzero prefix offsets, other atlas sizes, negative columns, coarse, packed leaf and refined nodes, blocked and lit surfaces. At identical scene state the original and candidate matched all 134,784,000 colour and depth values in 117 district draws on each GL path. Across 29 instrumented samples each path hit the new common atlas and both coarse and refined cells. Median paired detail draw ratios were 0.856 and 0.916 with alternating order. These synchronous diagnostics are excluded from wall measurements.

Across the six timed small pairs both paths averaged 105.22 visible chunks and 12,919 detail quads. Distant submissions averaged 96.35 and 96.71 as uploads progressed. No temporary roots, holes, lost edits, incorrect hits or reload failures. Each separate reference view had at most 37 pixels outside the changing FPS counter with a channel difference above eight.

### Entire roadmap with defaults

The cumulative comparison spans 14966da4 to 3eb785dc, including concurrent physics and atmosphere maintenance. FT-009’s optional distance lookup remains off. In the following fixed 100-frame Low runs, use three matched pairs for the small resolution and one fresh pair per GL path at 1080p. The single pairs are cross-checks and cannot establish repeatability.

| Resolution and GL | Warm p50 ms | Warm p95 ms | Warm p99 ms | Edit p95 ms |
| --- | ---: | ---: | ---: | ---: |
| 640×360 GL 4.5 | 95.9 → 97.1 | 155.4 → 153.2 | 184.0 → 200.3 | 306.8 → 252.6 |
| 1920×1080 GL 4.5 | 512.1 → 510.5 | 750.3 → 669.9 | 857.4 → 728.5 | 1046.1 → 1284.0 |
| 1920×1080 capped 3.3 | 486.8 → 470.6 | 679.8 → 597.5 | 873.1 → 650.6 | 1167.5 → 949.2 |

In the smaller cumulative series p99 rose 8.9% and cold start rose 8.2%. Visible chunk counts matched in all 300 frames. Three frames differed in submitted detail quads. The large reference difference at view 3 matched the two asynchronous sign lighting states previously isolated in #332, pixel for pixel below the top 60 rows. No density, LOD, sample count or resolution reductions. Physical GPU validation and the 16.7 ms target remain open under #265.

The next table covers FT-010 alone.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 6308.6 (5792.8–6422.0) | 6225.0 (5773.8–6755.0) | -1.3% |
| Warm p50 | 97.7 (91.9–109.9) | 97.1 (94.9–106.5) | -0.6% |
| Warm p95 | 167.2 (149.6–182.9) | 155.0 (146.5–173.1) | -7.2% |
| Warm p99 | 194.0 (175.8–225.7) | 192.0 (157.9–216.7) | -1.0% |
| Visible edit p95 | 301.2 (228.3–368.0) | 253.5 (220.8–345.7) | -15.8% |
| Terrain query median | 2.4 (2.2–2.8) | 2.5 (2.2–2.8) | +5.3% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | +8.6% |
| Post query median | 6.3 (6.2–7.4) | 6.8 (6.4–8.6) | +7.2% |

Per-pair p95 changes were +2.4%, -11.4%, -5.9%, -5.4%, -8.8%, +2.8%.

## Test conditions

Base `1f7577de0e4d94f0c36aac994b15252346ae846e` and candidate `3eb785dcc50c63a499c639503b1921d036f39f1d`. Run order was f10a1, f10b1, f10b2, f10a2, f10a3, f10b3, f10b4, f10a4, f10a5, f10b5, f10b6, f10a6. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 368 of 2534400 pixels differed. 320 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 84 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft10-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-comparison.json) · [ft10-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-summary.csv) · [ft10-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-frames.csv) · [ft10-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-edits.csv) · [ft10-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-images.csv) · [ft10-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-hd-summary.csv) · [ft10-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-hd-frames.csv) · [ft10-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-hd-edits.csv) · [ft10-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-base-data.zip) · [ft10-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-candidate-data.zip) · [ft10-checks.txt](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-checks.txt) · [ft10-atlas-parity45.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-atlas-parity45.csv) · [ft10-atlas-parity33.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-atlas-parity33.csv) · [ft10-atlas-measure45.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-atlas-measure45.csv) · [ft10-atlas-measure33.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-atlas-measure33.csv) · [ft10-marker-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-marker-comparison.json) · [ft10-marker-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-marker-hd-summary.csv) · [ft10-marker-combo-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-marker-combo-summary.csv) · [ft10-cumulative.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-cumulative.json) · [ft10-cumulative-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-cumulative-summary.csv) · [ft10-cumulative-hd.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-cumulative-hd.zip) · [ft10-cumulative45-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-cumulative45-summary.csv) · [ft10-cumulative33-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft10-cumulative33-summary.csv)

### Merged build

Master 5335251a passed 62 focused Maven tests, lighting parity and streaming upload checks on both Mesa contexts. A further 100-frame 1080p Low test on GL 4.5 measured 457.0 / 573.5 / 617.6 ms warm p50 / p95 / p99 and 1028.1 ms edit p95. All three actions appeared, the save reloaded and coverage and hits passed. This integration check includes unrelated changes merged during the story. It is a single observation, excluded from paired results.

[Merge verification](ft10-integrated.txt) · [Shadow experiment](ft9-results.md) · [Initial comparison runs](ft9-base-data.zip)
