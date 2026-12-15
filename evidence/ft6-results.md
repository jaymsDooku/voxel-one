# FT-006 · Reject hidden terrain before expensive shading

FT-006. The guarded default lowered median warm p95 from 376.4 to 195.1 ms (48.2%) at 640×360. A single 1080p pair fell from 2,277.2 to 965.5 ms. Both use Mesa software rendering.

The prepass uses the final visible mesh, preserving material discard, the LESS depth test and the original colour order. In all 300 warm candidate frames the prepass matched the colour pass quad count. Both sides averaged 105.22 visible chunks and 12,919 detail quads. Average draws rose from 251 to 355. Distant submissions varied from 96.51 to 94.47 per frame as uploads finished at different times. No temporary roots in the timed frames. On the same candidate with `-Dvoxel.detailDepth=false`, p95 was 347.8 ms. The older 1080p base harness lacked the three depth telemetry columns. No other route or graphics change.

All 16 focused Maven tests and the replay schedule test passed. DetailDepthSmoke passed with the default, opt-out and optional opaque shader fallback on Mesa 4.5 and capped 3.3. A separate instrumented GL 4.5 check on 91aef959 (the same enabled rendering code before its default changed) compared off and on with the prepared scene, sky and LOD transition time held fixed. Zero differences in 134,784,000 HDR colour and depth values across 117 terrain draws.

The comparison tool flags changed work and reference images. The large differences at views 2–5 match asynchronous lighting from the edited sign. In two untimed diagnostic runs the light at (6,28,18) turned blue at warm index 49 off and 69 on. Elapsed time was 15.03 and 11.03 seconds respectively. The same brick colours reproduced across modes with matching light state. This delay remains visible in both builds. Additional small differences include the HUD and distant updates. Real GPU draw overhead still needs #265.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 7683.4 (7522.0–8112.3) | 6511.4 (6307.7–6997.9) | -15.3% |
| Warm p50 | 255.2 (253.8–278.4) | 126.3 (125.6–131.2) | -50.5% |
| Warm p95 | 376.4 (358.0–406.6) | 195.1 (194.9–198.9) | -48.2% |
| Warm p99 | 389.3 (380.4–443.5) | 231.9 (217.2–243.1) | -40.4% |
| Visible edit p95 | 883.7 (866.1–889.5) | 569.7 (496.0–624.3) | -35.5% |
| Terrain query median | 4.5 (4.4–4.6) | 3.5 (3.3–3.5) | -23.4% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | +26.6% |
| Post query median | 6.4 (6.1–6.5) | 7.1 (6.7–7.2) | +11.7% |

Per-pair p95 changes were -44.4%, -48.2%, -52.0%.

## Test conditions

Base `da09816a877af0b5d6bd450f9fb30cf12a47d69b` and candidate `85d51e6db4cd3732b16de114e81f754dd9ceadbb`. Run order was f6a1, f6b1, f6b2, f6a2, f6a3, f6b3. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 586757 of 2534400 pixels differed. 317732 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 315539 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft6-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-comparison.json) · [ft6-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-summary.csv) · [ft6-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-frames.csv) · [ft6-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-edits.csv) · [ft6-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-images.csv) · [ft6-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-hd-summary.csv) · [ft6-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-hd-frames.csv) · [ft6-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-hd-edits.csv) · [ft6-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-base-data.zip) · [ft6-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-candidate-data.zip) · [ft6-parity.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-parity.csv) · [ft6-irradiance.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-irradiance.csv) · [ft6-disabled-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft6-disabled-summary.csv)
