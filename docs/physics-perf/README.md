# Physics performance roadmap

See [round two](round2/README.md) for the sustained protocol, roadmap and separate short controls.

See the [final results and controls](#final-comparison-and-mixed-districts-351) for the measured revision and reproducible budget check.

1. [#341 Timing and regression checks](https://github.com/jaymsDooku/voxel-one/issues/341) starts with [#346 baseline and comparison tool](https://github.com/jaymsDooku/voxel-one/issues/346).
2. [#342 Voxel colliders and broad phase](https://github.com/jaymsDooku/voxel-one/issues/342) covers [#347 skip unchanged loaded voxel collider replacements](https://github.com/jaymsDooku/voxel-one/issues/347), then [#348 cut spatial-grid rebuild and lookup time](https://github.com/jaymsDooku/voxel-one/issues/348).
3. [#345 Full physics updates](https://github.com/jaymsDooku/voxel-one/issues/345) covers [#350 remove redundant solver and trigger scans](https://github.com/jaymsDooku/voxel-one/issues/350), then [#351 optimise mixed district ticks and verify the complete roadmap](https://github.com/jaymsDooku/voxel-one/issues/351).

## Fixed budgets

| Workload | Unit | Baseline p95 µs | Maximum p95 µs | Maximum p50 bytes |
| --- | --- | ---: | ---: | ---: |
| collider 1024 | batch | 2458.546 | 600 | 400000 |
| grid-reused 1024 | batch | 884.217 | 650 | 850000 |
| crossing overloaded | tick | 381.517 | 320 | — |
| crossing reinforced | tick | 443.029 | 360 | — |
| mixed-full 4 | tick | 297.880 | 250 | — |
| mixed-bands 4 | tick | 355.467 | 300 | — |
| islands route | tick | 168.034 | 160 | — |

Collider batches register all loaded cells. Grid batches rebuild and query every body. A sparse batch writes and verifies cells. Tick rows advance their own workload once. Elapsed times never determine the simulation step. Keep the fixed 120 Hz timestep, solver settings, inputs, warm-up and sample counts unchanged.

## Reproduce and compare

From the repository root with Python 3.10+, run the first two commands to check the archive without Java. The third uses Maven and a JDK to capture a new comparison. Choose an unused output prefix in an existing directory.

```sh
python3 -B tools/test_physics_perf.py
python3 tools/physics_perf.py docs/physics-perf/base
python3 tools/physics_perf.py --run /tmp/candidate
python3 tools/physics_perf.py /tmp/candidate --gate
mvn -pl voxel-physics -am test -DstackDrift=true
```

Each prefix refers to three pairs of files, e.g. `/tmp/candidate-1.json` and `/tmp/candidate-1.log` through run 3. Read mode accepts either full Maven logs or just the island, crossing and replay lines as archived here. Keep local Maven logs private. Each capture launches the following command three times, saving stdout and stderr and copying `voxel-physics/target/physics-scaling.json` after each success.

```sh
mvn -pl voxel-physics -am -Dtest=PhysicsScalingBenchmark,CrossingBenchmark,IslandBenchmark -Dsurefire.failIfNoSpecifiedTests=false -DargLine=-Xmx768m test
```

The [first](base-1.json), [second](base-2.json) and [third](base-3.json) reports and corresponding [first](base-1.log), [second](base-2.log) and [third](base-3.log) logs are from clean revision `14966da4f429d8f42f8ca4d2ebb40662514e52b7` on Linux 6.18.64 amd64, AMD EPYC 9V74, four available processors, OpenJDK 21.0.13 and a 768 MiB heap cap. The dirty flag covers tracked changes under voxel-physics. Use a clean checkout for published comparisons.

Run both revisions on the same quiet machine. If conditions change, capture the baseline again in a worktree at that SHA with the command above, saving the three pairs under a new prefix. Use `python3 tools/physics_perf.py --base /tmp/local-base /tmp/candidate`. The tool rejects different host metadata but cannot detect changes in competing load.

- Scaling uses seed 208, one discarded pass, then 120 warm-up and 120 measured samples per workload without a graphics context.
- Islands rotate seven modes for three warm-up and five measured rounds of 481 ticks. Bytes per tick are the integer mean within each JVM. Diagnostics run separately.
- Crossing rotates four trials for two warm-up and five measured rounds of 840 ticks. The two OVERLOADED replays differ by obstruction. Bypass has none. Crossing allocation is unavailable.

Take independent medians of the three JVM values for each statistic. Compare integer nanoseconds and bytes against inclusive limits, then display microseconds and signed changes relative to baseline. New runs also report p99 from sorted times. The archive lacks p99 samples. Exit status 2 signals invalid input, failed capture or changed correctness evidence. Timing and allocation misses are advisory unless `--gate` is set, in which case they return 1. Run the separate reactor tests for correctness even when all budgets pass.

## Loaded collider reuse (#347)

Clean revision `57e0d72ea3ec66f9eb336817747531b50e81803e`, measured with the three-JVM command and host settings above. Each batch registers 1,024 unchanged loaded stones. Reuse checks that the original body still belongs to the physics world. With the public body list, that membership check remains linear per cell.

| Run | p50 µs | p95 µs | p99 µs | p50 bytes | Grid candidates |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1 | 197.418 | 302.787 | 427.736 | 24576 | 15618 |
| 2 | 205.440 | 262.737 | 466.054 | 24576 | 15618 |
| 3 | 197.499 | 291.150 | 380.956 | 24576 | 15618 |
| Median | 197.499 | 291.150 | 427.736 | 24576 | 15618 |

The unchanged batch passed both targets. Median p95 fell 88.16% from 2458.546 µs and median p50 allocation fell from 1196032 bytes. Scaling checks, island diagnostics and all four crossing replay hashes matched the archive. The other six workloads still missed their p95 budgets in this comparison, with grid-reused at 993.782 µs, crossing overloaded at 435.558 µs, reinforced at 497.552 µs, mixed-full at 420.576 µs, mixed-bands at 424.071 µs and islands route at 178.420 µs.

Run the changed-input control separately.

```sh
mvn -pl voxel-physics -am -Dtest=ChangedColliderBenchmark -Dsurefire.failIfNoSpecifiedTests=false -DargLine=-Xmx768m test
```

One JVM alternating stone and wood across all 1,024 cells measured 1623.824 µs p50, 5396.186 µs p95 and 1171456 bytes p50 after 120 warm-up batches and 120 measured batches. Chunk writes and checks of replacement identity, position, count and material ran outside the timing window. The unchanged-input target applies only to the original workload.

### Follow-up material check

A separate changed-input comparison observed 1105920 → 1228800 bytes p50 and approximately 2057 → 3065 µs p95 after adding reuse. To isolate the cost of comparing resolved materials, we repeated the control with three versions, running one JVM at a time in the order below for three rounds. Use the same ChangedColliderBenchmark test source for each, including the pre-reuse checkout.

| Version | Changed p50 bytes by round | Changed p95 µs by round | Median p95 µs |
| --- | --- | --- | ---: |
| Before reuse (6164828) | 1163264, 1105920, 1105920 | 5326.754, 3538.742, 3072.938 | 3538.742 |
| Original reuse (9bbbb06) | 1171456, 1171456, 1171456 | 3438.680, 4384.878, 4641.428 | 4384.878 |
| Check type first (1e9c325) | 1105920, 1163264, 1105920 | 4627.826, 5535.872, 1969.709 | 4627.826 |

Checking the integer type before comparing resolved solids saved 65536 bytes per changed batch at the median versus original reuse. Every round verified all replacements. The p95 ranges overlap and the new median is higher, so these runs do not establish a changed-input speedup.

The official unchanged workload at clean revision `1e9c3256739008cd8cd4211dd789f50c58aabe88` recorded p95 values of 226.503, 286.844 and 256.718 µs. Median p50/p95/p99 were 200.823/256.718/260.774 µs. Each run recorded 24576 bytes p50 and 15618 candidates. All scaling checks, island diagnostics and crossing hashes matched. Collider and islands route passed their budgets. Grid, both mixed and both budgeted crossing workloads missed.

## Spatial grid (#348)

At clean revision `ee481d51c10ed2ba934b7297938d061624b31ebb`, the same three-JVM comparison gave the following times for rebuilding and querying 1,024 boxes. Both modes visited 15,618 candidates in every run. The ordered reference test also compares each query before and after reversing insertion order.

| Grid | p95 µs by run | Median p50 µs | Median p95 µs | Median p99 µs | Median p50 bytes |
| --- | --- | ---: | ---: | ---: | ---: |
| Reused | 653.646, 582.820, 605.403 | 507.065 | 605.403 | 755.140 | 706640 |
| Fresh | 849.974, 1251.930, 883.964 | 756.272 | 883.964 | 1274.133 | 1106960 |

Reused-grid median p95 fell 31.53% from 884.217 µs, with one run above 650 µs. Median allocation fell from 1224352 to 706640 bytes. Both median budgets passed. Fresh-grid p95 fell from 1286.625 to 883.964 µs and allocation from 1520504 to 1106960 bytes.

The grid compares all three coordinates on hash collisions. Rebuild clears bucket contents and links, reuses lists in first-encounter order, drops surplus buckets, and shrinks the hash table below one-eighth occupancy. Lists with more than 256 items release their backing arrays at the next rebuild, so repeatedly dense buckets may allocate again. CCD and contact queries share a world-local ordered set. Island scheduling owns another. These sets clear their references after each pass and retain table capacity for later queries. Public queries without caller scratch still return independent sets.

Scaling checks, island diagnostics and all four crossing hashes matched. Median tick p95 passed for islands route (118.999 µs), mixed-bands 4 (277.128 µs) and reinforced crossing (342.347 µs). Mixed-full 4 (268.254 µs) and overloaded crossing (322.016 µs) missed. The unchanged collider batch remained within budget at 266.582 µs and 24576 bytes.

## Solver and trigger scans (#350)

Clean revision `014dcc3b8fbaa5b3df10df81a452b2b8a05146e6` shared one identity index per substep, rebuilding it if a joint changed body order. The solver queries every body in insertion order. Bodies before the first positive solver weight cannot be the later member of a solvable pair, so they require bounds validation but no grid insertion. Each pass rechecks that prefix. Island scheduling still builds the complete grid. Trigger scans visit only pairs with a trigger and preserve exits when the last trigger disappears.

The three-JVM comparison below uses the original archive. The overloaded p95 samples were 233.994, 224.579 and 223.257 µs. Reinforced samples were 174.434, 171.820 and 177.638 µs.

| Tick workload | Archived p95 µs | p50 µs | p95 µs | p99 µs | Mean bytes/tick |
| --- | ---: | ---: | ---: | ---: | ---: |
| Crossing empty | 418.783 | 72.520 | 144.218 | 205.680 | — |
| Crossing overloaded | 381.517 | 76.536 | 224.579 | 331.601 | — |
| Crossing reinforced | 443.029 | 76.446 | 174.434 | 228.556 | — |
| Crossing bypass | 401.496 | 75.504 | 228.826 | 291.871 | — |
| Islands full | 204.990 | 108.825 | 146.451 | 214.183 | 130257 |
| Islands near | 187.313 | 85.009 | 119.080 | 161.865 | 85470 |
| Islands middle | 154.794 | 65.279 | 90.587 | 137.528 | 67354 |
| Islands far | 105.300 | 45.759 | 62.505 | 101.804 | 49141 |
| Islands route | 168.034 | 66.220 | 102.976 | 146.221 | 68874 |
| Islands active-full | 46.100 | 19.670 | 24.027 | 48.133 | 20568 |
| Islands active-near | 48.864 | 22.044 | 30.597 | 58.819 | 23126 |

Six budgets passed. Mixed-full 4 was the remaining miss at 254.234 µs p95 against 250 µs. Scaling checks, island counters and all four replay hashes matched.

Run the separate scene 6 profile with the same test source on both revisions.

```sh
mvn -pl voxel-physics -am -Dtest=CrossingProfileBenchmark -Dsurefire.failIfNoSpecifiedTests=false -DargLine=-Xmx768m test
```

After one warm-up pass, instrumented broadphase totals over 840 ticks fell from 83.81 to 31.36 ms overloaded and 124.58 to 33.84 ms reinforced relative to `2c8c5cb`. These single-run diagnostics include phase timing overhead. On both revisions, SHA-256 of the concatenated ASCII replay hashes for all 2,520 ticks in mode order was `570b4ced2fb8840022a035f27d5bd494a3698cd76c00e2320d40fcada909327b`.

All 596 reactor tests passed with stack drift enabled. After 360 settling ticks, all four boxes slept for all 7,200 measured ticks. Maximum horizontal and vertical displacement, speed and spin were zero. Maximum angular drift was 1.45519152e-11 radians.

## Final comparison and mixed districts (#351)

All seven p95 targets and both allocation targets passed on clean revision `f1633ee5800be01bcc7364a336e01b792a6d29f3`. Compare the [first](final-1.json), [second](final-2.json) and [third](final-3.json) scaling reports and corresponding [first](final-1.log), [second](final-2.log) and [third](final-3.log) benchmark extracts to the original archive with the command below. It returns 0 and reproduces the full comparison from the unfiltered logs.

```sh
python3 tools/physics_perf.py docs/physics-perf/final --gate
```

| Workload | Unit | Original p95 µs | Final p50 µs | Final p95 µs | Change p95 | Final p99 µs | Limit p95 µs | Original → final / limit p50 bytes |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| collider 1024 | batch | 2458.546 | 198.720 | 242.647 | −90.13% | 299.042 | 600 | 1196032 → 24576 / 400000 |
| grid-reused 1024 | batch | 884.217 | 433.456 | 513.426 | −41.93% | 648.720 | 650 | 1224352 → 706672 / 850000 |
| crossing overloaded | tick | 381.517 | 61.072 | 202.757 | −46.86% | 262.026 | 320 | — |
| crossing reinforced | tick | 443.029 | 58.428 | 145.980 | −67.05% | 192.831 | 360 | — |
| mixed-full 4 | tick | 297.880 | 103.397 | 169.165 | −43.21% | 217.498 | 250 | — |
| mixed-bands 4 | tick | 355.467 | 118.119 | 198.810 | −44.07% | 297.119 | 300 | — |
| islands route | tick | 168.034 | 49.204 | 101.013 | −39.89% | 175.234 | 160 | — |

### What changed

The opt-in `DistrictProfileBenchmark` runs the existing mixed scene with phase diagnostics. Over 120 measured four-district ticks, broadphase totals fell from 17.06 to 6.71 ms full and 18.04 to 6.40 ms scheduled in single diagnostic runs relative to `8e12e2c`. These measurements include instrumentation overhead.

Grid rebuilds still evaluate every supplied bound. Up to 4,096 items, matching identity, order and all six integer cell limits allow the existing buckets to stand. Larger grids rebuild directly. Contact iterations cache up to 32 ordered candidates per query in worlds of at most 2,048 bodies. A changed grid, omitted prefix length or live query span invalidates reuse. Larger cases still visit all candidates. Each substep releases cached candidate references, including on exceptions. Contacts use current geometry on every pass. CCD and scheduling make independent queries. Only the four known final joint classes skip the order check. Timestep, tolerances and pass counts are unchanged.

The first attempt (`5539573`) cached only contact-pass work. Reused-grid p95 missed at 665.215 µs. Sharing membership checks across ordinary rebuilds brought its three p95 values to 517.502, 501.868 and 513.426 µs. The fresh grid cost 884.567 µs p95 and 1187560 bytes p50 versus the original 1286.625 µs and 1520504 bytes. Tracking spans raised fresh allocation from 1106960 bytes in #348. Both grid modes retained 15,618 visits.

### Controls and limitations

Two-district full and scheduled p95 rose to 226.202 and 245.441 µs in #350. They finished at 89.686 and 129.816 µs against the original 164.609 and 178.039 µs. One-district p95 improved slightly, though p50 rose from 63.496 to 73.211 µs full and 66.771 to 75.494 µs scheduled.

Four controls were slower at p95 than in the original archive. Sparse 1,024 rose from 395.808 to 421.687 µs. Water 1, 2 and 4 rose from 8.864, 12.339 and 26.660 µs to 68.063, 14.462 and 37.977 µs. Water 4 had already risen to 29.374 µs in #350. These controls have no fixed budget. The water implementation and benchmark inputs did not change. Water 1 varied from 7.992 to 72.039 µs across the three final JVMs without a recorded collection.

A separate warm-up experiment repeated the water loop from PhysicsScalingBenchmark in three JVMs with the same heap cap. For each of 40 rounds, create fresh DistrictWorkload.channels for counts 1, 2 and 4 in order. Warm each for 120 ticks, time the next 120 ticks individually and take sorted sample 114 (one-based). Compare each JVM's median p95 over rounds 1–8 and 33–40, then take the median across JVMs. The three counts went from 23.380 to 6.049 µs, 59.225 to 12.064 µs and 111.930 to 27.452 µs. This shows sensitivity to warm-up. The cause of the official regressions remains uncertain, and the table uses only the fixed protocol.

### Correctness

All 600 reactor tests passed with stack drift enabled. The stack slept for all 7,200 ticks with zero positional drift. The 2,520-state crossing digest matched #350. Scaling checks, all four crossing hashes and island diagnostics matched the original archive. Across 240 ticks each at 1, 2 and 4 districts, peak position difference was 4.322 mm or less, peak water error was below 0.000004 m³, and CCD and structural scans never exhausted their budgets. Scheduled runs visited 240, 480 and 960 edited cells respectively. Full and scheduled particles matched exactly.
