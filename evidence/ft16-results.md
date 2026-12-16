# FT-016 · Render directly to sampleable single-sample scene targets

FT-016 removes a full-scene copy and saves an estimated 23.7 MiB at 1080p without optical water. Median warm p95 rose 3.2% on llvmpipe. Keep the direct path opt-in for hardware trials.

## Default and evidence

Use `-Dvoxel.directScene=true` on the candidate only. Fresh timed processes used the common 9d6e39a4 replay source and tracing off. Separate same-head diagnostics using the new harness counted 116 finish blits with the flag off and zero with it on. All 116 frames finished directly with the flag enabled, also confirmed on capped GL 3.3 at 640×360. Scene storage at 1080p fell from 49,766,400 to 24,883,200 estimated bytes. The overall sampled target estimate in timed runs fell from 290,567,792 to 265,684,592. These are attachment estimates, not driver memory counters. Optical water retains a second snapshot allocation after first use until target replacement. MSAA retains the existing resolve.

## 1080p trials

Median per-run p50 was 476.5 → 469.9 ms, p95 608.5 → 628.2, p99 712.7 → 665.1, edit p95 1097.2 → 1119.4 and startup 11669.8 → 12012.8. The p95 changes were +7.8%, +3.6% and +0.5%. No repeatable gain. One paired trace on the new jar measured POST p95 at 61.79 → 65.18 ms on this software driver. Traces are diagnostic only. Test on the physical device before considering promotion.

## Correctness and work

38 focused Java tests, standalone replay checks and nine Python tests passed. DirectSceneSmoke compared 36 pairs with 2,861,028 matching values on each of GL 4.5 and capped 3.3, including HDR, D24, temporal history and final pixels. Both production RenderingSmoke runs reported direct=true, samples=1, zero finish blits and one water blit. See the smoke archive.

Differences in separate reference runs included changed streamed workloads and lighting. At 360p both versions of view 3 match earlier FT-006 lighting states pixel-for-pixel below the top 60 rows. At 1080p the largest change was the same room geometry lit in different colours in view 2. See the full comparison and hashes. There were no missing areas, hit errors or dropped edits. Timing and image checks do not establish physical GPU performance.

## 640×360 trials

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 5844.6 (5276.1–6051.4) | 6532.1 (6213.6–7013.8) | +11.8% |
| Warm p50 | 97.9 (91.3–101.1) | 102.0 (98.0–108.1) | +4.2% |
| Warm p95 | 163.1 (150.4–167.4) | 165.1 (165.0–165.8) | +1.2% |
| Warm p99 | 180.1 (176.1–187.8) | 194.4 (185.8–236.5) | +7.9% |
| Visible edit p95 | 292.2 (268.2–335.6) | 320.4 (299.3–419.1) | +9.6% |
| Terrain query median | 2.3 (2.2–2.4) | 2.3 (2.0–2.4) | +0.5% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | +17.8% |
| Post query median | 6.4 (5.8–7.0) | 7.3 (6.5–7.6) | +14.1% |

Per-pair p95 changes were +1.6%, -1.4%, +9.7%.

## Test conditions

Base `9d6e39a416eaf0660070102bd1d56f3fb0b0cf56` and candidate `f764c3570a0cb764bd2514ce6672315d438b3c3d`. Run order was f16a1, f16b1, f16b2, f16a2, f16a3, f16b3. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 198175 of 2534400 pixels differed. 123246 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 121001 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft16-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-comparison.json) · [ft16-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-summary.csv) · [ft16-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-frames.csv) · [ft16-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-edits.csv) · [ft16-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-images.csv) · [ft16-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-hd-summary.csv) · [ft16-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-hd-frames.csv) · [ft16-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-hd-edits.csv) · [ft16-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-base-data.zip) · [ft16-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-candidate-data.zip) · [ft16-hd-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-hd-comparison.json) · [ft16-hd-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-hd-images.csv) · [ft16-hd-refs-a.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-hd-refs-a.zip) · [ft16-hd-refs-b.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-hd-refs-b.zip) · [ft16-smoke.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-smoke.zip) · [ft16-traces.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft16-traces.zip)
