# FT-003 · Avoid shading hidden sky

[Story #308](https://github.com/jaymsDooku/voxel-one/issues/308) · [PR #318](https://github.com/jaymsDooku/voxel-one/pull/318)

FT-003 reduced median p95 by 21.4% across three cloud-enabled pairs. In one 1080p pair, p95 fell from 2,695 to 1,790 ms. All same-frame colour and depth checks matched. The optimized default applies only to eligible single-sample main views with clouds enabled.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 8810.2 (8565.8–10041.2) | 7598.3 (7170.6–8394.1) | -13.8% |
| Warm p50 | 335.5 (318.8–337.9) | 257.4 (255.4–274.5) | -23.3% |
| Warm p95 | 434.0 (428.9–444.2) | 341.1 (339.3–380.8) | -21.4% |
| Warm p99 | 467.9 (451.6–512.8) | 383.0 (376.3–401.2) | -18.2% |
| Visible edit p95 | 1496.9 (1433.7–1523.5) | 885.8 (855.6–905.6) | -40.8% |
| Atmosphere query median | 7.8 (7.6–8.4) | 0.0 (0.0–0.0) | -99.9% |
| Post query median | 6.0 (6.0–6.7) | 6.3 (6.1–6.5) | +4.3% |

Per-pair p95 changes were -21.4%, -11.2%, -23.6%.

## Test conditions

Base `38d4d2e06f2f9015f81409f3e3e91a241e929829` and candidate `d78115f6ca17f71096bfb4cfb9d637ad8a0cb0b8`. Run order was f3a1p, f3b1p, f3b2p, f3a2p, f3a3p, f3b3p. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low with clouds enabled, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3 -Dclouds=true`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 704012 of 2534400 pixels differed. 471395 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 468047 pixels over the eight-level threshold. This secondary metric is diagnostic only.

`late_sky` was true in 300 of 300 cloud-on warm candidate frames and zero of 300 baseline frames. It stayed false throughout the [clouds-off reference](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft3-low-images.csv). The terrain query interval now stops before the sky or subsequent scenery, so it is excluded from this timing comparison. All 15 focused Maven tests and the standalone schedule checks passed.

The [1080p pair](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft3-hd-summary.csv) used the same 100 camera positions with clouds enabled. Warm p50 fell from 2,214 to 1,399 ms, p99 from 2,724 to 1,877 ms and edit p95 from 7,275 to 4,499 ms. These are software observations from an unusually occluded route. Open-sky views can benefit much less.

Separate captures can diverge as asynchronous lighting becomes available. GL 3.3 and 4.5 smoke tests compared exact HDR and depth for open and covered sky, jitter, ortho, water, blends, depth ties and fallback. A separate [untimed probe](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft3-probe.py) rendered the prepared sky before terrain, cleared the target and compared the actual late composite with the saved sky at clear depth and untouched terrain elsewhere. [All 117 frames](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft3-parity.csv) including startup and exit matched exactly across 108,213 sky samples and 26,848,587 covered samples, with no depth changes.

[summary](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft3-summary.csv) · [frames](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft3-frames.csv) · [edits](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft3-edits.csv) · [images](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft3-images.csv)
