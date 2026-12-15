# FT-002 · Reduce opaque terrain overdraw

[Story #307](https://github.com/jaymsDooku/voxel-one/issues/307) · [PR #315](https://github.com/jaymsDooku/voxel-one/pull/315)

FT-002 remains off by default. The opaque detail shader increased median p95 by 3.1% across three pairs. The 1080p pair was also slower. Untimed same-frame comparisons matched all tested HDR and depth values.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 7715.6 (7103.9–7859.0) | 8793.7 (8258.4–12535.2) | +14.0% |
| Warm p50 | 274.3 (257.2–294.2) | 281.4 (252.7–293.0) | +2.6% |
| Warm p95 | 387.3 (378.3–390.1) | 399.2 (371.0–416.0) | +3.1% |
| Warm p99 | 417.9 (409.4–420.8) | 460.8 (441.7–498.3) | +10.3% |
| Visible edit p95 | 997.2 (977.5–1028.0) | 958.7 (850.4–1300.6) | -3.9% |
| Terrain query median | 5.9 (5.6–6.2) | 5.8 (4.8–5.8) | -2.2% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | +6.0% |
| Post query median | 6.5 (6.3–6.8) | 6.4 (6.2–8.1) | -1.8% |

Per-pair p95 changes were +2.3%, +7.4%, -1.9%.

## Test conditions

Base `0ae32cfd88ca01d9a004224fc19b6c358680c617` and candidate `0278fdbcaa533f1a18637e57c0a0ea8274e5590f`. Run order was f2a1p, f2b1p, f2b2p, f2a2p, f2a3p, f2b3p. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 737770 of 2534400 pixels differed. 476435 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 471266 pixels over the eight-level threshold. This secondary metric is diagnostic only.

The trial used `-Dvoxel.opaqueDetail=true` for B only. It covered 1,284,987 of 3,875,818 submitted detail quads across 300 warm frames. The selected sequence preserved draw order. All 15 focused tests passed. GL 3.3 and 4.5 smoke checks matched HDR and depth for overlap, equal depth, water and dirty meshes. Additional vendors should check depth invariance across shader programs.

The [1080p diagnostic](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft2-hd-summary.csv) rose from 1,965 to 2,248 ms p95. Independent capture processes showed substantial lighting changes in some views, including repeat runs of the original build. To isolate the shader, a separate [test probe](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft2-probe.py) copied the current HDR and depth targets immediately before detail, rendered the same submission with each shader and compared all channels. [All 117 draws matched](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft2-parity.txt), including startup and the closing callback. This rules out a direct difference in the sampled detail draws. It does not guarantee identical lighting arrival across runs. The test probe was used only in an untimed scratch build.

[summary](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft2-summary.csv) · [frames](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft2-frames.csv) · [edits](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft2-edits.csv) · [images](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft2-images.csv)
