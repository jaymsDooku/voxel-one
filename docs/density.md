# Density baselines

From the repository root with Git, JDK 17+ and Maven, run the reduced CI tests or select an experiment explicitly. Use a clean checkout so the recorded HEAD identifies the code under test. Allow 2 GiB of Java heap plus system memory for the packed run.

```sh
mvn -pl voxel-core -Dtest=DensityBenchmarkTest test
mvn -pl voxel-core -Dtest=DensityBenchmark#mesh -DargLine=-Xmx2g test
mvn -pl voxel-core -Dtest=DensityBenchmark#packed -DargLine=-Xmx2g test
```

Selecting `-Dtest=DensityBenchmark` runs both experiments. The CSVs in `voxel-core/target/` include revision, JVM, maximum heap bytes and seed. Timings are single observations, including possible JIT and GC costs. There are no timing gates.

## Isolated chunk geometry

`density-mesh.csv` measures one synchronous `MeshDataGenerator.generate` call per row. Construction, validation and readback are outside the timer. Each full block spans 16³ fine positions. The uniform solid uses 4,096 stone blocks. Adjacent checkerboards alternate stone and air at depth four, filling blocks along X then Y then Z in a 4 × 3 footprint. The additional material case fills eight adjacent blocks with six opaque materials selected per fine cell by Java Random seeded with 748291.

The original external probe at `3f113c82690cd28755fa4bfcb07e0d48ab2b3931` produced these results independently for both V3 and V6 on Linux x86-64. It had no material case or timings.

| Case | Occupied fine cells | Quads | Mesh bytes | Outcome |
| --- | ---: | ---: | ---: | --- |
| Solid | 16,777,216 | 6 | 1,296 | OK |
| Checker 1 | 2,048 | 12,288 | 2,654,208 | OK |
| Checker 8 | 16,384 | 98,304 | 21,233,664 | OK |
| Checker 13 | 26,624 | 159,744 | 34,504,704 | OK |
| Checker 14 | 28,672 | — | — | VERTEX_LIMIT |
| Checker 20 | 40,960 | — | — | VERTEX_LIMIT |

Quads use six indices each. Mesh bytes cover the vertex, index and optional surface array payloads. Scheduler fit compares this sum to the detailed scheduler's completion cap (currently 48 MiB). SCHEDULER_LIMIT means generation succeeded but the payload exceeds that cap. VERTEX_LIMIT and INDEX_LIMIT leave geometry and fit as literal `null` because generation stopped. Later versions may complete those rows. No scheduler, GPU upload, drawing, frame time or total memory usage is measured.

## Independent packed storage

`density-packed.csv` reports allocation and fill time together, then full verification time in reverse slab order. All slabs remain reachable through verification. Each contains 32³ bricks of 8³ slots, with two four-bit codes per byte. The generator uses seed 748291 and puts one air code per 16 slots. Histogram bins run from air (0) through material codes 1–15. Each preset uses the smallest whole number of slabs reaching its occupied target.

| Target | Slabs | Verified slots | Occupied | Payload bytes |
| --- | ---: | ---: | ---: | ---: |
| 10M | 1 | 16,777,216 | 15,728,640 | 8,388,608 |
| 100M | 7 | 117,440,512 | 110,100,480 | 58,720,256 |
| 1B | 64 | 1,073,741,824 | 1,006,632,960 | 536,870,912 |
| 2B | 128 | 2,147,483,648 | 2,013,265,920 | 1,073,741,824 |

The last row reproduces the historical standalone probe (4,194,304 bricks and 134,217,728 air slots). The 1 GiB covers raw packed bytes only. The experiment excludes JVM overhead, arbitrary attributes, indexes, edits, persistence, live world storage, simulation and rendering.

## F3 detail counters

F3 cycles through statistics, LOD colours and off. The panel refreshes every 250 ms while visible. Loaded counts use the current chunk map and cache tree counts per geometry revision. Opening F3 or editing many chunks can make the next refresh more expensive.

- **Occupied fine cells** counts non-air positions at 16³ per full block. **Logical SVO entries** counts non-null branches and leaves in the loaded sparse voxel octrees. Shared entries count once per occurrence. Neither number measures heap bytes.
- **Installed detail** counts indexed quads and array payload MiB in loaded chunk meshes, including older geometry retained while a replacement is pending. **Submitted detail** covers main-view chunk draws after detail selection, frustum and Hi-Z checks. GPU culling and depth tests can further reduce what appears on screen. Neither includes distant terrain, separate models, scenery or shadow draws. Visible fine cells, actual GPU allocation and surviving pixels are unavailable from these counters.
- **Failed now** separates loaded chunks still using an older mesh from those without one. These markers expire on invalidation, successful installation or eviction. **Failures total** counts observed detail budget, other build and upload failures during this world session. Stale and cancelled jobs are excluded. **Volume fallbacks** belongs to the selected distant terrain tiles and has a separate scope.
- **Frame p50/95/99** uses nearest ranks over up to 120 completed loop iterations in milliseconds, including swap, recorder and frame pacing. **Detail upload MiB/s** divides bytes reported by successful upload slices by the same window's wall time. A skipped upload contributes zero bytes. Each world or replay starts with an empty window. Before the first completed frame the panel shows unavailable.

### Camera replay

Use a graphics-capable desktop. From a clean checkout, capture the Git revision and use fresh output directories. The replay sets an isolated home before starting the game. Omit `-Drecord=true` for a run without video encoding.

```sh
git rev-parse HEAD
mvn -pl voxel-core -Dtest=DensityStatsTest,DetailedMeshSchedulerTest test
mvn -DskipTests package
java -Drecord=true -cp target/voxel-one-1.0-SNAPSHOT-client.jar deploy/DensityReplay.java target/bridge bridge 960 540
java -Drecord=true -cp target/voxel-one-1.0-SNAPSHOT-client.jar deploy/DensityReplay.java target/fragment fragment 640 400
```

Both V3 scenes use seed 748291 and production streaming. The synthetic 96-block bridge is about 200 blocks from the initial eye along negative Z. The fragmented scene inserts a nearby 14-block brick checkerboard to exercise the detail budget. After 178 stationary warm-up frames, the camera moves along X by 1/16 block per frame for 32 frames. F3 advances at offsets 0, 14 and 28. The replay saves the latest panel text at offsets 12 and 26 as `STATS.txt` and `LOD.txt`. With recording enabled, the game receives F10 at offsets 0 and 30 and writes under `home/.voxel-one/recordings/` within each run. Camera positions are indexed by frame. Streaming completion, timings, panel refresh and video frame counts vary with the machine.
