# FT-004 · Remove redundant fullscreen shader work

[Story #310](https://github.com/jaymsDooku/voxel-one/issues/310) · [PR #321](https://github.com/jaymsDooku/voxel-one/pull/321)

FT-004 keeps the simplified post shader opt-in. All tested colour and depth outputs matched. The shader sped up the isolated pass, but three 1080p pairs did not show a reliable whole-frame p95 improvement. The table compares the unchanged default path on the base and final revision.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 8160.4 (8089.9–8230.9) | 7616.2 (7133.3–8099.2) | -6.7% |
| Warm p50 | 258.6 (237.9–279.2) | 254.3 (248.6–259.9) | -1.7% |
| Warm p95 | 377.1 (358.1–396.2) | 361.7 (358.4–365.0) | -4.1% |
| Warm p99 | 437.0 (401.8–472.2) | 412.9 (375.3–450.5) | -5.5% |
| Visible edit p95 | 1029.8 (953.9–1105.6) | 809.9 (784.6–835.2) | -21.3% |
| Terrain query median | 4.7 (4.6–4.8) | 4.5 (4.4–4.6) | -4.1% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | -21.1% |
| Post query median | 6.9 (6.9–7.0) | 6.4 (6.4–6.5) | -7.0% |

Per-pair p95 changes were -7.9%, +0.1%.

## Test conditions

Base `2598caa2e53500ddc47ee75649398ac04bfe735f` and candidate `0092186b3cfb0bda854dd9873060f4f707e79e8b`. Run order was m4a1, m4b1, m4b2, m4a2. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 213616 of 2534400 pixels differed. 123058 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 122827 pixels over the eight-level threshold. This secondary metric is diagnostic only.

The [initial experiment](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft4-trial-summary.csv) at 276d8c82 enabled the shorter shader. Across six 640×360 pairs, median p95 fell 2.7% with two slower pairs. Median edit p95 rose 2%. Across [three 1080p pairs](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft4-hd-summary.csv), median p50 fell from 1,418 to 1,325 ms, while median p95 rose from 1,810 to 1,836 ms. The activation default changed after this experiment.

The final revision compiled no optional shader without an override and retained the full pass across both default runs. A separate 1080p run on this revision passed with 1,975 ms p95. Two [explicit opt-in checks](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft4-recheck-summary.csv) with `-Dvoxel.simplePost=true` exercised it on 200 of 200 measured frames. Results remained mixed.

Sixteen Maven checks, schedule checks and RenderingSmoke passed. The [GL 3.3 and GL 4.5 comparison](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft4-isolated.txt) matched HDR history, depth and final pixels on 25 test frames per API. Independent references still show lighting arrival differences in the entrance view on the unchanged rendering path.

[summary](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft4-summary.csv) · [frames](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft4-frames.csv) · [edits](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft4-edits.csv) · [images](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft4-images.csv)
