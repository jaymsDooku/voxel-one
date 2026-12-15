# FT-008 · Prioritize visible edits and verify whole-route frame times

FT-008. All 36 timed sign edits and undos across ordinary and backlogged candidate runs first appeared on the next frame. Backlogged edit p95 fell from 525.9 to 267.0 ms while frame p95 changed from 154.6 to 155.0 ms. Software rendering only.

## Mesh replacement

Reuse immutable loaded neighbours for fractional snapshot borders. Only an edit touching a chunk face invalidates the neighbouring mesh there. Full chunk attach and unload still invalidate every face. Worker count, queue order, revision checks, previous mesh retention and upload limits are unchanged. All 51 focused Maven checks passed plus replay schedule tests. Cases include unloaded partial faces, negative coordinates, deadline and cell limits, rapid undo, stale jobs, fairness and reload.

The first three ordinary 640×360 pairs had a 12.9% median p95 increase. We kept every run, doubled both small series and expanded 1080p to three pairs to check repeatability. The additional ordinary pairs all moved the other way. Across all six, frame p95 was 0.6% higher and edit p95 21.4% lower. Detail uploads over the first 33 frames fell from a median 1,069,200 to 164,592 bytes. At 1080p median p50 increased from 461.9 to 483.7 ms, p95 fell from 695.1 to 637.4 ms and p99 fell from 763.0 to 752.1 ms. Edit p95 fell from 1746.8 to 1173.2 ms. Frame timing remains mixed. We retain this change for repeatable next-frame edits without a consistent p95 regression.

For the six extra pairs with `-Dbacklog=true`, use this PR’s replay on both jars. It queues six surrounding installed meshes for replacement per action alongside normal streaming. All 18 remained covered and were replaced by warm index 27–28, compared to 36–44 originally. No disk or network delay is simulated. Median p50/p95/p99 changed from 94.6/154.6/182.3 to 100.1/155.0/187.2 ms. The 5.8% increase in median p50 is a trade-off. Edit p95 improved in every pair. The ordinary and backlog series preserved visible chunks on every paired frame. Small changes in submitted quads track mesh arrival, with no temporary roots or missing coverage. Ordinary reference views had no more than 9 pixels per view outside the counter differing by over eight levels. The larger backlog difference at view 3 matches the asynchronous sign lighting seen in #332.

## Entire roadmap

From `da09816a` to `d14e1cec`, three matched fixed 100-frame pairs at 640×360 using the same replay source, settings and three actions reduced median p50/p95/p99 from 255.2/376.4/389.3 to 101.5/164.8/201.6 ms. Edit p95 fell from 883.7 to 317.7 ms. The tool flags image and workload differences. Views 2 and 3 below the HUD match the delayed sign lighting state observed in #332. Distant uploads, the FPS counter and earlier mesh replacements also vary. All 300 matched warm frames retained identical visible chunk counts. The 3,007,365,056 occupied positions include buried cells.

One complete 120-second 1920×1080 Low trial per build and GL path had five visible edits, all eleven segments, zero missing frames, failed frames or wrong hits, and successful reload. Frame counts differ because the route is time-based. Each result below is a single observation per side on the same Mesa llvmpipe software driver.

| GL | Warm frames | p50 ms | p95 ms | p99 ms | Edit p95 ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| 4.5 | 86 → 253 | 1377 → 461 | 2063 → 635 | 2345 → 744 | 7133 → 1216 |
| Capped 3.3 | 87 → 245 | 1387 → 477 | 1818 → 655 | 2029 → 759 | 4669 → 1228 |

The 16.7 ms frame and 100 ms edit targets remain unmet on this host. Physical GPU performance, other graphics profiles and peak allocation qualification remain open under #265. The following table covers FT-008 alone.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 5874.6 (5853.7–6647.0) | 6063.4 (5834.7–7165.8) | +3.2% |
| Warm p50 | 101.3 (94.5–111.0) | 104.0 (95.5–108.6) | +2.6% |
| Warm p95 | 163.2 (144.5–176.7) | 164.2 (148.7–173.9) | +0.6% |
| Warm p99 | 191.4 (166.9–265.0) | 193.9 (161.8–226.4) | +1.3% |
| Visible edit p95 | 396.6 (348.1–498.2) | 311.7 (250.8–385.1) | -21.4% |
| Terrain query median | 2.4 (2.2–3.1) | 2.5 (2.4–2.8) | +7.0% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | -3.5% |
| Post query median | 6.5 (6.0–6.9) | 6.9 (6.1–7.1) | +4.8% |

Per-pair p95 changes were +19.2%, -1.2%, +14.0%, -6.0%, -8.6%, -6.1%.

## Test conditions

Base `5568f87ba477786b0ba874eed17ab232e409fffa` and candidate `d14e1cec45e92c2e5198aacb0bb5be9234659ea5`. Run order was f8a1, f8b1, f8b2, f8a2, f8a3, f8b3, f8b4, f8a4, f8a5, f8b5, f8b6, f8a6. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 330 of 2534400 pixels differed. 286 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 22 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft8-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-comparison.json) · [ft8-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-summary.csv) · [ft8-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-frames.csv) · [ft8-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-edits.csv) · [ft8-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-images.csv) · [ft8-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-hd-summary.csv) · [ft8-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-hd-frames.csv) · [ft8-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-hd-edits.csv) · [ft8-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-base-data.zip) · [ft8-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-candidate-data.zip) · [ft8-screen-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-screen-summary.csv) · [ft8-backlog.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-backlog.json) · [ft8-backlog-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-backlog-data.zip) · [ft8-backlog-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-backlog-summary.csv) · [ft8-cumulative.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-cumulative.json) · [ft8-cumulative-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-cumulative-summary.csv) · [ft8-1080p.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-1080p.csv) · [ft8-1080p-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft8-1080p-data.zip)

## Integration check after merge

PR #339 merged at 034c7685. Master 14966da4 also contained concurrent transport changes from #338 and #340. On that build, 43 focused tests passed and DetailDepthSmoke and LightingParitySmoke both passed on GL 4.5 and capped 3.3. A further 100-frame 1080p GL 4.5 run measured 498.6 / 679.8 / 793.1 ms warm p50 / p95 / p99 and 1281.6 ms edit p95, with three correct actions, no gaps or wrong hits and a successful save reload. This single check is separate from the paired results above.

The independent reviewer confirmed that backlog p50 increased in all six pairs, while backlog frame p95 rose three times and fell three times. Edit p95 improved in all six pairs.

[Integrated build checks](ft8-integrated.txt) · [Starting build trials](ft6-base-data.zip) · [Depth results](ft6-results.md) · [Lighting results](ft7-results.md)
