# FT-007 · Avoid redundant atmosphere and lighting work

FT-007. Median warm p95 fell from 798.1 to 650.4 ms across three 1080p pairs (18.5%) and from 186.9 to 168.3 ms across five 640×360 pairs (10.0%) on Mesa software rendering.

Skip a clustered light’s shadow ray and colour read only if the original attenuation or clamped cosine is exactly zero. Use `-Dvoxel.skipZeroLight=false` to disable. In an exploratory screen on the base plus temporary code, p95 was 174.4 ms with both options off, 138.7 with only the light guard, 193.0 with only the atmosphere guard and 163.5 with both. All four used temporary explicit level-zero LUT sampling. Removed that sampling change and the entire atmosphere variant before the final comparisons. A separate opt-out trial on the final head gave 181.6 ms.

The first 360p pair had a 2.4% p95 increase. Extended the original three pairs with two further pairs per resolution and retained all results. Low-resolution p95 and p99 remain mixed by the tool’s unanimous criterion. Small-run cold startup increased 8.8%. Warm p50 improved in all five pairs. At 1080p p95 improved by 18.5%, 20.1% and 21.8%. Median 1080p p50 fell from 624.2 to 506.6 ms, p99 from 852.8 to 690.7 ms and edit p95 from 2403.8 to 1662.4 ms. These gains justify enabling the change.

All 16 Maven tests and the replay schedule passed. LightingParitySmoke and RenderingLedShadowSmoke passed on Mesa 4.5 and capped 3.3 with blocked, open, radius, fractional, grazing and shadow controls. Instrumented full-route comparison with the exact base shader found zero mismatches in 134,784,000 HDR and depth values over 117 terrain draws, with 77 emitters, transport, fog and atmosphere active. The independent reference captures show the same asynchronous sign-light transition at views 2–5 as #332 plus HUD and streaming differences. Both versions averaged 105.22 visible chunks and 12,919 detail quads. Distant submissions averaged 96.45 and 94.97 respectively, with no temporary roots or missing coverage.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 6421.6 (5901.3–6877.7) | 6987.5 (6348.6–8233.9) | +8.8% |
| Warm p50 | 124.8 (116.5–129.0) | 104.3 (98.6–109.8) | -16.4% |
| Warm p95 | 186.9 (164.9–199.5) | 168.3 (145.9–170.0) | -10.0% |
| Warm p99 | 217.8 (195.0–256.0) | 203.6 (173.6–248.9) | -6.5% |
| Visible edit p95 | 501.5 (463.0–602.8) | 416.0 (346.8–489.5) | -17.0% |
| Terrain query median | 3.1 (2.8–3.7) | 2.5 (2.1–2.7) | -19.5% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | +20.0% |
| Post query median | 6.5 (6.0–6.8) | 6.7 (6.0–7.1) | +2.7% |

Per-pair p95 changes were +2.4%, -8.0%, -26.9%, -9.5%, -14.0%.

## Test conditions

Base `3878f74663d3a0c55df7e7136085a371c7cfdd38` and candidate `0561c04ca03c97439d319a30094e5407383badd1`. Run order was f7a1, f7b1, f7b2, f7a2, f7a3, f7b3, f7b4, f7a4, f7a5, f7b5. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 578415 of 2534400 pixels differed. 316887 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 314549 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft7-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-comparison.json) · [ft7-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-summary.csv) · [ft7-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-frames.csv) · [ft7-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-edits.csv) · [ft7-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-images.csv) · [ft7-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-hd-summary.csv) · [ft7-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-hd-frames.csv) · [ft7-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-hd-edits.csv) · [ft7-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-base-data.zip) · [ft7-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-candidate-data.zip) · [ft7-parity.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-parity.csv) · [ft7-screen-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-screen-summary.csv) · [ft7-disabled-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft7-disabled-summary.csv)
