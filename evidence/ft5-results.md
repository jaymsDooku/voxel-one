# Voxel One frame-time results

The clearest improvement came from skipping cloud shading where opaque terrain already covers the screen. This path is enabled for compatible single-sample views with clouds on. The opaque material and simplified post-processing trials remain opt-in. The standard Low preset has clouds off, and its frame times did not improve consistently.

## Cumulative comparison

We compared the original client `32bb1107` with `e3a6f03b` using the same fixed-frame replay source. The final review correction `481783ea` changes only the analysis script, tests and documentation. The game and Java replay sources are identical to the measured candidate. Other merged changes to physics and lighting are present between the original and final builds. The per-story measurements below help isolate individual renderer changes.

Each number is the median across runs of that run’s percentile, in milliseconds. Positive change means slower. The JSON files also show the median of individual paired percentage changes, which is a different statistic.

| Workload | Pairs | Warm p50 | Warm p95 | Change in p95 | Warm p99 | Visible edit p95 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Low, clouds off | 6 | 251.4 → 262.6 | 370.2 → 386.9 | +4.5% | 409.3 → 413.5 | 828.6 → 907.4 |
| Low, clouds on | 3 | 314.4 → 262.7 | 427.2 → 359.3 | −15.9% | 446.5 → 402.8 | 1,151.0 → 923.9 |

- With clouds on, all three valid pairs improved p95 by 8.0–17.2%. The room interiors and downward views give the sky pass unusually high coverage by opaque geometry. Open landscapes may benefit much less.
- With clouds off, four of six pairs were slower. Individual p95 changes ranged from −8.7% to +17.4%. This raises a regression concern. The controlled trials did not isolate the cause. The default sky optimization and both experimental paths were inactive in these frames.
- A checkout overlapped the first cloud-enabled candidate run during a spike in frame times. Both sides of that pair were replaced by pair 4. Keeping the original pair yields a mixed classification. [Original three pairs](ft5-cloud-original.json) and [excluded pair data](ft5-interference.zip) are available for inspection.
- The final story itself changes only measurement tooling. Two pairs against its immediate parent used identical game code and showed opposite p95 changes of +30.2% and −13.0%. [Tooling comparison](ft5-tools.json) and [additional inputs](ft5-tool-inputs.zip).

## Conditions and quality

The host ran Linux x86-64, Mesa 25.0.7 llvmpipe GL 4.5, OpenJDK 21.0.13.1, four JVM processors and a 5 GiB Java heap. Trials used fresh processes, the same 100 warm poses, three timed sign changes including undo, scale 1, 640×360 framebuffer, horizon 512, detail 64, V3 seed 748291 and no vsync, recording, AA, shadows, automatic exposure or dynamic resolution. Both sides used the same graphics settings in each comparison. Cold startup and independent screenshot runs are excluded from warm measurements. Edit visibility includes a synchronous one-pixel check. Three edits make each run’s edit p95 its maximum. These tests measure the offline rendering route and omit normal game simulation.

All retained fixed trials verified 3,007,365,056 occupied 1/16-block positions, including generated and buried terrain. This is a spatial count. The renderer submits surfaces and many positions are hidden. Every run passed the 11 segments, 128 seam samples, 4,097 collision samples, edit colours, picking, coverage and save reload.

The checker flagged image and workload differences for review. Across the 900 paired warm poses, visible chunk counts and provisional terrain counts matched. Ten poses near the end differed by two submitted detail quads. Installed meshes, live cells, draws and upload work can vary with asynchronous completion. No tested frame had missing coverage. Different captures sometimes showed substantial lighting changes. The same facade showed both lighting states in earlier reference runs. The paired city sky test below isolated draw order and found exact colour and depth agreement within every tested frame. These checks do not establish pixel identity across independent processes or drivers.

## Per-story decisions

| Story | Measured result | Decision |
| --- | --- | --- |
| [#305](ft1-results.md) | Two pairs using unchanged game code varied by 1.5% in median p95 | Use fixed poses, untimed images and separate pass timings |
| [#307](ft2-results.md) | Verified opaque shader increased p95 by 3.1% across three pairs | Keep `-Dvoxel.opaqueDetail=true` experimental |
| [#308](ft3-results.md) | Cloud-enabled p95 fell 21.4% in three pairs and 33.6% in one 1080p pair. All 117 same-frame HDR and depth comparisons matched | Enable only in eligible single-sample main views with clouds. Force the old order with `-Dvoxel.lateSky=false` |
| [#310](ft4-results.md) | Isolated post cost fell, but median 1080p p95 rose from 1,810 to 1,836 ms over three pairs | Keep `-Dvoxel.simplePost=true` experimental |
| [#311](https://github.com/jaymsDooku/voxel-one/pull/324) | Six comparator tests cover rejected inputs, timing classification and quality flags | Use the comparison guard before promoting future trials |

The pass queries are delayed observations. Some are smoothed or stale. The terrain timer boundary changed with the sky work, and the stages cannot be summed to explain a frame. End-to-end warm p95 remains the primary decision metric.

## Reproduce

Download and unpack the [clouds-off inputs](ft5-data.zip) and [clouds-on inputs](ft5-cloud-data.zip) into a directory called `runs` at the repository root, then use the [comparison instructions](https://github.com/jaymsDooku/voxel-one/blob/481783eaa6320fbc7a7c23062a42abcea546560f/docs/density.md). Each archive contains the actual measured rows, settings, completion reports and separate PNG captures. The reports preserve all run identifiers and per-pair results.

```sh
cd runs
python3 ../deploy/compare_dense_city.py --pair f5a1 f5b1 --pair f5a2 f5b2 --pair f5a3 f5b3 --pair f5a4 f5b4 --pair f5a5 f5b5 --pair f5a6 f5b6 --references f5ra f5rb --out low.json
python3 ../deploy/compare_dense_city.py --pair g5a2 g5b2 --pair g5a3 g5b3 --pair g5a4 g5b4 --references g5ra g5rb --out clouds.json
```

[Clouds-off results](ft5.json) · [Clouds-on results](ft5-cloud.json) · [1080p summary](ft5-1080p.csv) · [1080p raw measurements](ft5-1080p-data.zip)

## Full 1080p runs

These are 120-second, 1920×1080 Low runs with clouds off, five requested sign edits and a time-based route. They sample different poses depending on throughput. Use them as a functional and timing cross-check, not a fixed-work claim. The original and final builds both missed the fifth visual confirmation on the first GL 4.5 attempt. Each reloaded the correct save but failed the route. Both attempts and their successful repeats are retained. Neither GL 3.3 run missed an edit.

| API | Successful original p95 | Successful final p50 | Final p95 | Final p99 | Final edit p95 |
| --- | ---: | ---: | ---: | ---: | ---: |
| GL 4.5 | 1,843.6 ms | 1,423.1 ms | 1,846.0 ms | 2,913.6 ms | 6,312.2 ms |
| GL 3.3 | 1,852.4 ms | 1,355.6 ms | 1,895.6 ms | 2,207.1 ms | 5,493.2 ms |

The software renderer missed the 16.7 ms p95, 33.3 ms p99 and 100 ms edit visibility targets by large margins. [Hardware qualification #265](https://github.com/jaymsDooku/voxel-one/issues/265) remains open for real GPUs from two vendors and peak memory accounting. The next investigation should isolate the clouds-off cost of shading dense geometry from lighting updates, upload delays and presentation. Repeat the same captures on physical GPUs before promoting either opt-in path.

