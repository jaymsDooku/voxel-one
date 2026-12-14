# V5 runtime and rendering plan

1. Opt in through the existing client and server creation flag. Preserve save and handshake precedence, V1–4 terrain and default V3. Reserve item IDs 190–198, register new blocks from 199, and verify snow and rock round trips.
2. Lesson 9, #20–23. Blend nearby surface materials across biome boundaries using world coordinates. Use bounded stratified majority voting for coarse tiles and preserve minority geological accents. Carry the new alpine palette and taller vegetation through actual mesh data.
3. Lesson 10, #24. Exercise seeded generation and meshing in CI after warmup with repeated measurements and an explicit regression budget.
4. #25. Generate adjacent chunks across many seeds and negative coordinates, compare both edges against independent terrain samples and check adjacent LOD tile joins.
5. #26. Rasterize indexed meshes at consecutive resolutions, compare their rendered coverage and color, and verify that the comparison catches holes. Submit working stages for independent review.

6. Expose deterministic year and season selection for V5 creation via --alpine-year and --alpine-season. Store validated snapshot codes in the existing generator field so hosted clients, workers, saves and restarts reconstruct identical conditions. Reject unsupported arguments and leave existing worlds authoritative.
