# V5 runtime and rendering plan

1. Opt in through the existing client and server creation flag. Preserve save and handshake precedence, V1–4 terrain and default V3. Reserve item IDs 190–198, register new blocks from 199, and verify snow and rock round trips.
2. Lesson 9, #20–23. Blend nearby surface materials across biome boundaries using world coordinates. Use bounded stratified majority voting for coarse tiles and preserve minority geological accents. Carry the new alpine palette and taller vegetation through actual mesh data.
3. Lesson 10, #24. Exercise seeded generation and meshing in CI after warmup with repeated measurements and an explicit regression budget.
4. #25. Generate adjacent chunks across many seeds and negative coordinates, compare both edges against independent terrain samples and check adjacent LOD tile joins.
5. #26. Rasterize indexed meshes at consecutive resolutions, compare their rendered coverage and color, and verify that the comparison catches holes. Submit working stages for independent review.

6. Expose deterministic year and season selection for V5 creation via --alpine-year and --alpine-season. Store validated snapshot codes in the existing generator field so hosted clients, workers, saves and restarts reconstruct identical conditions. Reject unsupported arguments and leave existing worlds authoritative.

## Regression checks

Run `mvn -pl voxel-core test -Dtest=TerrainPaletteTest,TerrainRegressionTest,TerrainLodImageTest` or the standard Linux and Windows CI `mvn verify`. The build workflow uploads the following files from `target/terrain-qa` for seven days.

- **cpu.json** records five cold-cache samples after one warmup. Each pass uses three fresh seeded generators, three near chunks and their meshes, three fine tiles and three step-four tiles around the alpine ridge. Current-thread CPU time excludes time descheduled by a busy runner. Initial Linux medians were 83–89 ms. A 300 ms median ceiling leaves about three times the measured cost for hardware and JIT differences. The gate measures generation and meshing cost. Review timings on both CI platforms before changing the limit.
- **16 PNGs** compare top-down views of production indexed meshes. Each of four widths (32, 64, 128 and 256 blocks) has a parent, four children composited together, a coarse join and the same join with a refined neighbour. The CPU rasterizer interpolates vertex colours and uses height for visibility. Lighting, post-processing and camera motion are outside this test. Every pixel requires coverage. Mean absolute RGB error must stay below 30 on the 0–255 scale, and mean elevation change below one parent step with a three-block floor. Removing a quad or tinting the entire mesh magenta must fail.
- The seam test checks 32,768 actual boundary voxels from 96 generated chunks against separate generators over 32 seeds, both horizontal axes, all four seasons and negative coordinates. It clears generation caches before building adjacent chunks.
