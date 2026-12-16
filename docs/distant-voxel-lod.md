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

Each coarse tile uses half the largest rise across a shared cell edge as an estimate of the height lost on a slope. The worker checks the 544 horizontal and vertical pairs touching the 16×16 interior of the existing 18×18 grid before volume replacements lower support floors. It takes the maximum with the V6 footprint residual or older terrain's corner probes and retains the shoreline guard. The projected estimate feeds both split decisions and sibling priority. The near mask, one-level adjustment and streaming budgets are unchanged.

When the initial cut exceeds cache admission, deferred siblings cannot finish loading. Once every admitted tile is resident, no admitted build remains and the queue is empty, the planner can use measured relief for one feedback pass under pressure. It still requires a changed split and a 250 ms delay. Holding that view cannot repeatedly rerank deferred families. Without deferrals the existing six-pass limit applies. A camera or settings replan starts a new feedback cycle. `AdaptiveTerrainTest` exercises both limits and verifies admission under a 64 MiB cache.

Run `mvn -pl voxel-core -Dtest=AdaptiveTerrainTest,TerrainLodImageTest test`. The comparison isolates a single measured 64×64 tile in a fully ready plan, leaving other measurements unknown. Both plans use an 800-pixel viewport, a 12-pixel target, zero elevation and a camera 256 blocks west of the tile's minimum X at its minimum Z. Perspective projection Y 1.536 and orthographic projection Y 0.006 both give 2.4 pixels per block at the tile. Both projections produced the following results for V6 seed 748291.

| Patch origin (X, Z) | Selected tiles before → after | Mean absolute height error in blocks before → after |
| --- | ---: | ---: |
| Flat overlay (128, −256) | 1 → 1 | 0 → 0 |
| Smooth (128, −256) | 1 → 1 | 0.196 → 0.196 |
| Alternating eight-block strips at grade 48 and natural ground (128, −256) | 1 → 4 | 0.089 → 0.048 |
| Slope (−64, −384) | 1 → 4 | 1.098 → 0.616 |
| Rough (−128, −512) | 4 → 4 | 1.148 → 1.148 |

The test reconstructs the previous footprint and shoreline estimate and compares selected mesh tops at 4,096 block centres with fixed step-one surface samples. One tile uses step four and four siblings use step two. This top-down metric omits oblique visibility, shading and frame cost. An aligned cliff can already be exact and still trigger refinement. In the strip fixture the improvement comes from the natural ground between plateaus. Features missed by every sample can still disappear.

## Forest silhouettes

The forest pass keeps the same world-aligned sample lattice and ground tint. At steps 8–64 each accepted site has a one-block-wide wooden support from the rendered ground to a crown ending at the seeded tree height above that ground. Broadleaf crowns occupy up to three vertical blocks and needles up to five, leaving at least one block of trunk. Width is limited to 80% of the step and to 100% of tree height for broadleaf or 65% for needles. Buildings use half this width for overlap checks. The four trunk sides and six crown faces enter the opaque caster range. The 12×12 probe bound allows at most 1,440 forest quads or 241,920 bytes per coarse tile within the existing 4 MiB worker result cap.

Run `mvn -pl voxel-core -Dtest=DistantForestTest test`. On V6 seed 748291 the birch at lattice (−16, −16) belongs to the tile containing world (−92, −95) at each step. The same probe ran on the original meshes at revision `40c2f1b6` and the updated meshes. Looking down −Z, it counts distinct quarter-block X rays through indexed front-facing foliage triangles within the tile. Open rays count the part of this birch's projected crown width clear below the crown, excluding the support. Each pair shows original → updated. Triangle and byte counts cover the entire indexed tile including skirts and optional surface attributes.

| Step | Tile foliage rays | Open rays under birch | Triangles | Mesh bytes |
| ---: | ---: | ---: | ---: | ---: |
| 4 | 160 → 160 | 12 → 12 | 2,118 → 2,118 | 228,744 → 228,744 |
| 8 | 328 → 293 | 0 → 22 | 2,544 → 2,784 | 213,696 → 233,856 |
| 16 | 280 → 135 | 0 → 24 | 3,602 → 3,666 | 302,568 → 307,944 |
| 32 | 0 → 64 | 0 → 24 | 1,644 → 1,704 | 138,096 → 143,136 |
| 64 | 0 → 139 | 0 → 24 | 1,652 → 1,832 | 138,768 → 153,888 |

The birch reaches seven blocks above the rendered surface at all five steps. Its old representation ended after step 16. Narrower crowns reduce coverage at steps 8 and 16. Tint still represents unsampled trees. The water overlay has zero trees at every tested step. Tile footprint grows with step, so compare paired results within each row. This projection measures geometry without terrain occlusion, perspective, motion or GPU timing.

## Alpine relief between tile levels

The V6 mesh worker now keeps the four existing quadrant heights from step 2 onward. At step 2 each probe represents one block, using the same fractional snow estimator as step 1. At steps 4 and 8, probes sample blocks centred half a block beyond the intended quadrant centres on both axes. The worker estimates that displacement from the diagonal height difference divided by the step. It recentres eligible grades and retains the existing high-point treatment on selected ridges. Upward excursions at step 4 and beyond still lose 1/16 of their rise to temper narrow spikes.

A shoulder can split into two bands along either axis. Where pairing probes loses too much height variation, a saddle or hollow gets four tops. Candidate priority uses absolute sample deviations from the old grade, discounted for the residual within each pair or the greater cost of a four-way split. The worker reserves up to 16 original skyline cells at steps 8–64. Additional top budgets are 32, 56, 48 and 24 quads per tile at steps 2, 4, 8 and 16–64 respectively. The worker uses no additional terrain queries. The 14×14 interior, wet, natural-material, volume, changed-grade and edit guards keep the outer halo and protected surfaces intact. Trees follow the resulting grade. Wall ownership and internal skirts compare matching subedges.

### Indexed height and memory check

Run `mvn -pl voxel-core -Dtest=AlpineRidgeTest,DistantForestTest test`. On V6 winter 632, seed 748291, each row compares `cf0c5d24` with the current worker. For each block centre in X 0…255 and Z −512…−257, the test takes the highest indexed upward-facing triangle and measures absolute height error against step 1. Triangles and bytes include whole tiles, skirts and scenery, even outside the crop.

| Step | Mean absolute error (blocks) | Triangles | Mesh bytes |
| ---: | ---: | ---: | ---: |
| 2 | 0.659 → 0.550 | 108,738 → 122,722 | 11,743,704 → 13,253,976 |
| 4 | 1.269 → 1.085 | 32,576 → 39,894 | 3,518,208 → 4,308,552 |
| 8 | 2.175 → 1.926 | 11,174 → 13,076 | 960,964 → 1,124,536 |
| 16 | 3.715 → 3.523 | 4,112 → 4,362 | 353,632 → 375,132 |
| 32 | 5.973 → 5.606 | 2,114 → 2,282 | 181,804 → 196,252 |
| 64 | 11.677 → 11.129 | 2,166 → 2,330 | 186,276 → 200,380 |

On the steeper 128×128 crop starting at (0, −512), height error dropped from 1.165 to 0.987 blocks at step 2, 2.336 to 1.962 at step 4 and 4.035 to 3.554 at step 8. The fractions of horizontally or vertically adjacent block centres at identical heights fell from 50.9%, 75.7% and 87.4% to 47.9%, 73.1% and 86.3%. Broad terraces remain, especially far away. Detail outside the probes cannot be recovered.

Combined mesh bytes across these six fixed cuts grew 14.84%, with the largest relative increase at step 4 (22.5%). This sum describes the fixture. Actual residency depends on the active cut, the unchanged cache and worker limits, and the available parent fallbacks. No global distance, pixel target, terrain generation or simulation settings changed.

### Earlier skyline comparison

The first V6 ridge pass reused the four quadrant probes already collected alongside the centre at steps 8–64. The worker considers the 14×14 interior, leaving a full ring of ordinary cells for independent halo sampling and mixed tile edges. It selects at most 16 dry cells with a grade of at least 96, a footprint residual of at least four blocks and a quadrant above the old grade. Score is the highest quadrant plus its rise above that grade. Each selected cell becomes four half-step tops, adding at most 48 top quads per tile. The lower samples keep their height. Each upward rise is reduced by 1/16 because the sample covers a whole quadrant. No additional terrain queries or tile requests are needed.

A wet probe, volume ownership, changed grade or overlapping 32-block edit bucket keeps the original cell. Trees use the new local grade and tint all four tops. Each half-edge has a single wall on the high side. Internal skirts stop at the lower of the two local grades. The ordinary outer skirt, caster partition, worker size limit and fallback path remain in use. V5 and earlier retain their existing surface path.

This historical comparison used V6 snapshot 632, winter year 8, seed 748291. The footprint X 0…255, Z −512…−257 includes the [winter ridge](terrain-v6.md) at (56, −480). Two horizontal orthographic views take the highest indexed upward-facing triangle at each of 256 block-centre rays through that square. Each pair compares revision `3f140850` with the updated worker against the same step-two indexed reference. MAE is mean absolute skyline height error in blocks. Overfill averages only positive excess heights over all rays, counting other rays as zero.

| Step | MAE along Z | MAE along X | Overfill along Z | Overfill along X | Extra triangles | Extra mesh bytes |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 8 | 2.793 → 2.550 | 2.434 → 2.072 | 0.503 → 0.473 | 0.328 → 0.355 | 840 | 70,560 |
| 16 | 5.697 → 4.439 | 5.172 → 3.903 | 0.435 → 0.455 | 0.571 → 0.418 | 494 | 41,496 |
| 32 | 10.401 → 7.687 | 8.042 → 7.152 | 0.551 → 0.693 | 1.424 → 1.212 | 196 | 16,464 |
| 64 | 16.624 → 15.958 | 15.755 → 15.714 | 1.529 → 1.529 | 2.160 → 2.160 | 340 | 28,560 |

Costs include complete mesh arrays and skirts for four step-eight tiles or one tile at each larger step, even outside the crop. The increase ranges from 8% to 19%. On the forest fixture above the foliage ray counts remain unchanged. Total bytes now reach 313,824, 170,856 and 182,448 at steps 16, 32 and 64 respectively.

The largest mean overfill increase is 0.143 blocks along Z at step 32. Gains at step 64 are small, especially along X. Peaks outside the probes or in the perimeter can still be lost. This test measures fixed geometry without perspective, lighting, cache pressure or frame timing. It also checks a mixed step-four/eight join, a wall that changes ownership halfway across a cell, internal skirts and flat high snow with no extra tops.

## World-space material filtering

Terrain steps 1–4 keep the existing three-float surface attribute. Coarser steps use one signed byte per vertex in the same attribute slot. A negative first component identifies this layout. Code −1 leaves colour alone and −2 through −6 select dirt, grass, stone, sand or snow, including their existing material aliases. Only terrain tops, walls and skirts receive those codes. Ice, glass, water, lights, roads, authored geometry and vegetation retain their coarse colours. Provisional root covers keep the original layout. The material pass follows the LOD debug override.

A coarse quad grows from 168 to 172 bytes (+2.38%). The worker counts the layer stream before growing arrays and the result stays capped at 4 MiB. The temporary byte array doubles from 2,048 bytes to at most 131,072 bytes within the existing mesh growth allowance. Staged uploads copy four codes at a time through the shared 256 KiB scratch buffer. Immediate uploads temporarily copy one stream. Mesh, upload and cache accounting include the final stream. For example, the four step-eight Alpine tiles above now use 960,964 bytes, up from 938,616, with the same 11,174 triangles.

The fragment shader uses the larger of the two world-plane derivative lengths as the footprint in blocks per pixel. It blends adjacent scales of the existing 32×32 tile at periods of 1, 8, 64 and 256 world blocks, then fades to the layer mean between 3 and 10 blocks per pixel. Each ground fragment requests at most two texture samples, dropping to zero at 10 blocks per pixel. Coarse ground already contains the mean, so it receives the ratio of filtered shade to mean. Other textured materials retain their previous two-sample filter.

### Reproduce the material check

Compile `deploy/DistantMaterialSmoke.java` with the compiled core classes, resources and LWJGL/JOML dependencies on the classpath. Run `DistantMaterialSmoke` on that classpath with LWJGL natives, using `xvfb-run -a` for headless Linux. The check uses production meshes and shaders, a 64×64 floating-point target and a V6 grass patch centred at (−1024, −1024). It compares steps 4, 8, 16, 32 and 64, including a staged upload at step 8. It also checks water and debug colour. The following green-channel results matched at all five steps with linear filtering, mipmaps both enabled and disabled, under Mesa 22.3.6 OpenGL 4.5.

| Blocks/pixel | Mean | Contrast (standard deviation / mean) | Mean absolute change / mean after ⅛-pixel pan |
| ---: | ---: | ---: | ---: |
| 0.125 | 0.50334 | 3.356% | 0.330% |
| 0.5 | 0.50539 | 3.583% | 0.171% |
| 1.5 | 0.50481 | 2.331% | 0.273% |
| 3 | 0.50229 | 3.341% | 0.230% |
| 6 | 0.50238 | 1.949% | 0.283% |
| 12 | 0.50237 | 0% | 0% |

At revision `b7ca2749`, step 8 contrast was zero throughout. The step 4→8 mean absolute change relative to the step-eight mean at 0.5 blocks per pixel fell from 2.485% to below 0.001%. These results isolate material filtering on a flat patch. They exclude perspective, lighting changes, geometry changes during a transition and GPU timing.

## Alpine colour and valley lighting

V6 terrain at steps 2–64 keeps the materials of the existing coverage probes until the tile finishes. A dry footprint containing snow, firn, ice, stone or exposed geology moves each corner toward the material observed in that quadrant. Split tops use the same probe at all four vertices of a half-step face. Natural risers use the probes on their own side of the edge. The influence falls from 65% to 35% beyond step 16 because a single probe then represents a larger area. Existing material ownership, texture means, occlusion, forest anchors and stand tint remain in effect. Wet samples, volume replacements, changed grades and cells intersecting an edited 32-block bucket skip the adjustment.

Central differences of the existing height halo estimate the downhill direction and grade. Eight directions and three inclinations fit in the coarse signed byte as `-2 - layer - 5 * hint`. Zero retains geometric lighting. At steps 2 and 4 the distant shader reads nonzero hints from negative values of its unused roughness component. For natural ground layers 0–4, diffuse and sky lighting blend 80% toward the slope before normalization. The geometric normal still determines UVs, masking, debug views, reflections and shadow bias. Near voxels, flat surfaces, water-adjacent slopes, very steep grades above four, skirts, trees and authored faces retain axial lighting.

### Seasonal comparison

Run `mvn -pl voxel-core -Dtest=TerrainLodImageTest,DistantSurfaceTest,DistantForestTest test`. The table compares revision `478f47bc` with the updated mesh on seed 748291, year 8. At X −64…191, Z −512…−257, the sample includes the documented ridge at (56, −480) and the valley. The test rasterizes indexed tops at 65,536 block centres and compares 8-bit RGB mean absolute error per channel with the step-one mesh. Textured faces receive the layer mean once, matching coarse colours. The mixed view joins step 4 west of X=0 to step 8 east of it.

| Step | Winter 632 | Summer 634 |
| ---: | ---: | ---: |
| 2 | 13.560 → 12.499 | 15.369 → 12.990 |
| 4 | 17.637 → 17.363 | 20.864 → 20.189 |
| 8 | 20.290 → 20.037 | 24.323 → 23.819 |
| 16 | 22.413 → 22.231 | 27.177 → 26.752 |
| 32 | 28.689 → 28.361 | 32.475 → 32.107 |
| 64 | 29.417 → 29.173 | 34.912 → 34.630 |
| 4/8 | 19.670 → 19.386 | 23.438 → 22.854 |

The largest gains occur at step 2. Sparse coarse probes still miss narrow bands, and a uniform winter snowfield has little colour information to recover. The bare summer granite control retains its base colour. The woodland fixture retains the same projected foliage counts and edit suppression.

The OpenGL material check above also faces the winter ridge along −Z from (64, 155, −256) with a 128-block orthographic view. With geometry, albedo and light fixed, disabling and restoring only slope hints changed 2,880 of 3,040 covered pixels by more than 0.01 in linear green, with mean green increasing from 0.224 to 0.445. Coverage was unchanged. This isolated light direction illustrates the response of shaded walls. The check does not measure frame time or guarantee a brightness increase under every sun direction.

The worker keeps at most 256 existing five-element probe arrays for the interior (5,120 bytes of integer payload, excluding object overhead). The lighting hint shares existing vertex data. It adds no terrain or texture reads, vertices, triangles, resident mesh bytes or upload bytes. The extra work is per-cell slope quantization, corner tinting and shader arithmetic. Radius and streaming budgets are unchanged.

## Visible terrain handoffs

The colour pass records eligible opaque parents it actually submitted. If all four direct children replace one on the next rendered cut, they start together at a child fraction of zero. The renderer reads the GLFW clock once per pass, converts double seconds to long nanoseconds and advances the fraction linearly to one in 400 ms. The parent keeps screen samples at or above the threshold and children keep samples below it. Stats, shadow draws, detail-mask queries and upload completion cannot start or age a transition.

A reversal during a handoff keeps the current threshold and changes direction when all five meshes remain admitted and current. Ordinary retreats can evict the children immediately. In that case the selected parent draws at full opacity. Provisional roots, stale edits, blocked builds, missing meshes and nested splits use the selected cut directly. Leaving the view or encountering an unsafe mask retires the fade. Step 32 and 64 parents cannot clip at a partial detail edge. Smaller parents share the mask with their children and use internal skirts. Edits and disposal invalidate affected families. World changes and plan jumps of at least 512 blocks clear history.

Only tile identifiers from the preceding submitted cut and active families survive between passes. The helper neither pins meshes nor expands admission. Refinement submits at most one extra parent per active family, reversal at most four extra children. The settled pass has no extra draws. A local helper timing used 128 simultaneous families of 64-block parents and 512 selected children, 1,000 warm-up cycles and 1,000 observations. Median times for first split, active midpoint and settled frames were 84, 52 and 49 microseconds, with p95 of 124, 77 and 78 microseconds. These observations cover selection comparisons, threshold lookups and recording submissions with all tiles eligible. They exclude camera planning, actual GL draws and GPU cost.

Run `mvn -pl voxel-core -Dtest=TerrainHandoffTest,TerrainTransitionTest,TerrainSkirtTest,DistantStreamingTest,DistantTerrainCacheTest test`. The negative-coordinate camera trace delays siblings by one second each and waits three more seconds before rendering. It checks 256 dither thresholds per child, the 400 ms endpoint, hold, retreat, return, eviction, masks and retirement. The combined check also passed the 150-row hierarchy benchmark and the Alpine colour, ridge, forest, material, caster and streaming regressions. Complementary thresholds guarantee one owner where both representations cover a screen sample. Different silhouettes can still expose changing edges. The recorded Alpine fly-through and target-hardware performance remain separate visual qualification.
