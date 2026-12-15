# Terrain V6 · Quarter-block scenery

V6 is an opt-in generator. New worlds still default to V3. Existing saves keep their stored generator and snapshot, even when the command requests a different one. Use matching client and server builds. The dedicated server accepts the same terrain flags.

## Visit the winter ridge

From a folder containing the packaged client, run each command separately with a fresh world name.

```sh
java -jar voxel-one-1.0-SNAPSHOT-client.jar --offline --game sandbox --world ridge-control.dat --seed 748291 --terrain-version 5 --alpine-year 8 --alpine-season winter
java -jar voxel-one-1.0-SNAPSHOT-client.jar --offline --game sandbox --world ridge-detail.dat --seed 748291 --terrain-version 6 --alpine-year 8 --alpine-season winter
```

Fly to X 56, Z −480. The ground block is Y 200, so its top plane is 201. In V6 the ice reaches 208.5, the firn reaches 211.5 and the snow reaches 213.75. The block at 208 contains two materials. Cutting a half-size cube out of the lower layer yields an ice piece. The upper half remains firn. The [V5 guide](alpine-evolution.md) explains the seasonal inputs.

## Follow one column through the engine

1. **Simulate the mountain.** V6 uses the erosion, water, vegetation and seasonal mass fields. The final surface pass leaves the drainage simulation alone.
2. **Convert mass to height.** Divide ice, firn and snow by 0.92, 0.60 and 0.25 respectively. Round each cumulative boundary to the nearest quarter, clip at the world ceiling and skip empty intervals. A quarter occupies four of the engine's sixteen editing units.
3. **Choose the shape.** A uniform cell needs one material. A snow cap needs a vertical stack. Selected exposed rock, scree, banks and cliff walls use sixteen stacks arranged on a 4 × 4 lattice. The generator samples world-space relief and finer noise, keeps a core under cliff lips and seals wet edges. It excludes settlement pads, flowing channels and snow-covered ground from rock carving.
4. **Query the same shape.** `Terrain.surfaceHeight` reports the highest occupied block of terrain or water. `surfaceUnits` reports the top plane in sixteenths. For a particular subcolumn pass local X and Z in 0–15. Use `Terrain.cell` to resolve cavities or material boundaries. A mixed cell's `PARTIAL` marker cannot be placed as a material.
5. **Stream and edit.** Chunk generation and server-side `WorldVoxels` start from the same shape. The sparse octree retains finer player edits. Generated detail stays implicit in the save. Edits replay over the seed and snapshot. A rejected prediction restores the authoritative cell, including all its materials.

## Change the amount of scenery

Open **Graphics → World → Scenery density (V6)**. Sparse, Normal and Dense select nested subsets of the same stable anchors. The terrain, pine crowns, hit targets and saved edits are shared across settings. Grass, small tufts, twigs, shrubs, gravel and loose stones are visual instances. They thin out beyond 24 blocks and disappear by 48. A harvested material or an edited surface takes priority over decorative instances.

For a summer comparison, use a fresh name and replace `winter` with `summer`. At year 8 the chunk starting at X 144, Y 32, Z −160 has 396 candidates over 186 horizontal cells. The chunk starting at X −224, Y 112, Z −672 has 26 over 14. These counts precede density filtering, occlusion and distance culling.

## See the transition at distance

Within the graphics detail range, a completed V6 column enters full detail within 32 blocks of its centre on both horizontal axes. It remains there through 40 blocks on the way out. Edited columns retain priority. A complete column stays visible while its replacement is unavailable. The terrain planner requests single-block surface tiles near the camera (within 96 blocks), then coarsens using fractional heights and sampled material coverage. Changing the view distance leaves the collision and edit model intact.

## Check the result

`TerrainDetailAuditTest` compares 59,584 positive winter depths at X −80…175 and Z −608…−353 to the unrounded mass model. Mean absolute error fell from 0.326 blocks in V5 to 0.062 in V6. Every V6 depth was within 0.125 blocks. Of 3,244 deposits V5 rounded to zero, 1,734 became visible. These figures describe this ridge sample.

The same suite regenerates both sides of X and Z boundaries in reverse order after clearing caches across 32 seeds. `V6NetworkTest` exercises two authenticated clients, a rejected prediction, a successful cut, a repeated cut, a server restart and reconnection.

## Reproduce the performance comparison

Run from the repository root with a JDK and the client package built. Keep the hardware, graphics preset and display identical across versions.

```sh
java -Xmx1g -cp target/voxel-one-1.0-SNAPSHOT-client.jar deploy/TerrainDetailBenchmark.java 5 6
python deploy/run_rendering_benchmark.py --streaming --route FLIGHT --terrain 5 --runs 3 --warmup 120 --frames 600
python deploy/run_rendering_benchmark.py --streaming --route FLIGHT --terrain 6 --runs 3 --warmup 120 --frames 600
```

The first command measures generation plus meshing for eight isolated chunks in two seasons, twice for warm-up and three times for measurement. Each cold visit clears terrain caches. A second visit regenerates the same chunk with warm caches. Allocations are thread allocations and mesh bytes count CPU vertex, surface and index arrays.

The flight replay uses seed 748291 and winter after eight years. It visits six sites twice per measured run, including a plank platform, with the same camera coordinates in both versions. Per-frame CSV and JSON reports land under `target/performance-replay/FLIGHT/v5` and `v6`. Compare p50 and p95 frame time, visible triangles, upload bytes, pending terrain and mesh jobs, age of the oldest job, and GPU timers. Measure the Java process working set separately from heap usage. For promotion to default, target at most +10% p95 frame time, +20% resident memory and +25% p95 chunk CPU time, with no sustained queue growth. Run on the target Windows GPU before drawing desktop performance conclusions.

To separate streaming from a stationary view, add `--site 0` to each replay and extend warm-up until the detailed mesh queue settles. Sites 0 through 5 hold the camera at the ridge, snow-covered summer meadow, woodland, drainage channel, coast and platform respectively. The recorder writes each site into its own subfolder.
