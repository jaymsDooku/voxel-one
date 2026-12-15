# FT-013 · Sample only contributing material projections on voxel faces

FT-013 trial rejected after warm p95 rose 8.0% at 640×360 and 1.9% at 1080p on Mesa software. PR #396 retains the filter regression test and findings. Production unchanged.

The tables describe the rejected trial 904b00c2 vs aa3a30c3. It samples one material projection for generated constant-normal, axis-aligned faces with a general fallback for all other meshes. A preliminary explicit-gradient variant changed the filtered texture and was discarded. The trial retained implicit gradients and the exact triplanar weight.

### 1080p frame and edit times

| Metric | Base ms | Trial ms |
| --- | ---: | ---: |
| Warm p50 | 552.9 | 495.7 |
| Warm p95 | 684.8 | 697.5 |
| Warm p99 | 787.2 | 758.7 |
| Visible edit p95 | 1148.6 | 1382.8 |
| Cold start | 11953.9 | 13588.6 |

All three 1080p p95 changes were slower (+17.9%, +0.1%, +1.9%). All six 640×360 pairs had slower edit visibility in milliseconds despite still requiring two frames per edit. Time to first warm frame also increased. The initial baseline and late trials varied considerably in absolute time. The #311 output reports medians of paired changes, whereas the tables use changes between run medians.

### Verification

The trial passed 34 focused tests, 256 material cases per GL path and opaque detail smoke checks. In the full district an untimed diagnostic drew the base and trial against the same state, alternating which program went first. Both GL 4.5 and capped 3.3 matched all 134,784,000 raw colour and depth values in 117 draws. At frame 93, pixel (130,15) from the lower left had nonfinite RGB in **both** outputs and with the feature switched off. This is an existing defect, separate from the zero raw differences. The 11 independent screenshots varied mainly in the HUD and distant uploads at views 7 and 8. Both builds averaged 105.22 visible chunks with no temporary roots.

The diagnostic marked which branch actually ran in 29 draws. Of 6,290,389 sampled detail pixels, 1,587,072 used X, 2,208,858 used Y and 2,494,459 used Z on each GL path. Despite median synchronous detail-draw ratios of 0.953 and 0.968, complete wall frames did not improve. These isolated draw times include explicit synchronisation and are excluded from the benchmark.

Final head 2ad93b64 includes the test-only experiment and documentation. Production sources match the starting revision. Rebuilt standalone tests passed both GL contexts and 34 unit tests passed. Single integration runs on the final head gave 155.9 ms and 624.3 ms p95 respectively. These are consistency checks only.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 5909.6 (5364.6–6361.9) | 6488.5 (5398.8–7611.5) | +9.8% |
| Warm p50 | 95.0 (90.0–96.9) | 95.2 (87.7–112.0) | +0.2% |
| Warm p95 | 142.9 (137.6–161.6) | 154.3 (145.3–175.7) | +8.0% |
| Warm p99 | 190.6 (154.2–226.4) | 197.7 (165.6–212.4) | +3.7% |
| Visible edit p95 | 243.1 (216.5–262.7) | 302.5 (249.6–365.1) | +24.4% |
| Terrain query median | 2.3 (2.0–2.5) | 2.3 (2.1–3.0) | +1.5% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | +9.4% |
| Post query median | 6.6 (5.9–7.0) | 7.0 (6.3–8.5) | +6.2% |

Per-pair p95 changes were +27.7%, +4.2%, -3.1%, +25.4%, -5.7%, +8.0%.

## Test conditions

Base `aa3a30c34c21b6c17c38cf0e449d878fe1f393c6` and candidate `904b00c2568675bdabdb31eae58329235deab0d0`. Run order was f13a1, f13b1, f13b2, f13a2, f13a3, f13b3, f13b4, f13a4, f13a5, f13b5, f13b6, f13a6. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 1977 of 2534400 pixels differed. 529 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 179 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft13-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-comparison.json) · [ft13-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-summary.csv) · [ft13-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-frames.csv) · [ft13-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-edits.csv) · [ft13-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-images.csv) · [ft13-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-hd-summary.csv) · [ft13-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-hd-frames.csv) · [ft13-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-hd-edits.csv) · [ft13raw-check45-Parity.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13raw-check45-Parity.csv) · [ft13raw-check45-Measure.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13raw-check45-Measure.csv) · [ft13raw-check33-Parity.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13raw-check33-Parity.csv) · [ft13raw-check33-Measure.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13raw-check33-Measure.csv) · [ft13-final.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-final.zip) · [ft13-control.txt](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-control.txt) · [ft13-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-base-data.zip) · [ft13-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft13-candidate-data.zip)
