# Voxel One desktop renderer checks

The comparison isolates the 3D hierarchy by using [the first six improvements](https://github.com/jaymsDooku/voxel-one/commit/4880b9c91e0fdab1926eef178bb83477fa1e4126) as the baseline and [the reviewed hierarchy](https://github.com/jaymsDooku/voxel-one/commit/c0d36063b5e870cdeb5b8159fbf6ee1b1c175871) as the candidate. All scenes use seed 748291. The desktop runs used Linux, Mesa software OpenGL, Xvfb and a 960 × 540 framebuffer. They check rendering behavior only. Frame rates and CPU times here do not predict performance on a gaming GPU.

## What changed in one cave

A 2 × 2 shaft at X 2–3, Z 0–1, Y 21–26 reaches a generated cavity under solid terrain. I checked the mesh at 768 positions covering X 0–7, Z 0–7 and Y 16–27. At each position, the orientation of the nearest horizontal face above the point determines whether the mesh represents solid or air. The test compares that result against the terrain generator plus the shaft edits. Each version produced the same counts.

| Target step in blocks | Before, per version | After, per version |
|---|---:|---:|
| 1 | 620 / 768 | 768 / 768 |
| 2 | 612 / 768 | 768 / 768 |
| 4 | 540 / 768 | 768 / 768 |
| 8 | 252 / 768 | 768 / 768 |

This checks one volume in V3 and V6. It cannot verify materials, lighting or every wall. The [mesh tests](https://github.com/jaymsDooku/voxel-one/blob/c0d36063b5e870cdeb5b8159fbf6ee1b1c175871/voxel-core/src/test/java/dev/jayms/DistantVolumeTest.java) check walls, including where a tunnel stops, crosses or gets refilled at a tile edge.

## Controlled arch in V6

The same camera viewed a cut through a 16-block-thick plateau from roughly 150 blocks away. Both runs used a 512-block horizon, 256 MiB cache, Medium shadows and a 64-block near shadow distance. At frame 180 both runs had 568 resident tiles, 427 selected tiles and 193 submitted tiles. Resident distant mesh data increased from 109,254,624 to 110,226,456 bytes, a difference of 0.93 MiB. This count excludes worker scratch memory, other rendering resources and driver overhead.

The baseline showed a wall. With 3D detail, the opening revealed the mountains behind it. The cut also revealed a rectangular material boundary where the sampled stone meets the simplified cliff. F3 reported 115 selected bricks and seven volume fallbacks across the scene.

## Other checks

- The Low preset rendered a test bridge at roughly 200 blocks. The corresponding view with the F3 change alone missed the bridge. The moving camera approached to roughly 47 blocks, with separate deck and supports.
- A 210-frame run at 6 pixels of LOD error stayed within its 64 MiB distant mesh limit and 2,048-tile limit, including after repositioning the camera. The renderer reported 200 deferred tiles at frame 200.
- A V6 mountain view toggled the distant shadow map from 1,024 pixels and 100 caster tiles to off and back to 1,024 pixels and 100 tiles. At frame 360 it showed 107 selected bricks and eight volume fallbacks.
- The [implementation notes](https://github.com/jaymsDooku/voxel-one/blob/c0d36063b5e870cdeb5b8159fbf6ee1b1c175871/docs/distant-voxel-lod.md) explain the 48-brick and 2,048-quad limits per tile. The cliff search can miss narrow openings and the coarsest tiles still simplify terrain.
