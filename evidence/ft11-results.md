# FT-011 · Avoid redundant clear-sky shading in the dense district

FT-011 retained the existing clear-sky default. The trial tied at 155.3 ms p95 across six 640×360 pairs and went from 650.2 to 655.8 ms across three 1080p pairs on Mesa software rendering.

The tables measure the rejected trial 4c59df87. Final head 19713091 contains only the expanded regression test and documentation. The game code matches base 9c6e255e. An additional run of the final default at 640×360 measured p50/95/99 of 93.8/149.3/170.8 ms. No speedup is claimed. Two supplementary pairs failed revision consistency because the developer committed during the run. They were excluded and both pairs repeated in isolated worktrees. All scheduled frames and edits finished.

### 1080p trial, three pairs

| Metric | Base ms | Trial ms |
| --- | ---: | ---: |
| Warm p50 | 505.0 | 503.7 |
| Warm p95 | 650.2 | 655.8 |
| Warm p99 | 724.7 | 708.9 |
| Visible edit p95 | 1271.6 | 1211.2 |
| Cold start | 13142.7 | 14010.5 |

Pairwise p95 changes were +10.9%, −8.3% and +0.3%. Sky deferral went from zero to all 300 warm frames. Mean detail quads were 12,919.42 and 12,919.41. The delayed atmosphere query fell, but frame times did not improve consistently. Sky remains eager with clouds off unless explicitly enabled with `-Dvoxel.lateSky=true`.

### Visual review

All 34 focused tests and 20 GL smoke invocations passed on the final code. Identical-state HDR and depth including subsequent blending matched for deferred and eager skies in perspective and orthographic scenes with jitter, near and distant surfaces and open pixels. Tested both GL 4.5 and capped 3.3 on Mesa, including explicit overrides, clouds on/off, far-plane ties, depth disabled and the opaque-detail path.

The replay comparison flagged live references for inspection. View 3 below the top 60 rows matched the two earlier sign lighting states from #332 exactly. View 4 matched those states within two pixels over the eight-level threshold. The repeat with unchanged production code reproduced the large view 3 difference. Streaming and HUD changes also affect comparisons between processes. In all 1,200 warm 640×360 frames depth and submitted detail counts agreed with no temporary roots. Mean visible chunks matched at 105.22.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 6265.7 (5504.9–6906.5) | 6222.7 (5489.0–6515.4) | -0.7% |
| Warm p50 | 98.9 (93.9–114.7) | 93.4 (88.3–105.5) | -5.6% |
| Warm p95 | 155.3 (138.7–213.7) | 155.3 (145.1–176.1) | +0.0% |
| Warm p99 | 189.9 (158.3–281.3) | 185.0 (163.2–212.5) | -2.6% |
| Visible edit p95 | 301.7 (238.1–401.4) | 294.5 (216.9–336.0) | -2.4% |
| Terrain query median | 2.6 (2.4–3.0) | 2.5 (2.3–3.0) | -3.5% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.0 (0.0–0.0) | -92.6% |
| Post query median | 6.7 (6.2–8.8) | 6.7 (6.1–7.7) | -0.1% |

Per-pair p95 changes were -3.5%, +18.6%, -5.2%, -17.6%, +4.9%, -7.9%.

## Test conditions

Base `9c6e255ec90ea6b802260b6667209eac2294b1f6` and candidate `4c59df8720a5677db44ebab626c505401537dcd9`. Run order was f11a1, f11b1, f11b2, f11a2, f11a3, f11b3, f11b4, f11a4, f11a5, f11b5, f11b6, f11a6. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 292078 of 2534400 pixels differed. 151607 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 149218 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft11-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-comparison.json) · [ft11-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-summary.csv) · [ft11-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-frames.csv) · [ft11-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-edits.csv) · [ft11-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-images.csv) · [ft11-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-hd-summary.csv) · [ft11-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-hd-frames.csv) · [ft11-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-hd-edits.csv) · [ft11-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-base-data.zip) · [ft11-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-candidate-data.zip) · [ft11-smoke.txt](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-smoke.txt) · [ft11-final-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-final-summary.csv) · [ft11-final-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-final-frames.csv) · [ft11-repeat.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft11-repeat.csv)
