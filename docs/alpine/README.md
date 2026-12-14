# Alpine field guide

How can we make a climb from the valley floor to a summit feel alpine? Start with the shape of the land. Then study how slope, climate and water affect the blocks a player sees.

**[Start Lesson 01 · Seeds, noise and elevation](01-seeds-noise-elevation.md)** · [Build the interactive guide](#build-the-interactive-guide)

## Roadmap

All ten lessons are available. Lessons 01–06 start with V3. Lessons 07–10 use the opt-in V4 generator. Each chapter pairs the Java code with an experiment. Change one input and compare the result with a fixed baseline.

| Lesson | Learn | Experiment and compare |
| --- | --- | --- |
| 01 | Seeds, noise and elevation | Compare V3 terrain at the same coordinates under two seeds. |
| 02 | [Ridged noise and fractals](02-ridged-noise.md) | Layer ridges at several scales and compare peak silhouettes with V3. |
| 03 | [Domain warping](03-domain-warping.md) | Bend sampling coordinates and compare range shapes from above. |
| 04 | [Slope and curvature](04-slope-curvature.md) | Distinguish cliffs, scree, crests and hollows on one mountainside. |
| 05 | [Climate simulation](05-climate-snowline.md) | Compare elevation and temperature rules for alpine zones and snowlines. |
| 06 | [Erosion and drainage](06-erosion-drainage.md) | Follow runoff through valleys, streams and waterfalls. |
| 07 | [Vegetation distribution](07-vegetation.md) | Compare tree density and treelines on opposing slopes. |
| 08 | [Snow accumulation](08-snow-accumulation.md) | Compare wind-scoured ridges, sheltered snowfields and glaciers. |
| 09 | [Materials and rendering](09-materials.md) | Compare rock, meadow and snow transitions up close and at distance. |
| 10 | [Optimisation and determinism](10-determinism.md) | Measure generation cost, check seams and repeat samples in different orders. |

The design target is a progression from foothill woodland through montane pine forest, sparse subalpine trees, alpine meadow, exposed rock and finally persistent snow and ice. These are proposed ecological zones. V3 has one cold biome, `SNOWY_MOUNTAINS`.

## Build the interactive guide

Use a JDK (17 or later) and Bash from the repository root. This compiles only the sampler and the four game classes it needs. No game server or graphics libraries are required.

```bash
cd docs/alpine
out=$(mktemp -d)
javac -d "$out" ../../voxel-core/src/main/java/dev/jayms/net/{Blocks,LongLruCache,Geography,Terrain}.java SampleTerrain.java
java -cp "$out" SampleTerrain "$out/lesson-01.html"
echo "$out/lesson-01.html"
```

Open the printed file in a browser. It contains the two seeds and all three profiles. [lesson.html](lesson.html) is the input template. [SampleTerrain.java](SampleTerrain.java) fills it with real field, biome and block values, checks two reference columns and compares forward and reverse sampling. A failed check means the baseline needs investigation before updating the lesson.

The experiments leave world saves and generation rules untouched. Keep the same coordinates and seed for future comparisons. Record the generator version with any proposed change and check existing saves before adopting it.

## Build the ridge lab

For [Lesson 02](02-ridged-noise.md), run these commands from the repository root with JDK 17+ and Bash.

```bash
cd docs/alpine
out=$(mktemp -d)
javac -d "$out" ../../voxel-core/src/main/java/dev/jayms/net/{Blocks,LongLruCache,Geography,Terrain}.java RidgeLab.java
java -cp "$out" RidgeLab "$out/ridge-lab.html"
echo "$out/ridge-lab.html"
```

Open the printed file. The sampler reads V3's private noise method by reflection on the classpath so the exercise requires no engine changes. If its signature changes, review the sampler. At the default settings the browser compares every calculated height to the Java reference. Try both seeds, then select **Zero layers** to verify zero changed columns.

## Build the warp lab

For [Lesson 03](03-domain-warping.md), run these commands from the repository root with JDK 17+ and Bash.

```bash
cd docs/alpine
out=$(mktemp -d)
javac -d "$out" ../../voxel-core/src/main/java/dev/jayms/net/{Blocks,LongLruCache,Geography,Terrain}.java WarpLab.java
java -cp "$out" WarpLab "$out/warp.html"
echo "$out/warp.html"
```

Open the printed HTML file. The Java sampler reads V3 noise by reflection and stores the exact grid corners for two seeds. The browser interpolates between them. It compares checksums of the original and default warped maps with Java after rounding each sample to 0.001 blocks. Choose **Zero warp** to check that every value is unchanged. Select a map with Tab and use the arrow keys to inspect points.

## Build the slope lab

For [Lesson 04](04-slope-curvature.md), run these commands from the repository root with JDK 17+ and Bash.

```bash
cd docs/alpine
out=$(mktemp -d)
javac -d "$out" ../../voxel-core/src/main/java/dev/jayms/net/{Blocks,LongLruCache,Geography,Terrain}.java SlopeLab.java
java -cp "$out" SlopeLab "$out/slope.html"
echo "$out/slope.html"
```

Open the printed HTML file. The Java sampler exports a 193 × 193 map with an additional 16-block border on every side. Each radius selection checks the browser's slope and Laplacian calculations against a Java checksum at four decimal places. Use the five landmark buttons or focus either map and use the arrow keys.

## Build the climate lab

For [Lesson 05](05-climate-snowline.md), run these commands from the repository root with JDK 17+ and Bash.

```bash
cd docs/alpine
out=$(mktemp -d)
javac -d "$out" ../../voxel-core/src/main/java/dev/jayms/net/{Blocks,LongLruCache,Geography,Terrain}.java ClimateLab.java
java -cp "$out" ClimateLab "$out/climate.html"
echo "$out/climate.html"
```

Open the printed HTML file. The sampler uses reflection to read the original regional noise. It recovers cooling by subtracting V3 temperature from regional warmth and rejects clipped temperatures where that inference could lose information. The lab checks temperature, cold biome membership and the ground snow flag for all 4,803 sampled columns before drawing the profiles.

## Build the drainage lab

For [Lesson 06](06-erosion-drainage.md), run these commands from the repository root with JDK 17+ and Bash.

```bash
cd docs/alpine
out=$(mktemp -d)
javac -d "$out" ../../voxel-core/src/main/java/dev/jayms/net/{Blocks,LongLruCache,Geography,Terrain}.java DrainageLab.java
java -cp "$out" DrainageLab "$out/drainage.html"
echo "$out/drainage.html"
```

Open the printed HTML file. Java checks both drainage graphs for invalid links, cycles and unaccounted rainfall. The browser checks endpoint totals and lets you inspect each route. Use the arrow keys on the map to move the source or the step slider to follow its path.

## Build the vegetation lab

[Lesson 07](07-vegetation.md) samples the V4 release commit. With Bash and JDK 17+, start at the repository root. Fetch master first if the specified revision is missing.

```bash
git fetch origin master
out=$(mktemp -d)
git archive 304df788c60579e182687a111574e2cc0b358f07 voxel-core/src/main/java/dev/jayms/net | tar -x -C "$out"
cd docs/alpine
javac -d "$out" "$out"/voxel-core/src/main/java/dev/jayms/net/{Blocks,LongLruCache,Geography,Terrain,Alpine*}.java VegetationLab.java
java -cp "$out" VegetationLab "$out/vegetation.html"
echo "$out/vegetation.html"
```

Expect 1,124 trunks among 9,216 candidates. Open the printed HTML file. The default view uses the checked V4 outcomes. Smaller multipliers simulate a change to placement probability.

## Build the snow lab

[Lesson 08](08-snow-accumulation.md) uses the same V4 revision as Lesson 07. Start in the repository root with Bash, Git and JDK 17+.

```bash
git fetch origin master
out=$(mktemp -d)
git archive 304df788c60579e182687a111574e2cc0b358f07 voxel-core/src/main/java/dev/jayms/net | tar -x -C "$out"
cd docs/alpine
javac -d "$out" "$out"/voxel-core/src/main/java/dev/jayms/net/{Blocks,LongLruCache,Geography,Terrain,Alpine*}.java SnowLab.java
java -cp "$out" SnowLab "$out/snow.html"
echo "$out/snow.html"
```

Expect 96 snow surfaces in 129 columns. Open the printed file offline. At the defaults, 21 of 480 units survive. Reversing the wind moves the accumulation from X = 55–61 to X = 39–45. Only the surface profile is generated by V4.

## Build the materials lab

[Lesson 09](09-materials.md) uses the same V4 revision as Lesson 07. Start in the repository root with Bash, Git and JDK 17+.

```bash
git fetch origin master
out=$(mktemp -d)
git archive 304df788c60579e182687a111574e2cc0b358f07 voxel-core/src/main/java/dev/jayms/net | tar -x -C "$out"
cd docs/alpine
javac -d "$out" "$out"/voxel-core/src/main/java/dev/jayms/net/{Blocks,LongLruCache,Geography,Terrain,Alpine*}.java MaterialsLab.java
java -cp "$out" MaterialsLab "$out/materials.html"
echo "$out/materials.html"
```

Expect 200 grass, 323 stone, 7 sand and 494 snow blocks. Open the printed file offline. At width 8, the browser should report 349 differences. Use the sliders or tap a map to inspect a cell.

## Build the determinism lab

[Lesson 10](10-determinism.md) uses the same pinned V4 sources. Start in the repository root with Bash, Git and JDK 17+.

```bash
git fetch origin master
out=$(mktemp -d)
git archive 304df788c60579e182687a111574e2cc0b358f07 voxel-core/src/main/java/dev/jayms/net | tar -x -C "$out"
cd docs/alpine
javac -d "$out" "$out"/voxel-core/src/main/java/dev/jayms/net/{Blocks,LongLruCache,Geography,Terrain,Alpine*}.java DeterminismLab.java
java -cp "$out" DeterminismLab "$out/determinism.html"
echo "$out/determinism.html"
```

Expect 1,024 sites, three orders and 64 seam checks to pass. Open the printed file offline. Choose **One block short** to see why testing neighbouring heights produces false alarms. Timing results vary by run.
