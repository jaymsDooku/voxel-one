# FT-012 · Skip provably empty work in volumetric clouds

FT-012 reduced median 1080p p95 by 60.3% in visible-cloud rooftop views and 5.7% on the standard district route. Only the rooftop gain repeated in every pair. Mesa software rendering. Empty-cache startup cost rose by 4.2 seconds.

### What changed

The renderer still takes 16 primary steps, computes density and transmission as before and retains all nonzero contributions. If transmission is exactly 1, that step contributes zero scattering and leaves accumulated transmission unchanged. Light probes outside the vertical cloud layer have exactly zero density. The optimized sky also samples its single-level lookup tables with explicit level zero in divergent flow. Use `-Dvoxel.skipEmptyClouds=false` to restore the original shader. The initial density-based branch failed the exact comparison by one half-float step and was rejected.

### Whole-frame measurements

The first two rows use the unchanged #311 route with clouds on. The supplemental rooftop route changes only the pitch of segments 7 through 9 to +20° so the sky occupies most of those views. The linked patch applies to the same replay source at 9c6e255e used on both builds. All timings are wall milliseconds, median of run percentiles. Each 640×360 row spans six pairs and each 1080p row spans three.

| Route | Warm p50 | Warm p95 | Change in p95 | Warm p99 | Edit p95 |
| --- | ---: | ---: | ---: | ---: | ---: |
| District 640×360 | 92.7 → 93.0 | 145.0 → 141.1 | −2.7% | 167.0 → 173.9 | 253.4 → 245.4 |
| District 1080p | 443.6 → 431.8 | 585.2 → 552.1 | −5.7% | 623.6 → 611.6 | 1090.9 → 1101.7 |
| Rooftop 640×360 | 92.8 → 87.2 | 204.9 → 132.7 | −35.3% | 241.4 → 152.9 | 267.5 → 238.0 |
| Rooftop 1080p | 486.5 → 438.1 | 1638.4 → 650.8 | −60.3% | 1680.2 → 730.1 | 1041.1 → 995.5 |

Every rooftop pair improved p95. The three 1080p changes were −56.5%, −61.6% and −59.3%. The standard route usually faces buildings and ground. It was mixed, with four of six small and two of three 1080p pairs faster. The #311 tool reports the median of per-pair changes. The tables compare medians of the runs. We chose the default for the consistent gains in the visible-cloud workload. We cannot infer a general speedup for all scenes.

**Startup cost.** The first small candidate run took 11.13 s to reach warm frames. The normal 1080p district startup median was 10.65 → 11.41 s. Rooftop medians were 5.67 → 5.71 s at 640×360 and 12.06 → 11.81 s at 1080p. Two additional 640×360 district pairs each used a new empty `MESA_SHADER_CACHE_DIR` per process. Startup rose from 12.07 → 15.77 s and 12.13 → 16.82 s. Warm p95 in those runs was 143.2 → 168.0 and 156.0 → 156.6 ms. The roughly 4.2 s initial cost on llvmpipe matters for short sessions. These separate trials are excluded from the main comparison.

### Quality and work review

All 34 focused tests and 12 GL smoke invocations passed. On each of GL 4.5 and capped 3.3, 624 paired renders had identical HDR and depth across camera projections, draw orders, jitter, coverage, times, sun angles and camera heights. On the 97×65 diagnostic at 45% coverage, 1,068,984 of 1,452,672 primary samples skipped lighting (73.59%) and 65.07% of noise evaluations were avoided. The larger stress run skipped 71.96% and 64.90%. At full coverage the first test skipped no primary lighting and 26.56% of noise calls. Counters are test-only.

Live references include animated clouds. The largest standard-route discrepancy at view 5 includes the two sign lighting states seen in #332. Prior captures show the same lighting variation on the sign, walls and player hand. For an independent check, the attached diagnostic sets only the sky clock to 514.75 in temporary renderer copies, with no effect on timing runs. All three rooftop views then matched pixel for pixel outside the FPS region. The attached CSV includes remaining differences in other segments with asynchronous uploads. All 4,000 warm frames across district, rooftop and empty-cache trials had identical submitted and depth quad counts within each frame, late sky active and zero temporary roots. At 1080p on the rooftop route both builds averaged 9,275.70 submitted detail quads. The district geometry, LOD, edit sequence, resolution and quality settings are unchanged.

### Cumulative district comparison

These six additional pairs compare the start of FT-011 at 9c6e255e to the FT-012 candidate at 83a92a4f, including concurrent networking, lighting upload and physics changes (#367, #378 and #380). Same district route, 1080p GL 4.5, three fresh pairs per cloud setting, original and final defaults. These results are mixed. They do not establish a general change in district frame time.

| Clouds | Warm p50 ms | Warm p95 ms | Change in p95 | Warm p99 ms | Edit p95 ms | Cold ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Off | 441.5 → 428.7 | 596.6 → 583.1 | −2.3% | 669.5 → 625.3 | 1025.9 → 1077.9 | 10818.9 → 11271.8 |
| On | 437.7 → 427.8 | 564.7 → 573.4 | +1.5% | 619.6 → 605.1 | 986.8 → 1078.0 | 10647.3 → 11445.0 |

Pairwise p95 changes with clouds off were +6.1%, +1.1%, −6.1%. With clouds on they were +2.0%, +6.4%, −7.1%. Edit visibility p95 was 5.1% and 9.2% higher respectively. All runs completed with matching saves, zero missing frames, zero wrong hits and no temporary roots. The 16.7 ms target and hardware qualification remain open under #265.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 5690.1 (5454.5–6230.0) | 6131.1 (5715.0–11133.7) | +7.7% |
| Warm p50 | 92.7 (88.1–97.2) | 93.0 (91.7–95.4) | +0.4% |
| Warm p95 | 145.0 (139.0–164.8) | 141.1 (133.2–148.9) | -2.7% |
| Warm p99 | 167.0 (151.8–203.1) | 173.9 (155.2–192.6) | +4.1% |
| Visible edit p95 | 253.4 (222.8–275.3) | 245.4 (218.3–270.5) | -3.2% |
| Terrain query median | 2.3 (2.1–2.5) | 2.4 (2.2–2.6) | +4.0% |
| Atmosphere query median | 0.0 (0.0–0.0) | 0.0 (0.0–0.0) | +0.0% |
| Post query median | 6.3 (6.1–6.9) | 6.4 (6.1–7.0) | +0.2% |

Per-pair p95 changes were -6.0%, -6.0%, +2.6%, -9.6%, +0.2%, -6.7%.

## Test conditions

Base `b2848190beda6fb8c4f1c6e49e5ead17c8d655af` and candidate `83a92a4fc3bfc94b8f0b091bd827565e2fe1ae34`. Run order was f12a1, f12b1, f12b2, f12a2, f12a3, f12b3, f12b4, f12a4, f12a5, f12b5, f12b6, f12a6. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low with clouds enabled, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3 -Dclouds=true`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 117453 of 2534400 pixels differed. 45726 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 45404 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft12-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-comparison.json) · [ft12-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-summary.csv) · [ft12-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-frames.csv) · [ft12-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-edits.csv) · [ft12-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-images.csv) · [ft12-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-hd-summary.csv) · [ft12-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-hd-frames.csv) · [ft12-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-hd-edits.csv) · [ft12-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-base-data.zip) · [ft12-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-candidate-data.zip) · [ft12-smoke.txt](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-smoke.txt) · [ft12-rooftop.patch](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-rooftop.patch) · [ft12-roof-all.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-roof-all.zip) · [ft12-roof-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-roof-summary.csv) · [ft12-roof-hd-all.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-roof-hd-all.zip) · [ft12-roof-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-roof-hd-summary.csv) · [ft12-roof-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-roof-images.csv) · [ft12-fixed-clouds.sh](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-fixed-clouds.sh) · [ft12-frozen.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-frozen.csv) · [ft12-views-a.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-views-a.zip) · [ft12-views-b.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-views-b.zip) · [ft12-cold.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-cold.zip) · [ft12-cold-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-cold-summary.csv) · [ft12-cumulative-on-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-cumulative-on-summary.csv) · [ft12-cumulative-on-all.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-cumulative-on-all.zip) · [ft12-cumulative-off-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-cumulative-off-summary.csv) · [ft12-cumulative-off-all.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft12-cumulative-off-all.zip)
