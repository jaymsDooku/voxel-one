# Lesson 10 · Does the ridge survive a reload?

[Roadmap](README.md) · [Build the determinism lab](README.md#build-the-determinism-lab)

Walk east to the snow crest from [Lesson 08](08-snow-accumulation.md). A friend approaches from the north. Your games build the mountain in different orders. Will you stand on the same block?

![Two V4 profiles along the same boundary. Both samplers agree at X = 48. Comparing X = 47 with X = 48 flags 30 of 32 heights.](determinism-comparison.png)

The dark line follows X = 48. Green traces that same strip from the western chunk. Orange shows what happens if we stop one block early. Before spending time on optimisation, we need a test that can tell a broken seam from a steep slope.

## 1 · Find the meeting point

A **chunk** contains 16 × 16 × 16 blocks. [ChunkGenerator](https://github.com/jaymsDooku/voxel-one/blob/304df788c60579e182687a111574e2cc0b358f07/voxel-core/src/main/java/dev/jayms/ChunkGenerator.java#L10-L24) turns a local position into a world position by counting whole chunks, then adding the offset inside the chunk.

```text
world X = 16 × chunk X + local X

western chunk, last column      16 × 2 + 15 = 47
western chunk, one step beyond  16 × 2 + 16 = 48
eastern chunk, first column     16 × 3 +  0 = 48
```

That extra step is a **halo**, a sample just outside the area we own. A slope calculation at X = 47 might need this neighbour. We can ask the terrain for it without writing outside the chunk.

At Z = −480 the last western column reaches Y = 209. The halo reaches 210. The first eastern column also reaches 210. The slope rises one block, while the two estimates of the same height differ by zero.

## 2 · Break the test yourself

Open the lab at **Across X = 48**. Select **One block short**. How many apparent seams do you see? Move the slider to Z = −481 and check whether a faulty comparison always gives a warning.

**Check your answer.** Thirty pairs differ. At −481 both neighbours happen to reach 208, so the mistake slips through. Switch back to **Same coordinate**. All 32 pairs agree.

Now try **Across Z = −480**. Work it out first with negative chunk numbers. Chunk −31 begins at −496. Its last column is −481. One more step gives −480, exactly where chunk −30 begins. At X = 48 the neighbouring heights are 208 and 210. Both samplers give 210 at the shared point.

[DeterminismLab.java](DeterminismLab.java) uses independent terrain instances for the two sides. It compares both strips with a continuous survey too. These 64 checks cover the generator’s fields and ground blocks along two boundaries. A gap in a rendered mesh would need a separate test.

## 3 · Change the route

**Determinism** means the same inputs give the same result. Fix seed 748291, generator V4 and its seed-derived settings. Survey X = 32 through 63 and Z = −496 through −465. That covers four chunk footprints, or 1,024 columns.

1. Visit each row from west to east, starting in the north. Save each result by coordinate.
2. Start a fresh world and visit the list backwards.
3. Start fresh again and shuffle the reversed list with Java random seed 42. This second seed controls the route alone.

If you stored answers in arrival order, the first reverse sample would be compared with the opposite corner. Instead, give each site a fixed slot.

```text
slot = (Z + 496) × 32 + (X − 32)
crest = 16 × 32 + 16 = 528
```

Select **Reverse** and **Shuffled**. Both match all 1,024 heights. Java also compares the complete fields record and block ID at ground height. That catches changes such as a different snowline even if the crest stays 210 blocks high in world coordinates.

## 4 · Put a price on the second visit

A **cache** remembers earlier answers. [Terrain.column](https://github.com/jaymsDooku/voxel-one/blob/304df788c60579e182687a111574e2cc0b358f07/voxel-core/src/main/java/dev/jayms/net/Terrain.java#L104-L120) looks up a coordinate before computing a column. What does that save when we retrace the whole route?

Clear the terrain caches, time one forward pass, then immediately time the same pass again. The lab discards three warm-up pairs and records seven pairs on one thread. Move **Trial** to compare runs. The median is the fourth value after sorting each set of seven.

| One OpenJDK 21 run | Median per 1,024 columns | Average cost per column in that pass |
| --- | ---: | ---: |
| Start with empty caches | 4.803 ms | 4.69 microseconds |
| Repeat with cached columns | 0.173 ms | 0.17 microseconds |

Divide 4.803 by 0.173. The first pass took about **27.8 times** as long. Each timed loop calculates coordinates, requests columns and stores heights. Clearing caches and verifying every result happen outside the timer. Even the first pass can reuse nearby terrain calculations.

This small patch fits in the column cache. Walking into unexplored country gives fewer repeat visits. Machine load and Java compilation affect timings too. These figures tell us little about filling a chunk with blocks, lighting it or drawing a frame.

## 5 · Take the field guide home

For a final experiment, pick a second ridge. Record its seed, generator version, settings and coordinates. Save a reference survey before changing the generator. Try reusing a height you already calculated. Check both boundaries, repeat the survey in different orders and compare with the original results before timing the change. A change can be perfectly repeatable and still move a mountain.

You began with a seed and a height. Along the way, slope, water, vegetation and snow gave that height meaning. Now you can return to the crest from either side, explain why it looks the way it does and measure what it costs to build again.
