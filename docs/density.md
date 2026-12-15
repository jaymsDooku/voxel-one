# Density baselines

From the repository root with Git, JDK 17+ and Maven, run the reduced CI tests or select an experiment explicitly. Use a clean checkout so the recorded HEAD identifies the code under test. Allow 2 GiB of Java heap plus system memory for the packed run.

```sh
mvn -pl voxel-core -Dtest=DensityBenchmarkTest test
mvn -pl voxel-core -Dtest=DensityBenchmark#mesh -DargLine=-Xmx2g test
mvn -pl voxel-core -Dtest=DensityBenchmark#packed -DargLine=-Xmx2g test
```

Selecting `-Dtest=DensityBenchmark` runs both experiments. The CSVs in `voxel-core/target/` include revision, JVM, maximum heap bytes and seed. Timings are single observations, including possible JIT and GC costs. There are no timing gates.

## Isolated chunk geometry

`density-mesh.csv` measures one synchronous `MeshDataGenerator.pages` call per row including per-page length accounting. Fixture construction, edit validation and readback are outside the timer. Each full block spans 16³ fine positions. The uniform solid uses 4,096 stone blocks. Adjacent checkerboards alternate stone and air at depth four, filling blocks along X then Y then Z in a 4 × 3 footprint. The additional material case fills eight adjacent blocks with six opaque materials selected per fine cell by Java Random seeded with 748291.

The original external probe at `3f113c82690cd28755fa4bfcb07e0d48ab2b3931` produced these results independently for both V3 and V6 on Linux x86-64. It had no material case or timings.

| Case | Occupied fine cells | Quads | Mesh bytes | Outcome |
| --- | ---: | ---: | ---: | --- |
| Solid | 16,777,216 | 6 | 1,296 | OK |
| Checker 1 | 2,048 | 12,288 | 2,654,208 | OK |
| Checker 8 | 16,384 | 98,304 | 21,233,664 | OK |
| Checker 13 | 26,624 | 159,744 | 34,504,704 | OK |
| Checker 14 | 28,672 | — | — | VERTEX_LIMIT |
| Checker 20 | 40,960 | — | — | VERTEX_LIMIT |

### Paged detail output

The paged path produces 172,032 quads (37,158,912 bytes, six pages) for 14 checker blocks and 245,760 quads (53,084,160 bytes, eight pages) for 20 in both versions. Run `mvn -pl voxel-core -Dtest=PagedMeshTest test` to check exact counts, page-local indices, tiny page seams, materials, picking, backpressure and cancellation.

Each quad contributes 36 vertex floats, six indices and 12 surface floats for 216 bytes. Counts and bytes in the CSV sum all pages. `fits_scheduler` checks each page against the unchanged 48 MiB result bound. SCHEDULER_LIMIT indicates an individual oversize result. VERTEX_LIMIT, INDEX_LIMIT and PAYLOAD_LIMIT leave geometry, page count and fit as literal `null` when generation stops. This CPU experiment excludes the scheduler, GPU upload, drawing, frame time and total memory usage.

- The greedy, strip and edited block writers check whole quads before growth. They split output at 32,768 quads (6.75 MiB), preserving the original sampling domain and face order. The legacy single-mesh API retains its vertex and index limits.
- One scheduler worker builds pages. Three page slots are shared across all jobs, including the current sliced upload. A full queue pauses the worker until the render thread releases a page. Four page payloads including the producer copy take at most 27 MiB. The remaining 21 MiB covers vertex/index scratch (up to 9 MiB after growth), the bounded 16³ block mesher (under 10 MiB including trimmed copies), and the 256 KiB upload slice. This is a live geometry buffer budget. JVM objects, snapshots, driver storage, and garbage awaiting collection are separate. Worker elapsed time includes backpressure.
- Only the oldest job stages GL pages, up to 64 MiB for one replacement, separate from the prior installed mesh. It publishes a complete page list and water metadata together after a final identity and revision check. The previous detail or available distant parent stays in use meanwhile. A first load exceeding the staging cap gets a complete coarse mesh using one occupied material per partial block. This proxy can fill visible gaps and simplify colours. Picking and collision continue to use the original voxels. A subsequent edit can replace the proxy. The F3 Coarse count tracks installed proxies separately from distant fallbacks.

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

Both V3 scenes use seed 748291 and production streaming. The synthetic 96-block bridge is about 200 blocks from the initial eye along negative Z. The fragmented scene inserts a nearby 14-block brick checkerboard to exercise paging. Add `-Ddensity.blocks=20` before `-cp` to test eight pages or `-Ddensity.blocks=28` for a cold coarse fallback. With `-Ddensity.settle=true` the fragment replay waits up to 1,200 extra stationary frames for a complete column and submitted detail counts at least as large as the fragment. It logs the extra frames and preserves measured frame indices. After 178 standard warm-up frames and any extra wait, the camera moves along X by 1/16 block per frame for 32 frames. F3 advances at offsets 0, 14 and 28. The replay saves the latest panel text at offsets 12 and 26 as `STATS.txt` and `LOD.txt`. With recording enabled, the game receives F10 at offsets 0 and 30 and writes under `home/.voxel-one/recordings/` within each run. Camera positions are indexed by frame. Streaming completion, timings, panel refresh and video frame counts vary with the machine.

## Artist model pages

A model uses up to 32³ voxels. Every scanline in a 32³ grid has at most 32 occupied-to-air or air-to-occupied transitions, including the two boundaries. Three axes give at most 98,304 quads before any merging. Each page holds at most 8,192 quads. At 36 vertex floats and six indices per quad, the maximum is 12 pages and 15.75 MiB of geometry per model. Validation counts faces without building these buffers. The original single-mesh limits for terrain and scenery still apply.

The renderer caches up to 64 MiB of model geometry by type, evicting the least recently used types. The editor preview, a replacement being uploaded, driver overhead and per-page instance buffers are separate. Placed instances render in groups of up to 4,096. Many distinct high-detail types in one view can trigger repeated uploads. Picking and collision use the model octree.

Run the CPU tests and the opt-in GL draw and allocation checks from the repository root. The latter need a desktop with OpenGL 3.3 and use the shadow shader to check submissions independently of lighting. On Windows use a semicolon between the classpath entries.

```sh
mvn -pl voxel-core -Dtest=VoxelModelTest,AssetCatalogTest,ModelSculptorTest test
mvn -DskipTests package
javac -cp target/voxel-one-1.0-SNAPSHOT-client.jar -d target/model-smoke deploy/ModelPagesSmoke.java
java -cp target/model-smoke:target/voxel-one-1.0-SNAPSHOT-client.jar dev.jayms.ModelPagesSmoke
```
