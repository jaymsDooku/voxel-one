# Sparse volume LOD

The distant mesh worker supplements the 16×16 heightfield at tile steps 1, 2, 4 and 8. Open F3 and look for **Bricks** to see how many 8³ bricks the selected tiles contain. **Nodes 1/2/4/8** counts occupied cubes in the cut by edge length, before faces merge. **Mixed splits** counts descents into nonuniform nodes. **Volume fallbacks** counts rejected groups or an aborted candidate search.

## Finding and sampling geometry

The worker reads ordered edits from the 32×32 spatial buckets before the structure pass reduces columns to runs. Each aligned 8×8 footprint owns a set of vertical layers. Floating structures only need their edited layers. An edit at or below ground can require every layer from the lowest affected brick to the surface. Flat surface paint alone uses the existing surface path.

At steps 1–4 the worker also checks the height halo for rises of at least six blocks. It probes up to 64 positions per tile, from six to sixteen blocks below the high surface and above the low side. Generated air under a solid lip seeds a volume. This bounded search can miss narrow openings and hidden caverns.

## Reducing the brick

An immutable brick summary covers 512 block samples and 73 parents. Each parent records its occupied child mask, exact number of occupied descendants and the most common material among them. Ties favour whichever reaches the final vote count first. Confidence is the winning fraction of occupied samples. The worker counts internal solid-to-air faces in six directions. Normal variation is one minus the largest direction's fraction of the total, or zero without internal faces.

A flood fill links two faces only when one six-connected air component reaches both. A component reaching at least two faces with solid walls on opposing sides marks a passage. This distinguishes a tunnel from air over a flat surface. Reducing directly from descendant samples prevents a vote among child winners from losing a majority or a pair of disconnected openings from joining.

A step selects a cut of this hierarchy. Uniform nodes collapse immediately. Mixed nodes descend to the tile step and continue if they contain a passage, confidence is below 75% or normal variation exceeds 25%. Authored edits, underground air, roofs over gaps and lines with multiple occupancy transitions also force refinement. Other mixed nodes keep the representative material when at least half the cube is solid. Smooth surfaces can therefore shift vertically. Generated terrain cells use their representative top material. Ordered fractional edits replay against the original cell and retain exact octants. The hierarchy is only used for distant rendering. Collision and picking still query the world directly.

## Reusing work after edits

One terrain worker keeps up to 512 summaries keyed by aligned XYZ origin and ground sampling mode. Changing the terrain or surface overlay clears the cache. Each summary can serve four step cuts. Across immutable edit snapshots the worker compares the final local overrides, including removals. It resamples changed positions and dependent roofs, rechecks affected scanlines and rebuilds only ancestors of changed materials or protection bits. A changed parent may examine all its descendant samples. Replaying a cancelled snapshot and returning to a later one uses the same comparison.

Greedy geometry uses world coordinates and six 64-bit neighbour occupancy masks per cut. A changed mask requires rebuilding that neighbour-facing brick's mesh, including when a footprint rolls back. The worker stores up to 512 geometry entries totalling at most 32,768 quads. These CPU caches do not change tile-level invalidation, candidate discovery, surface and forest assembly, or GPU uploads.

## Ownership and limits

The selected nodes fill an 8³ scratch grid. Each of six face directions merges adjacent exposed cells of one material into rectangles. Neighbour tests read selected bricks within the tile and full edits across tile seams. Water-bearing ground falls back to the surface path. Generated foliage stays with the forest pass. Ground replacements lower the heightfield and its skirts to the brick floor only after staging the faces. This leaves elevated-only groups on their original ground. Geometry enters the ordinary mesh before skirts and uses the existing material, caster, fade, visibility and memory accounting paths.

The worker scans at most 32,768 edit records for candidates and samples at most 48 bricks (24,576 leaves). Staged geometry is limited to 2,048 extra quads including fractional boxes. Overflow drops complete footprints and recomputes exposed faces before committing. Rejected groups and coarser tiles retain the prior surface and structure limits, so deep openings can disappear there.

Run `mvn -pl voxel-core -am test -Dtest=DistantVolumeTest -Dsurefire.failIfNoSpecifiedTests=false` for direct indexed face checks, including a shaft into the seeded V3 and V6 cave, a cliff exposure, a suspended arch, negative seams and both geometry limits.

## Measuring hierarchy error

Run `mvn -pl voxel-core -Dtest=HierarchyBenchmark test` from the repository root. See `voxel-core/target/density-hierarchy.csv` for one row per fixture, west/east step pair and edit phase. The V6 world uses seed 748291 and a flat overlay at grade 12. Each authored fixture spans two bricks at X = −8 through 7, Y = 32 through 39 and Z = 0 through 7. The shaft, arch, bridge, foliage and thin rail each run at four matching steps and six adjacent-step pairs in both directions combined. Each pair starts cold, carves one western block touching an eastern block at X = 0, then refills it.

Each row compares cold and incremental mesh arrays and ranges. The check expands indexed quads above the ground into unit faces, compares normals and material colours with exposed source faces, checks duplicates and the seam, then reconstructs occupancy from vertical crossings. Normal errors include missing or extra faces. Silhouette errors count changed rays across three orthographic views, including newly blocked rays. The unpinned column separately counts changed block values in cuts with authored protection disabled.

Across 150 rows, 153,600 block positions, 50,860 unit faces and 48,000 rays, all measured errors were zero. Each cold pair reduced 1,024 leaves and 146 parents. Each carve or refill reused the eastern summary, produced one new cut and rebuilt two meshes including the seam neighbour. Arch, bridge and foliage changed one leaf and three parents. Changes to protected spans raised this to eight leaves and seven parents for the shaft and 15 leaves and 11 parents for the rail. These fixture results cover authored block geometry through step 8. They do not measure screen-space shading, generated tree proxies, frame time or openings missed by candidate discovery.

## Measuring surface relief

Each coarse tile uses half the largest rise across a shared cell edge as an estimate of the height lost on a slope. The worker checks the 544 horizontal and vertical pairs touching the 16×16 interior of the existing 18×18 grid before volume replacements lower support floors. It takes the maximum with the V6 footprint residual or older terrain's corner probes and retains the shoreline guard. The projected estimate feeds both split decisions and sibling priority. The near mask, one-level adjustment, six-pass feedback limit and streaming budgets are unchanged.

Run `mvn -pl voxel-core -Dtest=AdaptiveTerrainTest,TerrainLodImageTest test`. The comparison isolates a single measured 64×64 tile in a fully ready plan, leaving other measurements unknown. Both plans use an 800-pixel viewport, a 12-pixel target, zero elevation and a camera 256 blocks west of the tile's minimum X at its minimum Z. Perspective projection Y 1.536 and orthographic projection Y 0.006 both give 2.4 pixels per block at the tile. Both projections produced the following results for V6 seed 748291.

| Patch origin (X, Z) | Selected tiles before → after | Mean absolute height error in blocks before → after |
| --- | ---: | ---: |
| Flat overlay (128, −256) | 1 → 1 | 0 → 0 |
| Smooth (128, −256) | 1 → 1 | 0.196 → 0.196 |
| Alternating eight-block strips at grade 48 and natural ground (128, −256) | 1 → 4 | 0.089 → 0.048 |
| Slope (−64, −384) | 1 → 4 | 1.098 → 0.616 |
| Rough (−128, −512) | 4 → 4 | 1.148 → 1.148 |

The test reconstructs the previous footprint and shoreline estimate and compares selected mesh tops at 4,096 block centres with fixed step-one surface samples. One tile uses step four and four siblings use step two. This top-down metric omits oblique visibility, shading and frame cost. An aligned cliff can already be exact and still trigger refinement. In the strip fixture the improvement comes from the natural ground between plateaus. Features missed by every sample can still disappear.
