# Alpine field guide · Lessons 06–10

This inventory captures the [starting revision 182e791](https://github.com/jaymsDooku/voxel-one/tree/182e7918559d8d25c12fe074bd273bddcd98f2af). It counts the capabilities named in the five-lesson review, including partial implementations in the backlog. Each entry counts once. The engine, test suite and lessons serve different purposes. A lab alone does not qualify as a game feature.

| Lesson | Existing | Missing | Partial | Total |
| --- | ---: | ---: | ---: | ---: |
| 06 · Erosion and drainage | 7 | 3 | 2 | 12 |
| 07 · Vegetation distribution | 8 | 3 | 1 | 12 |
| 08 · Snow accumulation | 5 | 10 | 0 | 15 |
| 09 · Materials and rendering | 7 | 2 | 2 | 11 |
| 10 · Optimisation and determinism | 10 | 0 | 3 | 13 |
| **Total** | **37** | **18** | **8** | **63** |

## Existing capabilities at the starting revision

New worlds default to V3. The inventory includes the opt-in V4 generator and shared engine facilities.

### 06 · Erosion and drainage
1. Terrain-driven drainage routing.
2. Flow accumulation.
3. Hydraulic erosion.
4. Thermal erosion.
5. Sediment transport and deposition over one reach.
6. Procedural waterfalls.
7. Variable river widths.

### 07 · Vegetation distribution
1. Deterministic tree placement.
2. Elevation-dependent vegetation.
3. Local treelines.
4. Moisture-dependent density.
5. Slope-dependent density.
6. Sunlight and aspect influence.
7. Alpine ecological zones.
8. Rock and water exclusion.

### 08 · Snow accumulation
1. Elevation-dependent surface snow.
2. Temperature-dependent snowlines.
3. Moisture-dependent snowlines.
4. Seed-fixed seasonal snowline offsets.
5. Exposed rock interrupting snowfields.

### 09 · Materials and rendering
1. Terrain-based material selection.
2. Exposed stone.
3. Scree surfaces.
4. Snow and meadow transitions.
5. Distance-dependent level of detail.
6. Distant terrain meshing.
7. Lighting and surface normals.

### 10 · Optimisation and determinism
1. Deterministic generation.
2. Seed-based reproducibility.
3. Generation-order independence in tested samples.
4. Chunk boundary consistency in tested samples.
5. Terrain caching.
6. Bounded caches.
7. Asynchronous chunk generation.
8. Empty-air generation optimisation.
9. Generator versioning.
10. Legacy terrain compatibility tests.

## Ordered backlog and acceptance criteria

The starting state is historical. See the [generation plan](alpine-evolution-generation.md) and [runtime and testing plan](alpine-evolution-runtime.md) for implementation details. Work starts with snow. Independent rendering and test changes can proceed alongside the generator. The simulation uses reproducible generation snapshots. A year is a model step, independent of real time spent playing.

| ID | Lesson | Feature | Starting state | Evidence required |
| ---: | --- | --- | --- | --- |
| 1 | 08 | Variable snow depth | Missing | Actual voxel layers vary in thickness. |
| 2 | 08 | Wind-driven snow redistribution | Missing | Transport removes and deposits matching mass. |
| 3 | 08 | Wind-scoured ridges | Missing | An exposed crest retains less fresh snow. |
| 4 | 08 | Sheltered snowdrifts | Missing | Sheltered recipients gain snow. |
| 5 | 08 | Snowfall accumulation | Missing | Seasonal inputs increase storage. |
| 6 | 08 | Seasonal melting | Missing | Warm phases consume available mass without negative stores. |
| 7 | 08 | Persistent snowfields | Missing | Snow survives summer into later years. |
| 8 | 08 | Compaction and firn | Missing | Older snow densifies into firn. |
| 9 | 08 | Glacier formation | Missing | Cold sustained accumulation produces actual ice. |
| 10 | 08 | Glacier movement | Missing | Ice leaves a source and reaches a downhill receiver. |
| 11 | 07 | Alpine pines | Missing | A distinct pine silhouette appears in generated chunks. |
| 12 | 07 | Species-specific distribution | Missing | Contrasting environments favour different species. |
| 13 | 07 | Ecological succession | Missing | Simulated stand age affects establishment or maturity. |
| 14 | 07 | Natural forest clustering | Partial | Sites within a stand share density variation. |
| 15 | 06 | Flat routing | Missing | An equal-height path drains to a lower outlet without a cycle. |
| 16 | 06 | Depression filling and overflow | Missing | Water rises to a saddle and can drain beyond it. |
| 17 | 06 | Natural meandering | Partial | Stream interiors deviate from the grid and stay connected. |
| 18 | 06 | Multi-step sediment | Partial | Sediment travels beyond one reach and deposits downstream. |
| 19 | 06 | Time-dependent erosion | Missing | Incision or deposition changes across simulated ages. |
| 20 | 09 | Material blending | Missing | Material transitions soften near biome boundaries. |
| 21 | 09 | Majority-based distant materials | Missing | A lone central sample cannot dominate a clear majority. |
| 22 | 09 | Small geological details at distance | Partial | Coarse output retains identifiable geological accents. |
| 23 | 09 | Alpine material variety | Partial | Distinct geology reaches visible blocks and mesh colours. |
| 24 | 10 | Continuous performance regression testing | Partial | CI measures a repeatable workload against an enforced budget. |
| 25 | 10 | Large multi-seed seam validation | Partial | Automated checks compare actual chunks with independent samples over many seeds. |
| 26 | 10 | Automated visual LOD continuity testing | Partial | Compare mesh coverage and colour at multiple scales with a failing control. |

## Create a V5 world

For the same simulation with finer snow, cliff surfaces and adjustable scenery density, see the [V6 comparison guide](terrain-v6.md).

Use a build with V5 support and a fresh save path. These commands visit the same landscape at different stages. Stand near X = 48, Z = −480 to compare the ridge from Lesson 08.

```sh
java -jar voxel-one-1.0-SNAPSHOT-client.jar --offline --game sandbox --world first-winter.dat --seed 748291 --terrain-version 5 --alpine-year 0 --alpine-season winter
java -jar voxel-one-1.0-SNAPSHOT-client.jar --offline --game sandbox --world summer-eight.dat --seed 748291 --terrain-version 5 --alpine-year 8 --alpine-season summer
```

The dedicated server accepts the same terrain options. Use matching clients. On macOS, add `-XstartOnFirstThread` after `java` for the client. Omitting the terrain version creates a V3 world. Existing saves and remote connections supply their own generator, seed and snapshot. Reusing a path loads the existing landscape.

- `--alpine-year` accepts 0 through 16 completed years. The default is 8.
- `--alpine-season` selects winter, spring, summer or autumn in the following year. The default follows the seed.
- Both options require `--terrain-version 5`. The selected snapshot stays fixed during play. The day/night clock does not alter the stored terrain, snow or trees.

A snapshot replays a bounded model at generation time. Winter snow collects on the ground and prevailing west winds shift part of it east. Warmth and sunlight drive thaw. Autumn moves surviving snow into firn and compresses older firn into ice. The model transports ice downhill, relaxes the ice surface and counts surplus above the model's storage limit as runoff. Thin stores can round to zero visible blocks. These are game rules for reproducible terrain, with no calibration to real glacier speeds or years.

For a direct Java comparison, call `Terrain.evolved(748291L, 8, AlpineSettings.Season.SUMMER)`. Inspect `fields(48, -480).snow()` for the cumulative budget and visible depths. The original ground height is `snow().ground()` and the upper surface is `fields(48, -480).height()`. Compare the three packed layer counts with the block IDs between those heights. For succession, compare `stand()` in the foothills at different ages and check for a wood block above the surface. A suitable stand supplies placement probabilities and does not guarantee a tree.

## Interpretation and limits

- **Forest.** A stand starts with birch. Age, canopy cover, moisture, altitude and exposure influence replacement by pine or fir. Compare actual trunks on the same ground in summer at years 0, 3 and 8.
- **Water.** The drainage solver samples an eight-block lattice. It fills depressions towards the rim of bounded 12 × 12 catchments and breaks flat ties with a tiny gradient. Spillways and meanders are local approximations. Sediment can move one reach per simulated year. The model does not solve a whole continent's water balance or recalculate the global river network after every transfer.
- **Rendering.** Nearby colours mix across material edges while block IDs remain discrete. Far tiles vote among a small set of representative samples. The most frequent sampled material wins and minority geological samples tint corners. Very thin features can still fall between samples.
- **Checks.** [The regression suite](alpine-evolution-runtime.md#regression-checks) times generation and meshing, compares seams on both horizontal axes, and rasterizes actual indexed meshes into top-down images. It cannot validate GPU lighting or frame rate on a particular machine. The original V3 and V4 generation fingerprints remain pinned.
