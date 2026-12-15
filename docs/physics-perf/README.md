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
