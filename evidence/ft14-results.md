# FT-014 · Avoid redundant direct lighting in occluded and back-facing voxels

FT-014 repaired invalid lighting on both GL paths. No reliable frame-time gain. Across six 1080p pairs median p95 rose 0.3%. Short 360p runs rose 10.3% and longer 360p runs fell 1.8%. Both experimental shortcuts were removed.

### What ships

The only production change in the two stories bounds both Fresnel cosine inputs to [0,1]. The original calculation returned NaN in all three colour channels at pixel (130,15) from the bottom left on district draw 93. The direct-light half-vector dot product was 1 + 2⁻²³, so the fifth-power calculation received a negative base. The final test exercises both terms at six inputs. Each negative control fails when the corresponding fix is removed. All 68 focused tests and both lighting smoke runs passed.

At identical scene state, each of GL 4.5 and capped 3.3 compared 134,784,000 colour and depth values over 117 draws against the pre-change shader. All finite channels matched bit for bit. The three invalid values became (0.11853027, 0.5800781, 0.115234375). Depth was unchanged at 0.995804, with zero invalid channels in the new output. The large independent screenshot difference in view 2 came from sign lighting arriving at different times. Below the top 60 rows both images match prior lighting states from the FT-010 checks exactly. The independent screenshot totals include these differences. The paired identical-state tests isolate shader behaviour.

### Final 1080p district verification

Base 101f6549 versus 7846b735 and a second comparison of starting revision aa3a30c3 versus 7846b735. Both bases contain identical production source and the same replay. FT-013 changed only tests and documentation. Each series uses three fresh pairs on GL 4.5. The last row pools the same six pairs. Values are medians in milliseconds.

| Series | Warm p50 | Warm p95 | Change in p95 | Warm p99 | Edit p95 | Cold start |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Story | 422.0 → 408.6 | 567.7 → 524.8 | −7.6% | 614.4 → 620.7 | 1125.9 → 970.8 | 10951.2 → 10393.5 |
| Cumulative | 450.0 → 430.2 | 576.4 → 606.2 | +5.2% | 690.1 → 668.4 | 1070.1 → 1074.7 | 11211.7 → 11250.2 |
| Combined | 423.0 → 418.0 | 572.4 → 574.1 | +0.3% | 650.1 → 656.8 | 1098.0 → 1020.9 | 11081.4 → 10588.9 |

Paired p95 changes were −9.5%, −11.2%, −3.1%, +3.8%, +6.7%, −7.2%. The spread is too wide for a speedup claim. All 1,200 warm frames passed, with no temporary roots, missing coverage or incorrect interactions. Both cumulative builds averaged 12,919.39 submitted detail quads. The three-billion-position count includes buried terrain. Physical GPU qualification and the 16.7 ms target remain open under #265.

### Small-resolution follow-up

The six 100-frame pairs at 640×360 showed a 10.3% increase in median p95, with four slower pairs. We preserved all results and repeated three pairs over 300 frames per process with the original camera route and three actions. The longer run p95 changed from 150.9 to 148.2 ms (−1.8%), with individual changes +0.4%, −0.7% and −9.3%. Median p50 was 93.1 → 90.3 ms, p99 189.5 → 183.4 ms, visible edit p95 387.4 → 330.7 ms and cold start 6860.5 → 6402.6 ms. The short-run regression merits monitoring. The same-state isolated detail draw median time ratios were 0.996 and 0.992 on the two OpenGL versions. Retain the final clamp for its demonstrated correctness benefit. Frame times remain unqualified on physical GPUs.

### Performance trials

All measurements below are wall-frame p95 in milliseconds on Mesa llvmpipe. Each main 640×360 comparison used six pairs. Main 1080p and each supplemental comparison used three. The two trials measured whole builds against 101f6549 including the numerical repair. No renderer settings, AA, texture quality, draw distance, lighting samples or voxel counts were reduced. Supplementary camera and shadow patches are attached.

| Rejected trial | Scenario | 640×360 | 1080p |
| --- | --- | ---: | ---: |
| 54f39772 | Standard district | 159.3 → 176.7 | 608.6 → 712.4 |
| 54f39772 | District with Low shadows | 178.9 → 178.6 | 788.2 → 755.3 |
| c75fed22 | Standard district | 146.5 → 146.3 | 597.4 → 572.4 |
| c75fed22 | Higher flyover | 163.3 → 155.3 | 612.2 → 593.6 |

**Direct sunlight.** Four preliminary 640×360 screens tried the Fresnel repair alone (167.0), the same repair with an outward-ray ground check (151.0), a zero-contribution lighting branch (134.7), and both (145.6). These single runs informed the first trial. The zero-contribution branch skipped about 47% of direct lighting evaluations in 29 diagnostic draws at each GL version. Its standard-route p95 rose 10.9% at 640×360 and 17.1% at 1080p. The higher-cost shadow run was mixed. At 1080p the individual changes were +8.7%, −2.9% and −12.6%. The large image change in live view 5 matches the known asynchronous sign-light transition in #332. Below the top 60 rows each state matched its prior counterpart within three pixels above the eight-level threshold.

**Sky visibility.** Of 569,129 baseline samples outside the local lighting volume, 568,221 could use one word for the sky row. The second trial used one fetch in 16,121,440 of 16,121,440 sampled lookups on GL 4.5 and 10,424,698 of 10,425,709 on capped GL 3.3. Streaming affects these counts. The trial passed 70 tests, including new bounds and sparse-row cases, and GL comparison with packed and legacy layouts. The independent 1080p check against aa3a30c3 went from 551.2 to 564.8 ms (+2.5%). The supplemental flight raises the camera by up to 64 units for the aerial section with pitch up to 65° downward. Two of three pairs were faster at each resolution, but 360p p99 rose 11.7%. These results did not establish a repeatable gain. The final shader contains neither shortcut.

Both trial builds matched every finite value of the baseline on the 117-draw test. The measurements of packed rows used the original Z and count words in the comparison shader and decoded the old first-header index from the tagged word. The original and trial shaders saw the same scene state. Full timing runs used unmodified base and trial jars in independent processes. The ZIPs labelled dark, sun, rows, fly and cumulative correspond to the first district, shadow, second district, higher flight and second-trial cumulative runs respectively. The unprefixed standard-route data below refer to the final head.

### Standard 640×360 results for the final change

The next table and image comparison cover the six 100-frame pairs and separate captures. The trials ZIP contains the exploratory screens, trial comparisons and flight and shadow data.

## Paired trials

Each figure is the median of per-run measurements in milliseconds followed by the observed range. Percent change uses the two medians. Negative changes are faster. With few repetitions and asynchronous streaming, small changes may be noise.

| Metric | Base | Candidate | Change |
| --- | ---: | ---: | ---: |
| Cold start | 5643.1 (5259.7–6392.3) | 5714.3 (5659.1–6615.5) | +1.3% |
| Warm p50 | 91.6 (86.3–95.1) | 95.6 (84.0–104.3) | +4.3% |
| Warm p95 | 139.8 (135.3–161.9) | 154.3 (127.5–163.6) | +10.3% |
| Warm p99 | 172.9 (154.7–178.9) | 181.9 (140.3–222.4) | +5.2% |
| Visible edit p95 | 282.2 (237.0–326.6) | 292.5 (220.4–335.4) | +3.6% |
| Terrain query median | 2.4 (2.0–2.6) | 2.3 (2.0–2.6) | -3.6% |
| Atmosphere query median | 0.1 (0.1–0.1) | 0.1 (0.1–0.1) | +28.8% |
| Post query median | 6.4 (5.9–6.6) | 6.6 (5.6–7.1) | +2.9% |

Per-pair p95 changes were +6.7%, -5.8%, +5.0%, -3.5%, +15.7%, +15.6%.

## Test conditions

Base `101f65497da458a6554184252c2f544ea02aec9e` and candidate `7846b735381a828a44f6c3b78505573c3de1f4ed`. Run order was f14a1, f14b1, f14b2, f14a2, f14a3, f14b3, f14b4, f14a4, f14a5, f14b5, f14b6, f14a6. A denotes base and B denotes candidate. Each process started with a fresh save, 16 settling frames minimum and a 5 GiB heap limit.

Mesa 25.0.7 llvmpipe, GL 4.5, Linux x86-64, EPYC 9V45, four JVM processors, OpenJDK 21.0.13.1. Diagnostic framebuffer 640×360 on both sides, Low, scale 1, no dynamic resolution, AA, shadows, automatic exposure or vsync. Horizon 512, detail 64, seed 748291 V3. Use the same replay source on both jars with `-Dwidth=640 -Dheight=360 -Dframes=100 -Dactions=3`. Full reference captures use a separate `-Dreference=true` invocation. The one-pixel edit visibility check is included in both timed paths. Three observations make edit p95 the maximum per run.

GPU query columns report delayed observations and do not add up to wall time. A stage may return a stale result. These software measurements cannot qualify physical GPU performance or memory budgets.

## Quality

All listed timed runs passed the fixed 3,007,365,056-position census, frame sequence, matching camera poses and settings, three edit and undo operations, all eleven segments, 128 road seam checks, 4,097 collision samples, sign hits, coverage and save reload. The fixed census includes buried terrain. Streaming can change how much work completes at each frame.

Across 11 separate reference views, 180577 of 2534400 pixels differed. 126632 differed by more than eight levels in at least one RGB channel. Compare these counts with repeat captures of the same build, since lighting and asynchronous uploads can vary.

The complete image comparison includes the changing FPS counter. Excluding the 112×48 top-right region leaves 126347 pixels over the eight-level threshold. This secondary metric is diagnostic only.


[ft14-comparison.json](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-comparison.json) · [ft14-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-summary.csv) · [ft14-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-frames.csv) · [ft14-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-edits.csv) · [ft14-images.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-images.csv) · [ft14-hd-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-hd-summary.csv) · [ft14-hd-frames.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-hd-frames.csv) · [ft14-hd-edits.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-hd-edits.csv) · [ft14-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-base-data.zip) · [ft14-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-candidate-data.zip) · [ft14-final-cumulative-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-final-cumulative-summary.csv) · [ft14-final-cumulative-all.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-final-cumulative-all.zip) · [ft14-long-summary.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-long-summary.csv) · [ft14-long-all.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-long-all.zip) · [ft14-trials.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-trials.zip) · [ft14-dark-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-dark-base-data.zip) · [ft14-dark-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-dark-candidate-data.zip) · [ft14-rows-base-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-rows-base-data.zip) · [ft14-rows-candidate-data.zip](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-rows-candidate-data.zip) · [ft14-rows-smoke.txt](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-rows-smoke.txt) · [ft14-smoke.txt](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-smoke.txt) · [ft14-lighting-probe.txt](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-lighting-probe.txt) · [ft14-flight.patch](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-flight.patch) · [ft14rows-check45-Parity.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14rows-check45-Parity.csv) · [ft14rows-check45-Measure.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14rows-check45-Measure.csv) · [ft14rows-check33-Parity.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14rows-check33-Parity.csv) · [ft14rows-check33-Measure.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14rows-check33-Measure.csv) · [ft14-final-smoke.txt](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14-final-smoke.txt) · [ft14final-check45-Parity.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14final-check45-Parity.csv) · [ft14final-check33-Parity.csv](https://github.com/jaymsDooku/voxel-one/blob/development-progress/evidence/ft14final-check33-Parity.csv)
