# voxel-core code health

Production Java at `aa3a30c34c21b6c17c38cf0e449d878fe1f393c6`.

| Subsystem | Files | Lines | Classes | Methods | Mean cyclomatic | P95 | Peak | Cognitive sum | High | Duplicate lines |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| assets | 2 | 245 | 4 | 23 | 4.3 | 9 | 32 | 87 | 1 | 0 |
| atmosphere | 2 | 119 | 3 | 27 | 1.85 | 5 | 7 | 13 | 0 | 0 |
| audio | 2 | 173 | 4 | 16 | 5.06 | 24 | 24 | 93 | 1 | 0 |
| graphics | 68 | 11533 | 152 | 957 | 3.49 | 11 | 46 | 3028 | 23 | 0 |
| items | 2 | 132 | 3 | 17 | 3.53 | 12 | 12 | 38 | 0 | 0 |
| models | 6 | 1251 | 27 | 116 | 4.45 | 18 | 34 | 521 | 7 | 0 |
| network | 6 | 923 | 14 | 78 | 3.41 | 15 | 25 | 184 | 1 | 0 |
| physics | 3 | 126 | 5 | 17 | 5.24 | 18 | 18 | 107 | 1 | 0 |
| platform | 8 | 370 | 11 | 54 | 2.63 | 6 | 16 | 104 | 0 | 0 |
| recording | 2 | 369 | 3 | 20 | 3.7 | 10 | 13 | 57 | 0 | 0 |
| terrain | 22 | 3518 | 66 | 306 | 4.53 | 16 | 84 | 1866 | 16 | 0 |
| ui | 7 | 1426 | 12 | 100 | 5.62 | 25 | 69 | 531 | 8 | 0 |
| world | 15 | 2230 | 35 | 241 | 3.63 | 13 | 44 | 935 | 8 | 0 |

## Frequently changed files with complex methods

| Method | Subsystem | Cyclomatic | Cognitive | File changes in 90 days |
|---|---|---:|---:|---:|
| [`DistantTerrainMesher.prepare`](../../voxel-core/src/main/java/dev/jayms/DistantTerrainMesher.java#L129) | terrain | 84 | 213 | 16 |
| [`Terrain.uniformBlock`](../../voxel-core/src/main/java/dev/jayms/net/Terrain.java#L240) | terrain | 60 | 87 | 16 |
| [`DistantTerrainMesher.forest`](../../voxel-core/src/main/java/dev/jayms/DistantTerrainMesher.java#L384) | terrain | 28 | 63 | 16 |
| [`DistantTerrainRenderer.update`](../../voxel-core/src/main/java/dev/jayms/DistantTerrainRenderer.java#L198) | graphics | 27 | 42 | 16 |
| [`DistantTerrainRenderer.visibleIndices`](../../voxel-core/src/main/java/dev/jayms/DistantTerrainRenderer.java#L514) | graphics | 26 | 39 | 16 |
| [`RenderPipeline.detail`](../../voxel-core/src/main/java/dev/jayms/render/RenderPipeline.java#L1055) | graphics | 13 | 22 | 28 |
| [`MeshDataGenerator.strips`](../../voxel-core/src/main/java/dev/jayms/MeshDataGenerator.java#L259) | graphics | 35 | 68 | 9 |
| [`DistantTerrainMesher.skirts`](../../voxel-core/src/main/java/dev/jayms/DistantTerrainMesher.java#L439) | terrain | 24 | 34 | 16 |
| [`DistantTerrainRenderer.render`](../../voxel-core/src/main/java/dev/jayms/DistantTerrainRenderer.java#L551) | graphics | 24 | 31 | 16 |
| [`World.requestNear`](../../voxel-core/src/main/java/dev/jayms/World.java#L412) | world | 22 | 54 | 8 |
| [`DistantTerrainMesher.changedTiles`](../../voxel-core/src/main/java/dev/jayms/DistantTerrainMesher.java#L312) | terrain | 8 | 24 | 16 |
| [`DistantTerrainRenderer.reserveGroup`](../../voxel-core/src/main/java/dev/jayms/DistantTerrainRenderer.java#L390) | graphics | 14 | 23 | 16 |
| [`RenderPipeline.pumpMainLighting`](../../voxel-core/src/main/java/dev/jayms/render/RenderPipeline.java#L505) | graphics | 13 | 13 | 28 |
| [`DistantVolume.mesh`](../../voxel-core/src/main/java/dev/jayms/DistantVolume.java#L197) | terrain | 39 | 181 | 2 |
| [`DistantTerrainMesher$Builder.face`](../../voxel-core/src/main/java/dev/jayms/DistantTerrainMesher.java#L526) | terrain | 24 | 22 | 16 |

## Highest cognitive complexity

| Method | Subsystem | Cyclomatic | Cognitive | File changes in 90 days |
|---|---|---:|---:|---:|
| [`DistantTerrainMesher.prepare`](../../voxel-core/src/main/java/dev/jayms/DistantTerrainMesher.java#L129) | terrain | 84 | 213 | 16 |
| [`DistantVolume.mesh`](../../voxel-core/src/main/java/dev/jayms/DistantVolume.java#L197) | terrain | 39 | 181 | 2 |
| [`BrickHierarchy.sample`](../../voxel-core/src/main/java/dev/jayms/BrickHierarchy.java#L90) | world | 44 | 95 | 2 |
| [`Terrain.uniformBlock`](../../voxel-core/src/main/java/dev/jayms/net/Terrain.java#L240) | terrain | 60 | 87 | 16 |
| [`VoxelBrick$Reduction.reduce`](../../voxel-core/src/main/java/dev/jayms/VoxelBrick.java#L100) | world | 21 | 81 | 2 |
| [`ModelMesher.traverse`](../../voxel-core/src/main/java/dev/jayms/net/model/ModelMesher.java#L66) | models | 23 | 74 | 3 |
| [`AlpineSurface.shape`](../../voxel-core/src/main/java/dev/jayms/net/AlpineSurface.java#L18) | terrain | 39 | 73 | 2 |
| [`WorldLighting.updateInternal`](../../voxel-core/src/main/java/dev/jayms/render/WorldLighting.java#L117) | graphics | 35 | 71 | 3 |
| [`MeshDataGenerator.strips`](../../voxel-core/src/main/java/dev/jayms/MeshDataGenerator.java#L259) | graphics | 35 | 68 | 9 |
| [`DistantTerrainMesher.forest`](../../voxel-core/src/main/java/dev/jayms/DistantTerrainMesher.java#L384) | terrain | 28 | 63 | 16 |
| [`CosmeticFacade.detail`](../../voxel-core/src/main/java/dev/jayms/CosmeticFacade.java#L27) | graphics | 29 | 61 | 1 |
| [`DetailedMeshScheduler.update`](../../voxel-core/src/main/java/dev/jayms/DetailedMeshScheduler.java#L275) | graphics | 46 | 57 | 5 |
| [`DistantStructures.build`](../../voxel-core/src/main/java/dev/jayms/DistantStructures.java#L52) | terrain | 31 | 57 | 2 |
| [`World.requestNear`](../../voxel-core/src/main/java/dev/jayms/World.java#L412) | world | 22 | 54 | 8 |
| [`MusicAnalysis.sample`](../../voxel-core/src/main/java/dev/jayms/music/MusicAnalysis.java#L23) | audio | 24 | 51 | 1 |

Ranked by cognitive complexity × file changes, then by cognitive complexity alone. See [metric definitions](../README.md).
