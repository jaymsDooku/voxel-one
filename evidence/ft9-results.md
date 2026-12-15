# FT-009 · Accelerate exact point-light voxel traversal

FT-009. Opt-in single-channel shadow reads lowered 1080p median p95 from 647.7 to 624.2 ms but raised 640×360 p95 from 155.4 to 165.3 ms and p99 from 184.0 to 199.6 ms. The default shader retains the original radiance alpha lookup.

At 1080p, three 100-frame pairs on Mesa showed p50 485.6 → 462.4 ms, p95 647.7 → 624.2 ms, p99 712.5 → 677.2 ms and edit p95 1181.8 → 1117.3 ms. P95 improved by 5.1%, 2.4% and 9.7%. The 360p tail regression prevents default promotion. Candidate B uses `-Dvoxel.shadowSign=true` in all matched and reference runs. A separate default smoke completed at 171.4 ms p95. Keep the original path until hardware replication.

### Experiments and checks

Vector advancement at bffd94fa was removed. Three pairs raised p95 by 10.8% at 360p and 5.2% at 1080p. Early first-cell exit and merged conditions in exploratory builds also failed to establish a reliable win. The retained experiment samples level zero of the existing R16F signed distance texture at the same integer coordinate. The sign and radiance alpha derive from the same occupancy mask. The traversal, tie handling and 64-iteration cap are unchanged. No texture interpolation or larger steps.

All 33 focused Maven tests and the replay schedule passed. Compared complete visitation and visibility for 26 fixed segments, 512 moving rays and the cap, plus same-frame HDR and depth on Mesa GL 4.5 and capped 3.3. An instrumented route against 14966da4 matched all 134,784,000 values across 117 draws. Eleven diagnostic draws recorded 32,315,777 sign lookups across 1,612,652 visible pixel instances. Both builds averaged 105.22 visible chunks and 12,919 detail quads with no temporary roots. Distant submissions averaged 96.51 and 97.38 per frame as uploads progressed. Independent reference view 3 reproduced the asynchronous edited sign lighting difference previously isolated in #332. HUD and distant streaming also vary.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 6052.1 (5794.1–6399.3) | 6413.5 (6278.4–7007.7) | +6.0% |
| Warm p50 | 95.9 (94.2–99.1) | 97.4 (94.2–98.0) | +1.5% |
| Warm p95 | 155.4 (146.9–163.5) | 165.3 (156.0–165.3) | +6.3% |
| Warm p99 | 184.0 (175.7–190.9) | 199.6 (192.4–211.4) | +8.5% |
| Visible edit p95 | 306.8 (274.7–315.7) | 264.4 (247.0–268.8) | -13.8% |
| Terrain query median | 2.4 (2.1–2.4) | 2.6 (2.4–3.4) | +10.1% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | -9.1% |
| Post query median | 6.4 (6.3–6.7) | 6.0 (5.9–6.5) | -6.4% |

Per-pair p95 changes were +12.5%, +6.3%, -4.6%.

## Test conditions

Base `14966da4f429d8f42f8ca4d2ebb40662514e52b7` and candidate `979485a40eeead1e84b4e40043a1a29716d65b8b`. Run order was f9a1, f9b1, f9b2, f9a2, f9a3, f9b3. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 198243 of 2534400 pixels differed. 123329 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 120999 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft9-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-comparison.json) · [ft9-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-summary.csv) · [ft9-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-frames.csv) · [ft9-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-edits.csv) · [ft9-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-images.csv) · [ft9-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-hd-summary.csv) · [ft9-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-hd-frames.csv) · [ft9-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-hd-edits.csv) · [ft9-default-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-default-summary.csv) · [ft9-parity.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-parity.csv) · [ft9-activity.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-activity.csv) · [ft9-checks.txt](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-checks.txt) · [ft9-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-base-data.zip) · [ft9-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-candidate-data.zip) · [ft9-sign-screen-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-sign-screen-summary.csv) · [ft9-vector-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-vector-comparison.json) · [ft9-vector-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft9-vector-hd-summary.csv)
