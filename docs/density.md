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

## Engine brick storage

`BrickVolume` stores raw 32-bit values, including zero for air and all LED tint bits. A bulk build visits each source position once. Each leaf chooses uniform, sorted sparse, palette (1, 2, 4 or 8 bits per index) or direct storage by estimated size, counting the local dictionary or sparse offsets. Beyond 256 distinct values, sparse or direct storage retains every bit. An immutable edit copies the directory root, one group of at most 64 references and the changed leaf. Bounds are checked before offsets are calculated.

Run from a clean checkout. The full experiment needs room for the 4 GiB test heap plus Maven and system overhead.

```sh
mvn -pl voxel-core -Dtest=BrickVolumeTest test
mvn -pl voxel-core -Dtest=BrickBenchmark#layouts test
mvn -pl voxel-core -Dtest=BrickBenchmark#full -DargLine=-Xmx4g test
```

### Layout choice

`voxel-core/target/brick-layouts.csv` compares one 16³ block across the persistent octree (SVO), eight 8³ leaves and one 16³ leaf. Each row reports the median of five runs after three warm-ups. Each run measures 65,536 seeded random reads and a separate sequence of 128 copy-on-write edits. Read and full post-edit hashes must match. Edit allocations are thread-allocated bytes, or -1 when unavailable. The terrain case uses the first partial V6 surface block along positive X from the origin. Input generation and initial packing are outside the measurements.

One Linux OpenJDK 21 development run with seed 748291 gave these results. Each triple follows the order SVO / 8³ / 16³. Timings are workload observations and can vary across JVM runs.

| Input | Estimated bytes | Reads (µs) | Edits (µs) |
| --- | --- | --- | --- |
| Uniform stone | 48 / 232 / 96 | 212 / 506 / 492 | 180 / 2269 / 11503 |
| Sparse stone | 6648 / 824 / 376 | 864 / 1618 / 1978 | 30 / 461 / 4545 |
| Checker | 91296 / 1128 / 656 | 1087 / 458 / 437 | 22 / 379 / 2990 |
| 15 materials | 140448 / 3112 / 2248 | 733 / 429 / 437 | 126 / 2409 / 2873 |
| Random LED tints | 140448 / 16744 / 16496 | 726 / 321 / 338 | 18 / 340 / 2516 |
| V6 surface | 984 / 680 / 656 | 691 / 1015 / 498 | 28 / 367 / 3963 |

The 16³ layout used less memory than 8³ in every case and read checker and mixed terrain quickly. Sparse reads and edits favored the octree. Checker edits allocated 43,008 / 794,704 / 3,571,504 bytes respectively. The game therefore keeps the authoritative octree for edits, picking, collision and snapshots. Live chunk and mesh snapshot fine-cell reads lazily pack **only edited fractional blocks** into 16³ leaves. An edit invalidates that block. A first read pays the conversion cost and repeated reads reuse it. Snapshots copy cache references and can build missing leaves from captured trees, including loaded neighbors. Untouched generated terrain stays on its existing path.

These standalone size estimates assume compressed references, 16-byte array headers and 8-byte alignment. SVO counts charge 24 bytes per logical node and 48 per child array, ignoring sharing. Brick estimates include directory and leaf objects. A packed game block adds storage alongside its tree, plus cache references and tracking bits. The table does not estimate total game heap or frame time.

### Full fixture verification

`voxel-core/target/brick-full.csv` records the revision, JVM, heap, seed, edge, counts, storage, timings and histogram. The default uses the game's 16³ edge. Add `-Dbrick.edge=8` to compare the alternative. The test keeps all 128 production volumes resident through verification. For every slab it maps the independent packed oracle's index to X + 256Y + 65,536Z. It then visits slabs in reverse order, comparing every engine read to the oracle and checking the historical histogram. Required totals are 2,147,483,648 slots, 2,013,265,920 occupied and 1,073,741,824 bytes of packed index payload. Palette tables, array headers and the directory are reported separately as estimated metadata. This workload exercises engine storage without creating a live world or renderer.

## Brick override snapshots and deltas (DEN-006)

The game retains the ordered override history as the replay source. The serialized form represents **overrides relative to seeded generation**. An absent edit leaves procedural content alone. An explicit air edit erases it. The unit is one world block (16³ fine cells). Global fine coordinates use floor division and floor modulus by 16, so fine X = -1 belongs to block -1 at local X = 15. Partial edits retain their depth, piece ID, local coordinates and full LED tint, including black.

### Compatibility and operation

- Offline worlds still read versions 3 through 8. A new, unedited world writes version 8. Once edited, the world writes version 9 with a framed edit section between player health and the drop count. An undo to empty retains the revision. The separate city file and gameplay inventory formats are unchanged.
- Standard desktop protocol 30 and staging protocol 31 retain their existing wire formats and default server checkpoint marker -8. Start a dedicated 32-session server with **`--brick-edits`** for the isolated desktop profile `0x425201`. Updated desktop clients retry with that version after the normal version refusal. Older clients see a version mismatch before account creation. The extended roster and mobile gateway do not support this profile. Client block requests and the server's permission, inventory, range and collision checks are unchanged.
- A brick server writes checkpoint marker -9 and accepts older checkpoints. Once a -9 save is loaded, even the standard server keeps writing -9 to preserve revisions. **Keep a backup before migration.** Older binaries cannot read the new save markers. Both writers stage a temporary file and use the existing replace procedure. Recovery opens the last completed save and ignores abandoned temporary files.
- `WorldVoxels.History.applyBatch` validates a local override transaction, returning a single-use undo token bound to that history and revision. Up to 8,192 edits and 8,192 prior overrides in the touched blocks are allowed. Restore removes the touched overrides, restores their previous per-block order (including absence), and advances the revision. Any intervening mutation makes the token stale. Save or replay the resulting history to rebuild derived world data. The token itself is in memory only. This API covers world overrides only. It offers no multiplayer undo request, player-facing undo control, inventory rollback or city simulation rollback.

Override history allows 2,000,000 entries and revisions through `Long.MAX_VALUE - 2_000_000`. Before mutating the world or inventory, each ordered batch must fit at every step, including any intermediate deltas. A replacement or a parent covering existing children can still fit a full history. At the final revision even a replacement or undo would require a new revision and is rejected. The last valid snapshot remains readable.

### Format and ownership for NET-10 through NET-12

The world owner cuts immutable snapshots and model prerequisites under its existing lock. The desktop reader validates the model library in wire order, including definitions queued ahead of a delta. Game-thread polling applies the decoded edits in order. The existing `CITY_WORLD` server event carries ordered delta frames only on the isolated profile, including accepted single edits. A retained snapshot has a revision independent of its compacted count. Each subsequent edit advances the revision by one, even when it replaces a prior override.

While an initial snapshot is in flight, the server retains up to 256 ordered events or 4 MiB per joining peer, including the message type byte. After READY it queues newly required models, then those same immutable frames, then resumes live delivery under the same lock. Deltas never coalesce. The NET-05 outbox also enforces its aggregate 512-frame and 4 MiB limits across the entire handoff. Overflow rejects admission before the writer starts and counts as an output queue rejection. This covers a parent edit deleting a child even if the parent's value is unchanged. The reader ignores an exact repeat of the most recently accepted delta. Conflicts, stale bases, gaps or catch-up overflow close the connection. Rejoining retrieves an authoritative baseline. This remains a whole-world bootstrap. Interest selection, scheduling, prioritization and per-chunk subscriptions belong to the network streaming work. A future spatial stream needs an explicit stream identity and its own revision sequence before filtering these deltas.

The big-endian frame consists of magic/version `0x42524b01`, generator (int), base and target revisions (long), edit count (int), length-prefixed pages and CRC32 (int) over the header and page payloads. Snapshot base is -1 with up to 2,000,000 overrides. A delta has 1–8,192 changes and target = base + count. Each page holds up to 8,192 edits in sequence. Mode 0 carries the original 24-byte edits. Mode 1 carries a 16-bit palette count, up to 256 four-byte type/RGB entries and three-byte references. Their first 16 bits contain a fresh-address flag, three depth bits and Z/Y/X nibbles. A fresh address inserts three signed block coordinates before the palette index. Each page starts with an address. High entropy or expansion selects raw mode. The decoder checks page lengths, indices, edit validity, generator, model prerequisites and checksum before publishing any edits.

### Reproduction

```sh
mvn -pl distribution -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=BrickEditsTest,BrickSaveTest,BrickSessionTest,EditHistoryTest,OfflineWorldCompatibilityTest,ProtocolCompatibilityTest,MultiplayerTest,AdmissionTest,ServerMetricsTest test
```

The negative-coordinate fixture covers 4,096 cells with explicit air and tinted LEDs. The old stream occupies 98,308 bytes including the count. The framed snapshot occupies 12,467 bytes including header, length and CRC. The test compares all 4,096 decoded raw values. This comparison excludes common save sections, TLS and transport overhead.

## Opt-in opaque brick traversal (DEN-007)

Launch the desktop client with `-Dvoxel.brickTraversal=true` before `-jar` or `-cp`. The default remains bounded mesh pages. In the asynchronous gameplay scheduler a chunk exceeding the 64 MiB detail limit can instead use OpenGL 3.3 camera-ray traversal. With at least 24 edited mixed blocks the worker counts the greedy faces first so a pathological checkerboard need not allocate and upload the doomed mesh. The ordinary page writer still guards every emitted face. Synchronous bootstrap and CLI mesh generation retain their previous behaviour.

The unit of selection is a whole 16-block-wide chunk. Air and ordinary opaque materials qualify. Water, glass, ice, tinted or plain LEDs, models, or more than 59 mixed blocks exclude the chunk. A transparent neighbour in another chunk stays on its own path. Unsupported over-budget replacements retain the previous complete geometry until another edit. First loads use the usual coarse proxy. A failed GL upload retains earlier geometry or the parent LOD if available. This is a prototype for sparse concentrations of porous detail. It does not accelerate every dense region.

Each frozen snapshot packs into one `GL_R32UI` texture buffer. A 4,096-word directory holds uniform material IDs or offsets, followed by 256 RGB/material-layer entries and 1,024 words per mixed block (four 8-bit codes per word). The maximum is 64,768 words or 259,072 bytes, within the 65,536-texel GL minimum. The complete payload and proxy fit one scheduler page slot. Uploads share the per-frame mesh byte budget. Publication uses the existing chunk, mesh and model revision checks. Superseded, evicted and cancelled resources close with their mesh stage.

After frustum and Hi-Z selection, a scissored triangle reconstructs the jittered perspective or orthographic ray in view space. The shader clips against the chunk, skips uniform blocks and steps through mixed ones at 1/16-block spacing. It advances tied axes together within 0.00003 fine-cell ray units, choosing X then Y then Z for the normal. A near point inside solid sees its first exit. Chunk outer faces are closed independently as in sealed mesh snapshots. The hit writes projected fragment depth and supplies its outward normal, material tile and colour to the shared voxel lighting and fog shader. Unit 14 replaces the local reflection cubemap on these draws. The shadow and reflection passes see the coarse proxy, so small openings can cast solid shadows. Terrain corner palette blending is omitted. Picking and collision use the original world data.

F3 **Traced** counts submitted camera traversal draws when nonzero. **Budget** counts the mesh limit encounter, including successful switches. **Coarse** excludes proxies with a live traversal texture. Installed mesh totals include the proxy, submitted mesh totals exclude it on traced camera draws, and detail upload bytes include texture slices. Mesh draw counters do not include the fullscreen triangle.

### Reproduction

Use a desktop GL context and a fresh output directory. The classpath separator shown is for Linux.

```sh
git rev-parse HEAD
mvn -pl voxel-core -Dtest=BrickTraversalTest,BlockRaycasterTest,MeshDataGeneratorTest,PagedMeshTest,DetailedMeshSchedulerTest,DensityStatsTest,VoxelModelTest test
mvn -DskipTests package
JAR=target/voxel-one-1.0-SNAPSHOT-client.jar
javac -cp "$JAR" -d target/brick-smoke deploy/BrickTraversalSmoke.java
java -cp "$JAR:target/brick-smoke" dev.jayms.render.BrickTraversalSmoke
java -Dvoxel.brickTraversal=true -Ddensity.blocks=28 -Ddensity.settle=true -Drecord=true -cp "$JAR" deploy/DensityReplay.java target/brick-replay fragment 960 540
```

The smoke reads a floating-point colour and depth target. Its independent CPU reference sorts all fine-grid plane crossings and samples the intervals using the chunk's material API. It checks 21 directed rays, 1,024 tied-plane seam cases and 8,192 seeded rays with exact normals and IDs and an absolute window-depth tolerance of 0.0001. Cases cover both projections, compensated jitter, six axes, diagonals, seams, empty space, near clipping, solid interiors and edits. It also checks foreground rejection, daylight response, picking, a water neighbour, glass exclusion, stale partial uploads, eviction and disposal. This measures correctness at sampled pixels, not frame throughput or performance on other GPUs.

## Same-frame GPU visibility (DEN-008)

Set `-Dvoxel.visibility=off|auto|force` on the desktop JVM. The default is **off**. Unrecognised values, unavailable OpenGL 4.3 and `-Dvoxel.gl33=true` select the ordinary path. This experiment is separate from `voxel.experimentalGpuDraw` and the GL 3.3 brick traversal prototype. Leave the other experimental draw switch off when measuring.

- **Auto** measures eligible quads and page counts in each new camera's frustum and detail selection. It requires three consecutive frames with at least 65,536 quads and two pages to enter. It exits after six consecutive frames below 32,768 quads or two pages. Incompatible targets immediately reset the decision. These workload thresholds are experimental. A large visible mesh can still cost more with assistance.
- **Force** bypasses the workload thresholds. Both modes need at least one eligible occluder and one candidate. F3 **GPU tests** counts chunks sent to compute. Generated triangle counts after indirect suppression are unavailable in game. Mesh draw and triangle counters include private prepass submissions and count requested indirect indices before suppression.
- The prototype supports single-sample targets up to 4,000,000 pixels with the full viewport, conventional depth and opaque scene state. Scissoring, blending, stencil, unsafe depth state, a busy storage binding or incompatible clip controls bypass the pass. Resource or dispatch failures disable it on the affected renderer. The existing mixed scene depth and previous-frame HiZ are never used.

Each selected frame clears a private 24-bit depth attachment. It draws at most 64 of the closest small opaque chunk meshes (1–2,048 quads) from the colour list using the same vertex program, camera, jitter and raster state. Dirty meshes, coarse proxies, traversed bricks, water, glass, ice and emitters cannot occlude. Models and scenery are separate draws. Edits, camera movement and eviction take effect through a fresh list and fresh depth each frame.

Up to 32 larger opaque chunks (at most 16 pages each) are tested. One 64-lane workgroup per chunk projects its eight corners, expands for floating-point cancellation and two more pixels, then takes the maximum depth over the clipped rectangle. A clear pixel, near-plane intersection, camera inside the box or uncertain projection keeps all pages. Suppression requires the entire rectangle to be nearer by a depth bias of 0.0001 after expansion. The compute shader writes one indexed indirect draw command per page. Command and shader storage barriers precede consumption. Production never reads back depth. Every excluded chunk follows its ordinary path.

### Reproduction and measurements

Use a GL 4.3 desktop with a single-sample profile. The diagnostic requests a hidden core context. On Linux with Mesa the final command also constrains the reported GL version.

```sh
git rev-parse HEAD
mvn -pl voxel-core -Dtest=VisibilityPolicyTest,FrameBudgetTest,GpuTimestampRingTest,BrickTraversalTest,MeshDataGeneratorTest,PagedMeshTest,DetailedMeshSchedulerTest,DensityStatsTest test
mvn -DskipTests package
JAR=target/voxel-one-1.0-SNAPSHOT-client.jar
javac -cp "$JAR" -d target/visibility-smoke deploy/VisibilitySmoke.java
java -cp "$JAR:target/visibility-smoke" dev.jayms.render.VisibilitySmoke
MESA_GL_VERSION_OVERRIDE=3.3 MESA_GLSL_VERSION_OVERRIDE=330 java -Dvoxel.gl33=true -cp "$JAR:target/visibility-smoke" dev.jayms.render.VisibilitySmoke
```

Local Linux trial on Mesa 25.0.7 llvmpipe (LLVM 19.1.7, 256 bits) with `MESA_GL_VERSION_OVERRIDE=4.3` and GLSL 430. The odd 321×219 target used RGBA16F, D24, single sampling, fixed subpixel jitter and unlit voxel colour. Each path warmed for eight iterations and ran 32 measured iterations, alternating which ran first. GL elapsed queries include clear, any private prepass, compute and final draws. Synchronous wall times include issuing those commands and waiting for the result. Both exclude setup, mesh generation, image readback and primitive queries. Memory covers mesh array bytes plus a four-byte estimate per depth texel and 320 command bytes when enabled. Driver and shader overhead are unknown.

| Fixture | Path | Rear triangles generated | Mesh bytes | Extra bytes | GPU p50 / p95 ms | Wall p50 / p95 ms |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| One visible checker block | Off | 24,576 | 2,665,008 | 0 | 0.162 / 0.204 | 1.671 / 1.907 |
| One visible checker block | Force | 24,576 | 2,665,008 | 281,516 | 1.745 / 2.108 | 1.970 / 2.759 |
| 20 hidden checker blocks | Off | 491,520 | 53,094,960 | 0 | 18.561 / 20.798 | 31.156 / 32.418 |
| 20 hidden checker blocks | Force | 0 | 53,094,960 | 281,516 | 0.591 / 1.826 | 1.060 / 2.154 |

All 1,265,382 RGBA/depth pixel comparisons across 18 scenes matched the bounded mesh path in each GL mode. The smoke checks wall-only controls, openings, dirty and transparent occluders, teleports, orthographic and perspective edges, near and inside cameras, eviction, unsupported state and coarse exclusion. The MSAA guard is exercised by supplying a multisample setting. GL 3.3 generated the full rear geometry. The software renderer benefited from complete occlusion and paid extra work for sparse visible detail. Keep the default off until physical GPUs and representative gameplay provide supporting evidence.

## Distant brick detail

See [Sparse volume LOD](distant-voxel-lod.md) for the hierarchy, edit invalidation and reproducible seam and shape error measurements.

## Distant streaming under pressure

The distant cache admits roots first, then complete sibling families. Within those dependencies the scheduler ranks a split by projected height error at the camera (75%) and along recent movement (25%). It uses the measured residual where known, otherwise the cell step. Each axis looks ahead by four planning increments up to 96 blocks. Jumps of 512 blocks or more clear prediction and age. The oldest missing child adds one point every 120 updates up to four points. Camera and near-mask priority protect local detail on slow builds. Under pressure, movement and settings changes apply new measurements. The scheduler keeps a settled cut while stationary so deferred families cannot rotate the camera back out of the cache.

On entry or a non-overlapping jump, missing roots immediately get 4×4 sampled terrain patches with skirts. These temporary roots cover the footprint while ordinary meshes build. Their coarse colours and heights omit authored detail, forests and shadow casting. Sampling and uploading them synchronously can stall the first update. **Temp roots** in F3 counts these separately. **Missing** subtracts the selected, non-fading cut area from the aligned root footprint, before frustum and detailed-column masking. It measures missing horizontal blocks, independent of the accuracy of each proxy.

World changes cancel existing jobs and invalidate the old coverage. An edit invalidates intersecting tiles and affected neighbours, including height errors and caster revisions. Previous coarse meshes remain selectable until replacement. Each upload checks the current world, surface overlay, affected tile revision and pending job identity before staging and again before publication. Unaffected tiles can finish across edits. World lighting and sky already check local authoritative edit stamps. A mesh upload alone does not change those stamps. Distant sun-map updates retain their existing throttle.

### Mesh payload accounting

* **GPU** counts installed vertex, index and surface buffers. Reservations include resident tiles and measured sibling results, charging the larger of old and new per tile. The 64–512 MiB cache setting includes 4 MiB of additional headroom for one staged replacement. The report checks live GPU payload as resident plus staging against the mesh allocator. Duplicate bytes are the smaller of the two simultaneous buffer footprints for the same tile, including replacement of temporary roots. Intentional ancestor meshes are already in resident bytes. The context thread transfers at most 2 MiB per update, including temporary roots. Normal uploads use 256 KiB slices and a soft 1.5 ms deadline. An oversize tile parks its family at the parent until an affected edit or departure from the plan.
* **CPU** allows eight 4 MiB output slots. Completed arrays transfer from reserved to ready within a slot. Cancellation of running work holds the slot until the callable exits. The single worker reserves 12 MiB for doubling the builder arrays and keeping old arrays during copies, plus 10 MiB for the partial-cell writer and its final copy. The context thread allows 256 KiB upload scratch and 128 KiB for one temporary root. The hierarchy charges 20 KiB per summary including its four cuts and edit references, 2.5 KiB per geometry entry including any retained cut and 40 bytes per retained quad. Both entry counts cap at 512 and geometry caps at 32,768 quads. Total CPU payload allowance is 70,123,520 bytes. The CPU peak adds component high-water marks conservatively.
* These are distant mesh payload budgets. They exclude JVM object headers, allocator and driver overhead, terrain generator caches, world history, edit indexes, planning collections and ancillary sampling objects. The worker reads the latest compatible index at start so queued jobs do not retain one historical edit index apiece. The report does not estimate total process memory.

### Flight and jump report

Use a desktop GL 3.3 or newer context. From the repository root run

```sh
mvn -pl voxel-core -Dtest='Distant*Test,AdaptiveTerrainTest,RenderDebugTest,BrickHierarchyTest,LocalLightingCaptureTest' test
mvn -DskipTests package
for v in 3 6; do
  java -Xmx2g -Drevision="$(git rev-parse HEAD)" -Dgenerator="$v" \
    -cp target/voxel-one-1.0-SNAPSHOT-client.jar deploy/TerrainStreamingReport.java \
    "target/streaming-v$v.csv" > "target/streaming-v$v.txt"
done
```

The hidden window runs the production planner, worker and GL uploads without drawing the scene. Seed 748291, a 1080p perspective projection at 70°, Y=90, radius 2048 and error target 6 pixels stress a 64 MiB GPU cache. After cold start the path flies 48 increments of (16,8), reverses 32 increments, edits and undoes a block while work is pending, jumps to (−8192,8192), returns to the origin for one update and jumps to (8192,−8192). The route sleeps 2 ms between ticks. Frame counts are scheduler updates. Timing depends on hardware, JIT and worker scheduling.

The report distinguishes first coverage, completion of all ordinary roots, step 1 at the camera and three idle updates with every admitted tile resident and cancelled work released. Deferred tiles are outside the recovery target. It checks every update for missing area, excess payload, orphan GL bytes and upload failures. It checks for camera regression after recovery, unresolved admitted demand at rest and a 60-second timeout per stop. Oldest admission counts time since first request among currently admitted unresolved tiles, including time deferred. Queue, build and ready-to-upload maxima help separate worker stalls from context-thread transfer delays. No GPU feedback or readback drives admission.

Local Linux trial with Mesa 25.0.7 llvmpipe (LLVM 19.1.7, GL 4.5). Both runs had zero uncovered cut area, zero failures and no pending demand among admitted tiles at the end of each stop.

| Generator | Jump 1 step 1 / drained (ms) | Jump 2 step 1 / drained (ms) | Peak charged CPU / live GPU bytes | Peak duplicate bytes | Evictions / cancelled |
| --- | ---: | ---: | ---: | ---: | ---: |
| V3 | 66 / 544 | 61 / 278 | 57,232,760 / 62,910,096 | 299,160 | 2,321 / 412 |
| V6 | 893 / 3,479 | 7,989 / 17,173 | 58,005,280 / 62,892,792 | 366,552 | 1,225 / 137 |

V6 spent up to 1,342 ms waiting for the worker, 264 ms building one tile and 549 ms waiting after a result was ready. Peak ordinary upload work per update was 2.17 ms. Temporary coverage took up to 89 ms synchronously, including cold startup. V3 maxima for those same stages were 24, 21, 23, 1.72 and 18 ms. These runs point to generation latency and immediate coverage costs as priorities before adding GPU feedback. They do not predict player frame rates or physical GPU performance.

## Exact brick sharing and cosmetic window detail

Both experiments default to off. Enable each independently as a JVM property before `-jar`. Remove the property or set it to `false` and restart to disable it.

### Sharing identical leaves

`-Dvoxel.shareBricks=true` enables one pool per world for the lazy 16³ edited-block read cache. Detached mesh snapshots can populate the same synchronized pool. The authoritative octree, save and wire formats stay unchanged. The pool hashes the edge and all raw cell values. A hash match also requires equal edges and exact equality of the deterministic encoding, including sparse positions, palettes, indices and every colour bit. The maximum is 32 probes per lookup, 1,024 canonical leaves or 4 MiB of encoded leaves. Overflow stores a private leaf. The pool holds canonical leaves until world close, including leaves since edited away. Closing releases the entries and prevents late snapshot reads from refilling them.

`BrickVolume.with` clones the directory, the affected row and one leaf. Tests force identical hashes for distinct sparse, palette and direct contents, edit a shared row, exhaust capacity and read detached snapshots across world close. The optional grouped builder compares ordered identities of eight canonical children for aligned 2×2×2 groups. It is a benchmark alternative. Each live cache entry covers only one block.

Run `mvn -pl voxel-core -Dtest=SharingBenchmark test` and inspect `voxel-core/target/sharing.csv`. A 128³ volume contains 512 copies of the 16³ window. The unique scene applies a different reversible RGB mask per leaf, preserving occupancy and palette cardinality. Each configuration verifies 2,097,152 positions, compares checksums and times five builds and full scans after two warmups. The table shows one local run, with median milliseconds. The size estimate counts reachable leaf and directory identities once, using compressed references and eight-byte alignment. The pool index charge includes an 80-byte object allowance and its arrays. All pool entries in these fresh scenes are reachable from the volume. Figures exclude transient encoding scratch, the authoritative octree and world object graphs. Live per-block wrapper overhead differs from this single-volume benchmark.

| Scene | Sharing | Distinct leaves | Index bytes | Total bytes | Build ms | Scan ms |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Repeated | Off | 512 | 0 | 1,091,792 | 12.98 | 13.95 |
| Repeated | Leaf | 1 | 18,560 | 22,944 | 14.30 | 13.18 |
| Repeated | Leaf and group | 1 | 19,600 | 22,080 | 11.67 | 16.25 |
| Unique | Off | 512 | 0 | 1,091,792 | 11.55 | 13.19 |
| Unique | Leaf | 512 | 18,560 | 1,110,352 | 12.00 | 13.33 |
| Unique | Leaf and group | 512 | 19,600 | 1,112,512 | 9.12 | 16.35 |

One repeated group saved another 864 bytes over leaf sharing. Unique data paid for both indexes and the extra group rows. These results support measuring each scene before enabling sharing.

### Try the window

Build the client with `mvn -DskipTests package`. From the repository root export the ordinary 16³ model without starting the game.

```sh
JAR=target/voxel-one-1.0-SNAPSHOT-client.jar
java -DexportOnly=true -cp "$JAR" deploy/ArchitectureReplay.java target/window
java -Dvoxel.cosmetic32=true -jar "$JAR"
```

Back up any existing editor draft first. Copy `target/window/arcade.vxm` to `~/.voxel-one/models/draft.vxm`. In the game open Models (F7), load the draft and create the item unchanged. Place it and look at its positive-Z side. The matching window gains narrow mortar lines, arch joints and coloured metal trim. The editor still displays the base model. A rename or repaint changes the SHA-256 fingerprint and disables the substitution. Native 32³ models remain untouched.

The renderer checks all 32,768 child occupancy values against their parents and limits the companion to 1 MiB within the normal 64 MiB model mesh cache. A mismatch, excessive cost or failed companion page upload falls back to the original. Only the render mesh survives staging. No companion enters the model library, physics, saves or network. Tests compare 1,024 front rays through the openings and frame with gameplay picking and collision queries. They also cold-load and re-save the authoritative model and placement with both selections.

### Matched production replay

Use fresh output directories. The optional `-Drecord=true` toggles F10 during the camera sequence. Leave it off for measurements.

```sh
mvn -pl voxel-core,voxel-sandbox -am -Dtest=BrickSharingTest,BrickVolumeTest,SharingBenchmark,CosmeticFacadeTest,FacadeSaveTest,VoxelModelTest,BrickSaveTest -Dsurefire.failIfNoSpecifiedTests=false test
mvn -DskipTests package
JAR=target/voxel-one-1.0-SNAPSHOT-client.jar
for mode in false true; do
  java -Xmx2g -Drevision="$(git rev-parse HEAD)" -Dvoxel.cosmetic32="$mode" -cp "$JAR" deploy/ArchitectureReplay.java "target/arches-$mode"
done
java -cp "$JAR" deploy/ArchitectureReplay.java compare target/arches-false target/arches-true
```

The replay uses 15 placed windows, seed 748291, generator V3, 960×540, Low, horizon 512, AA, shadows, vsync and auto exposure off. It warms 120 frames and settles 12 after camera changes. Each view records 48 samples in `frames.csv` and a PNG on a separate frame. Wall time runs from the end of camera setup through update, rendering, HUD and GL completion, excluding swap and screenshot transfer. Draw counts cover the whole scene. The local Mesa 25.0.7 llvmpipe GL 4.5 trial below measures software rendering. Streaming and system noise limit timing comparisons.

| View | 1/16 p50 / 95 / 99 ms | 1/32 p50 / 95 / 99 ms | Mean scene draws off / on |
| --- | --- | --- | --- |
| Close | 174 / 202 / 242 | 179 / 200 / 230 | 159 / 159 |
| Oblique | 168 / 180 / 184 | 179 / 200 / 209 | 148 / 149 |
| Distant | 142 / 247 / 283 | 117 / 153 / 203 | 165 / 166 |

Geometry rose from 214 quads (35,952 bytes) to 391 (65,688 bytes) shared across all 15 instances. These buffer counts exclude instance positions, temporary CPU trees and driver overhead. Both saves matched the original byte for byte. On the brick pier left of the centre window (X 265–324, Y 130–349 from the top left), mean absolute adjacent horizontal and vertical luma difference rose from 0.230 to 1.592 on the 0–255 scale. This local contrast check captures the more distinct mortar pattern. It does not imply better distant readability or finer picking.

## DEN-012 playable district

This route uses the regular offline sandbox, V3 seed 748291. There are 24 buildings of two to five storeys, open entrances, stairs, furnished rooms, streets, a park and surrounding generated terrain. The generator embeds the arcade window in the save. No external model files are required.

### Reproduce

Use a fresh output directory per process and a display that can accommodate a 1920×1080 framebuffer. Keep the window in the foreground throughout the run. A skipped render, such as when minimizing produces a zero-sized framebuffer, invalidates the replay. The benchmark creates an isolated home, writes `district.dat` in that directory and opens it with Main. To play a fresh copy with normal controls, add `-Dinteractive=true` before `-cp`. For a separate F10 clip use `-Drecord=true` and omit interactive mode. Exclude recordings from timing comparisons.

```sh
mvn -pl distribution -am -Dtest=DenseDistrictTest,BrickSessionTest -Dsurefire.failIfNoSpecifiedTests=false test
mvn -DskipTests package
JAR=target/voxel-one-1.0-SNAPSHOT-client.jar
REV=$(git rev-parse HEAD)
for api in modern gl33; do
  for run in 1 2 3; do
    tag=target/district-$api-$run
    java -Xmx5g -Drevision="$REV" -Dvoxel.gl33="$([ "$api" = gl33 ] && echo true || echo false)" \
      -cp "$JAR" deploy/DenseCityReplay.java "$tag" >"$tag.txt" || exit 1
  done
done
```

The 3.3 option requests a 3.3 core context. Check the actual GL version in the log. On Mesa, prefix the 3.3 command with `MESA_GL_VERSION_OVERRIDE=3.3 MESA_GLSL_VERSION_OVERRIDE=330` to cap the version. Keep the summaries and raw `frames.csv` and `edits.csv`. Repeat on another GPU vendor and record the GPU model, dedicated VRAM, CPU, RAM, driver and OS. The default is 120 seconds warm per run, Low, 64 detail, 512 horizon, AA, shadows, automatic exposure and vsync disabled. Check effective settings in stdout. Shorter diagnostics such as `-Dseconds=60` run three actions instead of five.

### Frame-indexed comparisons

For paired runs, build both client jars and use **the same replay source** with each. Set `REV` to the revision that produced `JAR`, choose a fresh output directory per run, and retain stdout and the exit status. For example, with the variables above, run the standalone scheduling checks and then a short diagnostic.

```sh
classes=$(mktemp -d)
javac -cp "$JAR" -d "$classes" deploy/DenseCityReplay{,Test}.java
java -cp "$classes:$JAR" DenseCityReplayTest
java -Xmx5g -Drevision="$REV" -Dframes=100 -Dactions=3 \
  -cp "$classes:$JAR" DenseCityReplay "target/fixed-$REV"
java -Xmx5g -Drevision="$REV" -Dframes=100 -Dactions=3 -Dreference=true \
  -cp "$classes:$JAR" DenseCityReplay "target/reference-$REV"
```

Omit `seconds`, recording and interactive play for fixed runs. Use decimal integers without leading zeros. The route must visit all 11 segments (34 to 1,000,000 frames). Choose an odd action count from 3 through 30% of the frame count, default 5. With N frames and A actions, zero-based warm index i uses camera time i/N. Action a starts at floor(3Na/(10A)). A pending edit at the next scheduled action fails the run. The last must be visible before the camera leaves segment 0 at 34%. Choose enough frames for asynchronous uploads on both systems. The next callback samples the last interval, giving exactly N one-based warm CSV rows. Edit indices and PNG names use i, equal to warm row `frame` minus one.

Reference mode saves the last back buffer of each segment before swap as `reference-<segment>-<i>.png`. Full readback and PNG encoding invalidate timings. Both reference and F10 runs report `timing_valid=false`. Even timed runs include the synchronous one-pixel visibility check during pending edits. Accept only successful runs. Check `run.properties` for the input digest, fixed occupancy, host and driver details, effective graphics settings, mode and separate cold costs. Match route poses and actual render dimensions across runs. Cold frame counts, worker completion, animation and GPU query availability can vary.

Compute nearest-rank frame percentiles from warm `wall_ns`. GPU columns expose existing delayed queries in milliseconds, without waiting. Frame and atmosphere sample counts include cold results. The frame, atmosphere and atmosphere table averages are exponentially smoothed. Last values for shadows, probes, terrain, water, post, atmosphere and its table can repeat stale results. Unavailable values appear as `NaN`. These counters cannot assign a GPU cost to an individual camera pose. Never add overlapping stage times.

### Opaque detail shader experiment

Add `-Dvoxel.opaqueDetail=true` to the fixed replay commands to test whether removing the water discard lets a driver reject hidden fragments earlier. The default remains off. No early-test layout is forced. The main camera pass visits the same chunks and pages in the same order. A separate program uses the same vertex shader, scene bindings and fragment shading for clean, nonempty, full-detail meshes with ordinary opaque surfaces on every page. Missing surface attributes, any water face (including vertical sides), glass, ice, LEDs, coarse replacements and dirty meshes stay on the original shader. Brick traversal, available visibility assistance and active GPU-driven draws disable the variant.

Compare paired runs on the same driver with the flag off and on. Keep all other settings fixed. Check the requested flag in `run.properties` and actual submissions in `opaque_detail_chunks` and `opaque_detail_quads`. They are subsets of visible chunks and submitted detail quads, respectively. Zeroes indicate that the variant drew nothing. Compare full warm frame percentiles and visual references. Extra shader setup and program changes can outweigh any fragment savings.

Run `mvn -pl voxel-core -Dtest=OpaqueDetailTest test` for the page eligibility checks. With the current client jar, run `java -cp "$JAR" deploy/OpaqueDetailSmoke.java` and repeat with `-Dvoxel.gl33=true`. The smoke test enables the experiment internally and compares every HDR colour and depth sample before post-processing. It exercises coplanar surfaces under both LESS and LEQUAL, a nearer vertical water face in a mixed mesh, and dirty geometry retained during replacement. Its synchronous reads are for correctness only.

### Sky after terrain

The main view can draw the sky after distant and detailed terrain, before scenery, models, blending or water. A strict LESS test with depth writes means that only untouched samples still have the clear depth of 1. The sky uses EQUAL at depth 1 without depth writes. The shader, atmosphere tables, camera jitter, cloud animation and resolution stay unchanged. This can save cloud shading behind buildings. Open skies leave little work to skip.

The default uses this order with clouds enabled on compatible single-sample targets. Low with clouds off and callers of the original `begin` keep the sky first. Nonstandard depth state, blending, scissoring, stencil, polygon offset, clipping and experimental brick, visibility or GPU-driven passes also keep the sky first. Use `-Dvoxel.lateSky=false` to disable the optimization or `-Dvoxel.lateSky=true` to try it even with clouds off. Both respect the compatibility checks.

FT-011 tested deferring clear skies by default when the main view qualified for the detail depth pass. Across three matched 1920×1080 pairs on Mesa llvmpipe GL 4.5, median warm wall-frame p95 rose from 650.2 ms on `9c6e255e` to 655.8 ms on `4c59df87`. Pair results varied in direction. We rejected the default change because it showed no repeatable improvement on this software renderer.

To reproduce the trial, build both revisions and set `JAR` and `REV` for each as above. Run this command in alternating order for three pairs, with a fresh output path per process and the same replay source. Leave the sky override unset.

```sh
out=$(mktemp -d)
java -Xmx5g -Drevision="$REV" -Dwidth=1920 -Dheight=1080 -Dframes=100 -Dactions=3 \
  -Dclouds=false -cp "$JAR" deploy/DenseCityReplay.java "$out/district" >"$out/report.txt"
```

For a single-client diagnostic, set `-Dclouds=false` on both fixed replay commands and vary only `-Dvoxel.lateSky=false` versus `true` on the same client. Use fresh output paths. Compare `graphics.CLOUDS` and `late_sky_override` in `run.properties`, actual `late_sky` in the frame CSV, and warm wall percentiles. On this client both main-view terrain timers end after detail, excluding scenery, models and sky. Earlier clients measured through the start of water. Avoid comparing those terrain intervals across versions. Atmosphere timing covers the table update and actual sky draw, excluding intervening geometry and sky uniform setup.

Run `java -cp "$JAR" deploy/LateSkySmoke.java` and repeat with `-Dvoxel.gl33=true` on a capped 3.3 context. This compares HDR colour and depth using the same sky uniforms for both orders, including cloud time. It covers perspective and jittered orthographic views, brick silhouettes, vertical water discard, far-depth ties, subsequent blending, restored state and eager fallback. Synchronous readbacks are for correctness only.

On both GL versions run `java -cp "$JAR" deploy/DetailDepthSmoke.java` with defaults and separately with each sky override. Repeat each case with `-Dvoxel.detailDepth=false` and separately with `-Dvoxel.opaqueDetail=true`. The test compares the original sky-first, unseeded frame against `worldTerrain` and `completeSky` with identical prepared uniforms. It checks the chosen order, jitter, open pixels, near and distant silhouettes, LOD tint, water holes, clear-depth ties and blending across both cloud settings and projections. The printed pixel counts classify samples from the reference depth before and after near terrain.

### Empty cloud samples

The main sky program still visits all 16 primary points. When the computed attenuation equals one exactly, the scattering weight is zero and transmittance stays unchanged. That point skips its four light samples and local atmosphere evaluation. Light samples outside the layer have zero vertical shape and skip the three noise octaves. All nonzero samples retain the original order and arithmetic. The sky and transmittance tables use linear filtering at level zero. The optimized program specifies that level explicitly for lookups inside divergent control flow.

Set `-Dvoxel.skipEmptyClouds=false` to compile the original program. For a paired district replay use `-Dclouds=true` on both clients. Compare warm wall-frame percentiles and check the views for visible clouds. A view facing the ground or covered by buildings may do little cloud work, especially with deferred sky.

Run these checks with the built client on modern GL and on Mesa capped at 3.3.

```sh
java -cp "$JAR" deploy/CloudSmoke.java
MESA_GL_VERSION_OVERRIDE=3.3 MESA_GLSL_VERSION_OVERRIDE=330 \
  java -Dvoxel.gl33=true -cp "$JAR" deploy/CloudSmoke.java
```

Repeat with `-Dstress=true` before `-cp` for six additional times at 131×79. The test compares both programs on the same RGBA16F and D24 target with identical tables, camera jitter, sun direction and cloud time. It exercises perspective and upward orthographic views, both sky orders, a foreground silhouette, cameras below, inside and above the layer, two sun angles, and two times at each coverage. An additional diagnostic shader counts samples on unobstructed views. `lightingSkipped` measures primary points with unit attenuation. `fbmSkipped` compares actual noise evaluations with five per primary point in the original program. These are sample counts, independent of how the GPU schedules neighbouring pixels. The diagnostic shader and synchronous reads are excluded from gameplay timings.

In the 97×65 test on Mesa llvmpipe GL 4.5, each coverage level exercised 90,792 marching rays and 1,452,672 primary samples. At 45% coverage, 73.59% of lighting evaluations and 65.07% of noise evaluations were skipped. At full coverage every primary point required lighting, but 26.56% of noise evaluations were still outside the layer. At zero coverage the shader skipped all lighting and 80% of noise evaluations.

### Post-processing with inactive screen effects

The default renderer uses the full effects shader and skips compilation of the optional shader. With `-Dvoxel.simplePost=true`, the renderer can write filtered HDR colour and scene depth into history without reconstructing positions, estimating normals or gathering a neighbourhood for temporal clamping. This applies only when screen-space occlusion, contact shadows, reflections and indirect lighting are off, no decal is active, and no volume or temporal history blend is due. Atmosphere already composed in the scene needs no extra volume pass. TAA can use this path on a reset frame. The next frame with valid history uses the full shader. Upscaling, jitter, history rotation, bloom, automatic exposure, the colour lookup table and tone mapping still run as configured.

Compare fixed Low runs using the same jar with `-Dvoxel.simplePost=false` and `-Dvoxel.simplePost=true`. Check `simple_post_override` in the run metadata and the actual per-frame `simple_post` column. Use warm wall percentiles for overall performance. The delayed `post_last_ms` query includes scene resolve and other work.

```sh
mvn -pl voxel-core -Dtest=SimplePostTest test
classes=$(mktemp -d)
javac -cp "$JAR" -d "$classes" deploy/SimplePostSmoke.java
java -cp "$classes:$JAR" dev.jayms.render.SimplePostSmoke
MESA_GL_VERSION_OVERRIDE=3.3 MESA_GLSL_VERSION_OVERRIDE=330 \
  java -Dvoxel.gl33=true -cp "$classes:$JAR" dev.jayms.render.SimplePostSmoke
```

The smoke test checks that the default skips compilation, enables the optional shader on a second instance and compares both history attachments and the final framebuffer in one context. It fixes the exposure update interval at 1/60 second for parity. The separate 640×360 measurement runs only the post pipeline with a fixed synthetic input, effects off and no readbacks inside the timed batches. It warms four batches per path, then alternates AB and BA for 16 pairs. Each observation measures wall time for four frames divided by four, synchronizing at batch boundaries. These figures describe throughput on the tested driver. Use `-DskipTiming=true` for correctness alone.

### Compare revisions

Use the same current `deploy/DenseCityReplay.java` against both client jars. Give each jar its own Git revision and directory per run. Keep the host, JVM, driver, flags, effective graphics, dimensions, frame count and action count fixed across all runs including the two reference captures. Alternate the order of the two builds between pairs. Compare each graphics configuration separately. A successful replay writes `report.properties` only after checking functional coverage and the reloaded save. Earlier results without that marker need fresh runs.

With Python 3 and Pillow installed, run the comparison and its standalone tests from the repository root.

```sh
python3 deploy/test_compare_dense_city.py
python3 deploy/compare_dense_city.py \
  --pair target/base-1 target/head-1 \
  --pair target/base-2 target/head-2 \
  --pair target/base-3 target/head-3 \
  --references target/base-reference target/head-reference \
  --out target/comparison.json
```

The tool checks the recorded host and settings, canonical V3 fixture and final save hashes, frame and edit sequences, route poses, render dimensions, detail coverage and all eleven reference PNGs. The run UUID prevents reuse of a copied trial. Keep raw evidence and label each revision accurately. The metadata cannot authenticate the machine or build. Reference runs contribute no timings.

Each pair reports nearest-rank warm p50, p95 and p99, edit visibility p95, and startup through warm readiness. Positive changes mean slower. The summary gives the median and range across runs on each side and across paired percentage changes. At least three pairs must all move beyond 5% in the same direction for a metric to count as a repeatable gain or regression. This screening rule is not a confidence interval. Check individual slowdowns and retain noisy or failed attempts in the evidence. Pass medians are descriptive only because GPU queries can be delayed or stale.

Exit code 2 means invalid input or output failure. Code 1 means at least one repeatable timing regression. Code 0 means no such regression was found, including when there are too few pairs. **Review quality separately.** Differences in provisional terrain roots, active chunks, logical octree nodes, other work counters or pixels produce `review_required` even with exit code 0. The image counts include the entire frame and report any RGB change and changes above eight levels in any channel. Compare with repeat captures of the same build and inspect changes in geometry, lighting and the HUD. Use controlled same-frame GL tests to investigate asynchronous differences before accepting a speedup.

### Counting and checks

The fixed census covers X −48…63, Y −32…127, Z −32…79 in block coordinates. Summing the octree occupancy once per loaded chunk key gives a spatial count in 1/16 units. For each of 608 model placements, substitute the window's 1,482 occupied cells for its 4,096-cell placeholder. Of 8,220,835,840 slots in 490 chunks, **3,007,365,056 are occupied**. Authored non-air overrides account for 117,247,936 and the remaining generated terrain accounts for 2,890,117,120. The authored regions in this fixture are disjoint. The 29,224 overrides include 83 distinct non-air codes. This census is independent of the packed slab benchmark.

The fixed census walks distinct reachable octree nodes by identity, including one copy of the model. The estimate assumes 24 bytes per node plus 48 per branch child array with compressed references. It excludes handles, histories and caches. Active CSV counts cover the entire changing loaded set, including the fixed region where present. Never add those populations. Logical nodes exclude model definitions. Installed and submitted detail geometry, whole-scene Mesh draws and triangles, and distant cut statistics measure different work. Submission does not count individual visible cells.

Cold time starts at replay class initialization, includes district creation, loading, 9×9 column preload and at least 16 settling frames, and excludes Java source compilation. Warm intervals run between frame callbacks across update, rendering, swap and instrumentation. The time-based flying player enters and turns in a lobby, exits and circles the roofs. All eleven route segments must occur. There are 4,097 player collision samples and 128 downward ray and single mesh surface checks straddling the road seam at X=16. Missing area is the distant cut coverage metric. These checks cover specific test seams and hits.

The opening stop alternates a local blue LED edit and undo, ending blue. Visibility runs from before the history and world mutation through the first clean detailed replacement showing the expected dominant colour at a framebuffer pixel beside the crosshair. Synchronous readback can stall rendering. This measures rendered output before presentation. The replay also checks picking distance, face and block, material and the cold reloaded seed, generator, models and canonical edit digest against the expected final fixture. A separate TLS test compares all overrides and model fingerprint across reconnect and server restart after trusted blue, red and blue deltas.

### Observed limits

An initial 60-second 1080p development run on Mesa llvmpipe GL 4.5 took 21.57 s to warm. Across 51 warm frames p50/p95/p99 were 1,160/1,697/2,977 ms and three edit observations gave p95 3,746 ms. All route segments ran with zero detected wrong hits or missing frames and the save reloaded. This preliminary software run missed the timing targets.

Functional completion is separate from hardware qualification. Compare nearest-rank warm p95 ≤16.7 ms, p99 <33.3 ms and local edit p95 <100 ms per run. Heap, JVM buffer pools, render targets and mesh plus brick buffers are frame samples. Mesh allocation high water includes staged overlap, distant CPU charges include reservations, and Linux VmHWM covers the entire process. These overlapping measures cannot be summed and can miss temporary copies or driver storage. Require independent peak allocation evidence including transients against 3 GiB GPU and 6 GiB CPU voxel budgets, zero errors and the full repeated runs on 8 GiB discrete GPUs with 16 GiB system RAM. Hardware qualification remains open.

### Main-view detail depth

Compatible main views seed depth before distant terrain by default. Use `-Dvoxel.detailDepth=false` to disable this pass. Only installed detail pages selected by the main view's column mask, frustum and visibility checks participate. A dirty chunk keeps drawing its installed geometry until replacement. The same shader discards water before its unlit return. Colour writes are disabled and a positive four-unit polygon offset moves depth away on the single-sample D24 target. The original distant and detail draws still use strict LESS in their original order, so earlier equal-depth surfaces win and clear-depth ties fail. Scenery is submitted once.

MSAA, nonstandard depth or colour masks, blending, scissor, stencil, polygon offset, clipping, experimental brick, visibility or GPU draws and the separate opaque detail shader bypass this pass. Ordinary `begin` callers keep their original behaviour.

Run `java -cp "$JAR" deploy/DetailDepthSmoke.java` on modern GL and with `-Dvoxel.gl33=true` on a capped 3.3 context. Repeat separately with `-Dvoxel.detailDepth=false` and `-Dvoxel.opaqueDetail=true` to check the opt-out and fallback. This synchronous test compares HDR and depth within each prepared frame. Use the fixed district replay for timing with only the depth flag changed. In `frames.csv`, compare `depth_requested` with actual `depth_pages` and `depth_quads`. Mesh draws and triangles include the extra submissions. The regular detail counters still measure the colour pass. Check warm wall times as well as the terrain timer, since an extra geometry pass can cost more than the saved shading.

### Clustered point-light visibility

The voxel shader skips a point-light shadow ray and its colour fetch when the original attenuation or clamped surface cosine is exactly zero. Lights on the radius boundary, behind the surface or tangent to it cannot add light. The shader keeps every positive contribution, including grazing angles and the inside fringe of the radius, in the original cluster order. It uses the same surface normal, light direction and shadow traversal. Sun shadows, fractional visibility, haze and extinction are unchanged.

Use `-Dvoxel.skipZeroLight=false` at startup to compile the full traversal path. Compare the fixed district replay with the same client, changing only this option. Run `java -cp "$JAR" deploy/LightingParitySmoke.java` and repeat with `-Dvoxel.gl33=true` on a capped 3.3 context. This test compares HDR colour and depth on one prepared lighting volume and checks blocked and unblocked light, the radius and grazing boundaries, a fractional blocker, open terrain and sun shadows. The synchronous reads are for correctness only.

### Edit latency under mesh backlog

For a fixed 100-frame district run with three actions, add `-Dbacklog=true` to both clients and both reference captures. Use this revision's `deploy/DenseCityReplay.java` with each client jar. Keep ordinary and backlog runs in separate comparisons. Before starting each edit timer the replay marks six distinct installed meshes for replacement. These surrounding chunks exclude the sign and its face neighbours. The workload exercises the normal worker, queue and upload limits without adding geometry or changing the edit schedule. The frame clock includes the setup.

`report.properties` records the peak scheduler waiting and queued counts while replacements were pending, the number replaced and the zero-based warm frame of the last replacement. The replay requires all 18 meshes to remain resident and receive fresh detail before the route ends. This is a controlled mesh backlog alongside normal streaming. It does not simulate a slow network or disk.

A fractional chunk now reuses its immutable views of loaded neighbours. Only unloaded legacy faces need incremental border capture. Block edits invalidate neighbouring meshes only across a touched face, including at negative coordinates. Attaching and unloading a chunk still invalidate every face. Revision checks, queue priorities, worker count and upload budgets are unchanged.

### Active point-light shadow traversal

The default scalar loop uses the base radiance texture's alpha to identify blockers. The distance-texture experiment remains opt-in because preliminary software-rendering trials did not establish a consistent frame-time gain. Use `-Dvoxel.shadowSign=true` to try the distance texture instead. The transport bake derives both textures from the same solid cells. A solid cell has negative distance, an empty one positive. The nearest opposite cell takes at least one face step, so the magnitude stays at least `1/sqrt(3) - 0.5` before half-float conversion, including the search cap for completely empty or solid grids. The shader reads the exact level-zero texel. It never interpolates the distance or changes the step size.

Both paths visit the same cells with the same emitter exclusion, boundary checks, tie tolerance and 64-step limit. The independent `voxel.skipZeroLight` setting still controls whether a ray is necessary. The earlier vector stepping experiment passed visual checks but increased median frame p95 in paired Mesa software runs at both 360p and 1080p, so it was removed.

Run `java -cp "$JAR" deploy/RenderingLedShadowSmoke.java /tmp/led-check.txt` from the project root. Each pixel in a row of 64 records the cell at one iteration and the final visibility. The test compares both paths for fixed and moving lights, blockers, grazing angles, ties and volume exits. `deploy/LightingParitySmoke.java` compares the full shading paths on the same HDR target. Repeat both on capped GL 3.3 and modern GL. Use separate district runs for timing because the tests use synchronous readbacks.

### Aerial and surface lighting lookups

The voxel shader reads the irradiance texel first. Ordinary cells already store the full result there, with sky visibility encoded in alpha values 128 through 255. A refined cell now has zero alpha in that texel. Its visibility and colour still come from the exact fine tree, including when the tree collapses to a single packed leaf. Only refined cells need a second lookup for the root. This reuses the existing texture and upload layout.

Beyond the volume, the same shader uses constant integer arithmetic to locate sky words when the bound atlas has 96 columns and 128 rows per layer. Given a nonnegative index including any prefix, divide by 96 to find the row. Its low seven bits select the row within the layer and the remaining bits select the layer. Other atlas sizes use the original layout calculation. The sky directory, sparse search and visibility tests are unchanged.

Both changes apply to the surface and all eight aerial samples. Positions, extinction, shadows, multiple scattering and the atmosphere shell are unchanged. Use `-Dvoxel.coarseLight=false` to compile the original root-first lookup and dynamic atlas addressing for comparison.

Run `java -cp "$JAR" deploy/LightingParitySmoke.java` for same-frame HDR and depth checks. For a direct comparison of both lookups with CPU lighting across the atlas, buffer prefix and uniform paths, compile `javac -cp "$JAR" -d target/ft-tests deploy/StreamingUploadSmoke.java` and run `java -cp "target/ft-tests:$JAR" dev.jayms.render.StreamingUploadSmoke /tmp/lighting-check`. Repeat on modern GL and capped GL 3.3. Time the district replay separately from these synchronous checks.

### FT-013 · Single-projection material trial

The renderer keeps the original three-projection material shader. Trial `904b00c2` sampled just one projection for generated faces whose normals have exactly one nonzero component. Both signs of X selected ZY, Y selected XZ and Z selected XY. Constant normals across each quad kept implicit derivatives valid. Explicit texture gradients had changed mipmapped pixels in an earlier test.

The single-projection trial increased median p95 on Mesa 25.0.7 llvmpipe, OpenGL 4.5, Linux, four reported CPUs. Values below are medians of per-run p95s in milliseconds. Each run included 100 warm frames and three edits, so each run's edit p95 was its slowest edit.

| Measure | Pairs | Original `aa3a30c3` | Trial `904b00c2` |
| --- | ---: | ---: | ---: |
| Frame time at 1920×1080 | 3 | 684.8 | 697.5 |
| Frame time at 640×360 | 6 | 142.9 | 154.3 |
| Edit to visible result at 640×360 | 6 | 243.1 | 302.5 |

Build the two revisions separately and use the frame-indexed district commands above with `-Dframes=100 -Dactions=3`. Set `-Dwidth=1920 -Dheight=1080` or `-Dwidth=640 -Dheight=360` on both clients. Alternate run order and use fresh output directories. The trial enabled its shader by default. The production code after the trial matches `aa3a30c3` and has no runtime switch.

Separate same-state replay checks found identical raw HDR and depth. One pixel on frame 93 had invalid RGB values with either shader. Those three channels also appeared with the trial disabled.

Run `java -cp "$JAR" deploy/AxisMaterialSmoke.java` on modern GL and repeat with `-Dvoxel.gl33=true` on a capped GL 3.3 context. This standalone test injects the trial into an in-memory copy of the shader and checks the selected branch. It compares HDR and depth before post-processing across six signed axes, rotated and near-axis controls, negative coordinates, two layers, varying scale, both filters, mipmaps and anisotropy. Keep its synchronous readbacks separate from timings.

### FT-014 · Finite Fresnel terms

A dot product of two normalized vectors reached the next representable float above one on district frame 93. Subtracting that value from one gave GLSL `pow` a negative base and invalidated all three HDR colour channels at one pixel. The voxel shader now clamps both Schlick cosines to [0, 1] before computing the fifth power.

Run `java -cp "$JAR" deploy/LightingParitySmoke.java` on modern GL and repeat with `-Dvoxel.gl33=true` on capped GL 3.3. The probe runs both production Fresnel expressions on negative, grazing and intermediate inputs, plus one and the adjacent floats on either side. The scene checks compare HDR and depth across fractional geometry, shadows, fog and LED lighting.

#### Performance trials

Neither trial gave a reliable frame-time improvement, so the renderer retains only the Fresnel repair. Trial `54f39772` skipped direct sunlight calculations when a visibility factor or lighting cosine was exactly zero. Trial `c75fed22` replaced that experiment with a single directory fetch for dense sky rows that fit in one word. The table shows median warm-frame p95 in milliseconds on Mesa 25.0.7 llvmpipe, GL 4.5.

| Experiment | Route | Resolution | Pairs | Baseline | Trial |
| --- | --- | --- | ---: | ---: | ---: |
| Direct sunlight | District | 640×360 | 6 | 159.3 | 176.7 |
| Direct sunlight | District | 1920×1080 | 3 | 608.6 | 712.4 |
| Packed sky rows | District | 640×360 | 6 | 146.5 | 146.3 |
| Packed sky rows | District | 1920×1080 | 3 | 597.4 | 572.4 |
| Packed sky rows | Independent district comparison | 1920×1080 | 3 | 551.2 | 564.8 |
| Packed sky rows | High flyover | 1920×1080 | 3 | 612.2 | 593.6 |

Build the named trial revisions with their defaults. Use `101f6549` as the baseline except for the independent comparison, which used `aa3a30c3`. Alternate the order of paired runs with the frame-indexed district replay above, `-Dframes=100 -Dactions=3` and matching `-Dwidth` and `-Dheight`. For the flyover, modify both copies of `DenseCityReplay.camera` immediately after the call to `DenseDistrict.camera(time)` to raise the view by up to 64 blocks and angle it toward the ground.

```java
float lift = Math.max(0f, Math.min(1f, Math.min((time-.62f)/.13f, (1f-time)/.03f)));
if (lift > 0) point = new View(new org.joml.Vector3f(point.position()).add(0,64*lift,0),
        point.yaw(), point.pitch()+(-65-point.pitch())*lift, point.segment());
```

### GPU pass diagnostics on a physical host (#425)

Use a local display with a documented physical adapter and driver. Record the
adapter, driver package, OS, power policy, display configuration and any overrides
alongside the output. Check the active device with the vendor's monitoring tool
during the replay. Close unrelated GPU applications. Use JDK 21, Python 3 with
Pillow and a clean build. From the project root run the following for each fresh
directory. Keep a separate directory for every repetition and driver.

```sh
mvn -DskipTests clean package
JAR=target/voxel-one-1.0-SNAPSHOT-client.jar
REV=$(git rev-parse HEAD)
out="target/profile-$REV-1"
java -Xmx5g -Drevision="$REV" -DgpuProfile=true -Dwidth=1920 -Dheight=1080 \
  -Dframes=100 -Dactions=3 -Dclouds=false -cp "$JAR" deploy/DenseCityReplay.java "$out" &&
python3 deploy/profile_dense_city.py "$out" >"$out/gpu-summary.json"
```

Repeat at least three times with identical settings. For the 3.3 fallback add
`-Dvoxel.gl33=true`. On Mesa also set `MESA_GL_VERSION_OVERRIDE=3.3` and
`MESA_GLSL_VERSION_OVERRIDE=330` for that process. Verify the reported GL
version and renderer. A requested context alone does not establish a version cap.
Preserve run.properties, report.properties, frames.csv, edits.csv, gpu.csv and
gpu-summary.json. The validator checks the V3 replay, edits and reload, source
run ID, unique frame and pass coverage, segment, delay bounds and intervals.
A failed validator or missing completion marker makes a run unusable. Confirm
the recorded resolution, settings, revision and driver against the intended run.
`hardware_candidate` is a heuristic. Treat unknown and virtual devices as
unverified and software drivers as functional tests. No result grants hardware
qualification. For wall times run the separate paired procedure without
`-DgpuProfile=true`. The comparator rejects diagnostic runs.

Join gpu.csv to frames.csv by phase and one-based frame within the run. Results
may arrive out of order. The capture uses eight independent pairs per pass.
A delay of one means the first boundary after submission, including the final
poll. An unavailable pair at shutdown is a tail. A full pool drops that pass.
An absent pass was skipped, for example disabled shadows or a skipped depth seed.
Unsupported counters allocate no trace queries. Equal, reversed, wrapped or
incomplete timestamp pairs are invalid. Dashes indicate missing values.
Coverage divides valid samples by attempted captures including drops, invalid
pairs and tails. Nearest-rank p50, p95 and p99 in ns include only valid pairs.
Inspect every count before using a distribution. Investigate missing mandatory
passes, partial coverage or delays and repeat with a longer route if necessary.
`complete_required_warm` covers sky, far, detail, models, water and post.
Check seed, probes and shadows separately when enabled.

SEED measures the depth pass, FAR the distant draw and DETAIL the detail pass
including scenery submission. MODELS includes scenery rendering through vehicle
glass. WATER includes the search and early exit even with optics off. POST
includes particles, resolve and temporal processing. SKY measures the sky draw.
SHADOWS and PROBES measure enabled update calls including cache checks. These
timestamps can include idle gaps. They omit other work such as UI and swap.
Avoid adding them to infer frame time or treating the older latest-value and
smoothed columns as source-frame samples.

### Direct single-sample scene experiment (#427)

Add `-Dvoxel.directScene=true` at launch to draw directly into the RGBA16F
and D24 textures used by post-processing. The default keeps the renderbuffers
and final blit. MSAA always uses renderbuffers. Optical water needs a frozen
copy of opaque colour and depth. Direct drawing allocates that copy on first
use and retains it until the scene surface is replaced or closed. Water without
optics binds neither input. Particles still blend into the scene before post.

Use the fixed route and paired comparison above. Change only the direct scene
flag for the candidate and its separate reference run. With a supporting jar,
report.properties includes `direct_requested`, actual `directFinishes`,
`finishBlits`, `waterBlits` and final `sceneBytes`. These counters cover cold
and warm frames together. Check their sum for finishes against the frame count.
Previous clients omit unavailable counters. Scene bytes charge 8 bytes for HDR
and 4 for depth per pixel per sample, including any retained snapshot. This
estimate excludes padding, driver allocations and resize transients. History
storage is estimated separately at the output dimensions. Use the diagnostic
GPU procedure separately to inspect WATER and POST intervals.

With a freshly built client jar, run the correctness checks on a local GL
display. The following example uses Mesa to enforce the 3.3 cap.

```sh
JAR=target/voxel-one-1.0-SNAPSHOT-client.jar
classes=target/direct-checks
mkdir -p "$classes"
javac -cp "$JAR" -d "$classes" deploy/DirectSceneSmoke.java deploy/RenderingSmoke.java
for api in 45 33; do (
  set -e
  if [ "$api" = 33 ]; then
    export MESA_GL_VERSION_OVERRIDE=3.3 MESA_GLSL_VERSION_OVERRIDE=330
    set -- -Dvoxel.gl33=true
  else
    set --
  fi
  java "$@" -cp "$classes:$JAR" dev.jayms.render.DirectSceneSmoke
  java "$@" -Dvoxel.directScene=true -cp "$classes:$JAR" RenderingSmoke "target/gallery-$api"
) || exit 1; done
```

DirectSceneSmoke compares both paths in one context with fractional HDR,
nonuniform depth, deterministic textured refraction and non-optical draws,
fixed-step production particles, scaled and native temporal history and final
screen pixels. It checks attachment identity, snapshot contents, storage,
MSAA fallback and deletion. RenderingSmoke exercises the production water
and reflection shaders, checks sampler and framebuffer bindings, toggles optics
and checks blit counts. It also exercises dynamic scale, rejected resize,
exposure and temporal processing. Both checks include synchronous reads and
are unsuitable for measuring gameplay frame times.

### Reusing detail selection within one submission (#429)

Use `-Dvoxel.sharedDetail=true` for the main view's depth and colour passes.
The default selects independently. Sharing requires the depth seed, its normal
single-sample state and shader guards, the main thread's submit-only scenery
callback and at most 8,192 loaded entries. The general `worldTerrain` callback
remains unrestricted. The stable call requires an unchanged world, mask,
frustum, visibility and page installation until it returns.

Each opted-in renderer owns two arrays of 8,192 references, one boolean array
of that length and a reusable model matrix. The arrays preserve map iteration
order and the original positions, including meshless scenery. Both passes read
live page lists. The renderer clears borrowed references on return or exception.
Nothing is reused across frames except storage. This avoids a second map scan,
some temporary column keys, repeated visibility tests and per-chunk colour
matrices. The remaining selection still constructs a column key per entry.

Run the paired and separate reference procedures above with the flag on the
candidate only. In report.properties, `shared_requested` records the flag and
`sharedFrames` counts completed shared submissions. `detailVisits` counts loaded
entries visited, `detailProbes` counts column mask lookups, and `savedVisits`
and `savedProbes` count the respective work avoided. For N loaded entries and
M installed meshes the original passes visit 2N entries and probe N+M columns.
Sharing visits and probes N. `seedDraws` and `colourDraws` count individual mesh
page submissions on the standard indexed path. Counts include settling frames.
Compare them with the frame-level quads, depth pages, bytes and total draws.
Older clients omit unavailable counters.

Run `mvn -pl voxel-core -Dtest=SharedDetailTest test` for ordering, boundaries,
replacement, removal, mask changes, exceptions and capacity. After building
the client, run both checks below. Repeat without the flag and with
`-Dvoxel.detailDepth=false` to exercise fallback.

```sh
JAR=target/voxel-one-1.0-SNAPSHOT-client.jar
java -Dvoxel.sharedDetail=true -cp "$JAR" deploy/DetailDepthSmoke.java
MESA_GL_VERSION_OVERRIDE=3.3 MESA_GLSL_VERSION_OVERRIDE=330 \
  java -Dvoxel.gl33=true -Dvoxel.sharedDetail=true -cp "$JAR" deploy/DetailDepthSmoke.java
```

The smoke test compares HDR and depth within each prepared frame, including
far-plane ties, water holes, blending and jitter. It checks callback order,
mesh replacement, meshless transforms, cleanup after a throwing callback and
oversized fallback. These readbacks are separate from performance trials.
