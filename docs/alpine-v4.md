# Alpine terrain inventory and V4 backlog

The audit covers the 51 features discussed in Lessons 01–06. The starting point is [Voxel One at 2dbdea2](https://github.com/jaymsDooku/voxel-one/tree/2dbdea263fdb10304a375cfa25d533f44a218478). The two lists below are a historical baseline. They distinguish what shipped in V3 from the work requested for V4. A lab on the field guide site does not count as a runtime feature.

## Already present at the baseline · 26

| Lesson | Features in the game | Scope |
| --- | --- | --- |
| 01 · Elevation | Deterministic world seeds, smooth value noise, noise interpolation, multiple spatial frequencies, continental elevation, valleys and mountain passes, generator versioning | Seven capabilities. V3 ground tops out at Y = 88, sea level is 14 and the block ceiling is 95. |
| 02 · Ridges | Ridged noise, mountain masks, smooth elevation transitions | One primary ridge frequency with a smooth mask. |
| 03 · Domain warping | None of the four requested capabilities | The seed moves river bends, but the mountain field uses undisplaced coordinates. |
| 04 · Landforms | Terrain gradient calculation, slope-dependent surface detail, exposed rock detection | V3 uses the gradient of the underlying relief before carving rivers. |
| 05 · Climate | Regional temperature, elevation-dependent cooling, moisture, fertility, floodplain moisture influence, temperature-based snow | V3 computes cooling before ocean shaping. A cold biome can still expose rock. |
| 06 · Drainage | Main river generation, tributaries, riverbed carving, floodplains, downstream water levels, slope-dependent erosion-like detail | V3 constructs reaches and then shapes terrain. Its fine surface noise is not sediment transport. |

[Geography.java](../voxel-core/src/main/java/dev/jayms/net/Geography.java) owns the legacy landforms and climate. [Terrain.java](../voxel-core/src/main/java/dev/jayms/net/Terrain.java) selects columns, materials and trees.

## Missing at the baseline · 25 in implementation order

The IDs correspond to the [per-feature plans](alpine-v4-plans.md). See the [runtime integration plan](alpine-v4-integration.md) for world creation, save compatibility, streaming and lighting. Use the same seed and world coordinates for comparisons between versions.

| ID | Lesson | Requested feature | Acceptance check |
| --- | --- | --- | --- |
| 01 | 01 | Large vertical mountain ranges | Generate and load peaks above the old ceiling without clipping or changing legacy limits. |
| 02 | 02 | Multiple ridge octaves | Additional bands change crest profiles. |
| 03 | 02 | Configurable persistence | Changing the amplitude ratio changes fine detail. |
| 04 | 02 | Configurable lacunarity | Changing the frequency ratio changes feature spacing. |
| 05 | 02 | Fractal mountain detail | Fine features follow the parent range. |
| 06 | 03 | Coordinate distortion fields | Seeded offsets vary separately along X and Z. |
| 07 | 03 | Warped mountain ranges | Displacement changes the actual generated range. |
| 08 | 03 | Multi-scale domain warping | Fine displacement contributes independently of broad bends. |
| 09 | 03 | Configurable warp strength | Zero is the unwarped control and settings have finite bounds. |
| 10 | 04 | Curvature calculation | Crests and hollows give opposite signs. |
| 11 | 04 | Ridge and hollow classification | Classify convex, concave and neutral terrain. |
| 12 | 04 | Scree generation | Place loose material below suitable rock faces. |
| 13 | 04 | Multi-scale slope analysis | Distinguish local steps from broad inclines. |
| 14 | 04 | Geological cliff formations | Rock resistance affects steep relief and exposed materials. |
| 15 | 05 | Alpine ecological zones | Different elevations and climates yield distinct surfaces. |
| 16 | 05 | Natural treelines | Tree density tapers near a local limit. |
| 17 | 05 | Slope orientation and sunlight | Opposing slopes receive different exposure. |
| 18 | 05 | Rain shadows | Upwind relief changes moisture downwind. |
| 19 | 05 | Seasonal snowlines | A repeatable season changes snow coverage. Compute cooling after coastal shaping. |
| 20 | 06 | Terrain-driven drainage routing | Follow descending land across chunk boundaries. |
| 21 | 06 | Flow accumulation | Converging upstream paths increase discharge. |
| 22 | 06 | Hydraulic erosion | Water flow and slope affect incision. |
| 23 | 06 | Thermal erosion | Steep slopes transfer loose material downhill. |
| 24 | 06 | Sediment transport and deposition | Move sediment to a receiving reach and deposit it. |
| 25 | 06 | Procedural waterfalls | Generate a continuous water drop between connected reaches. |

The coastal temperature correction is covered under climate. The broader material work is covered by scree, cliffs, vegetation and snow. Neither is counted twice. These counts describe scope, not estimates of engineering effort.

## Try V4

Use a fresh save path with a build that includes V4.

```sh
java -jar voxel-one-1.0-SNAPSHOT-client.jar --game sandbox --offline --world alpine-v4.dat --seed 748291 --terrain-version 4
```

The dedicated server accepts the same `--terrain-version 4` option for world creation. Connect with a V4-capable client. Existing saves retain their seed and generator version. New worlds default to V3. V4 raises the maximum block coordinate from Y=95 to Y=255.

## Follow a column through the generator

1. Start with [the 25 implementation plans](alpine-v4-plans.md) and [the runtime integration plan](alpine-v4-integration.md). For a reproducible example, sample X=−735, Z=−238 with seed 748291.
2. In [Terrain](../voxel-core/src/main/java/dev/jayms/net/Terrain.java), compare `new Terrain(748291L, 3).fields(-735, -238)` with `new Terrain(748291L, 4).fields(-735, -238)`. Inspect the V4 shape, water and ecology fields alongside the final ground height. Use `block(x, y, z)` to see what actually occupies a position.
3. For controlled experiments, construct `new Terrain(748291L, new AlpineSettings(6, .52, 2.03, 92, AlpineSettings.Season.SUMMER))`. The arguments set octave count, persistence, lacunarity, warp strength in blocks and season. Change one at a time. These are Java sampling controls. Saved worlds use [seed-based settings](../voxel-core/src/main/java/dev/jayms/net/AlpineSettings.java) to keep clients and servers in sync. The seed modulo four selects winter, spring, summer or autumn for the world's lifetime.
4. Follow [drainage](../voxel-core/src/main/java/dev/jayms/net/AlpineDrainage.java) to see how water cuts the ground. Each column uses a bounded upstream area, a local slope transfer and one downstream sediment step. These operations run during generation. Time spent playing does not advance erosion or the season.
