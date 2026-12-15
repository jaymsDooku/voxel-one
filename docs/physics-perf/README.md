# Physics performance roadmap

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
