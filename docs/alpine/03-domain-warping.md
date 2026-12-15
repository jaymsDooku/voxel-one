# Lesson 03 · How do you bend a mountain range?

[Roadmap](README.md) · [Build the warp lab](README.md#build-the-warp-lab)

In Lesson 02 we stood at X = −300, Z = −728 and added detail to the skyline. Now look down at the same ridge. How could we turn a straight section into a winding one while keeping the same recipe for a crest?

![The original V3 ridge contribution on the left and the warped result on the right. The pale loop on the left side of each map bends towards the bottom left.](warp-comparison.png)

**Read the map.** Both panels cover the same 1,024 × 1,024 blocks on seed 748291. Pale colours show a strong ridge contribution. Dark blue shows a weak one. The left grid is straight. On the right, its lines follow the coordinates used to read the original pattern. Trace the pale loop around the dark hollow to see the bend.

## 1. Move the lookup

Imagine laying tracing paper over a contour map. Mark a dot on the paper. Slide the map underneath it and copy the new height at the dot. The dot stays fixed. Its source changes.

Sliding the whole map by the same amount just translates the range. To bend it, let each point slide by a slightly different amount. Nearby points should slide in similar directions. Smooth noise from Lesson 01 gives us that behaviour.

The **domain** is the set of coordinates we give a function. **Domain warping** changes those coordinates before evaluating the function. If the old ridge contribution is R(x, z), the new one is R(x + Δx, z + Δz).

## 2. Follow one column

Open the warp lab and press **Reset**. Both white rings mark the same world column. The gold dot shows where the right panel gets its value from the original field.

| Step | Default example |
| --- | --- |
| Keep the world column fixed | X = −300, Z = −728 |
| Read two smooth offsets | Δx ≈ −45, Δz ≈ +11 |
| Add each offset to its coordinate | Read near X = −345, Z = −717 |
| Compare the ridge contribution | 38.00 → 37.90 blocks |

The lookup moved about 46 blocks but stayed close to the crest. Now select seed **748292**. The same world column reads near (−252.3, −772.1). Its ridge contribution drops from 29.41 to 5.22 blocks. The second lookup crosses a steep part of the pattern.

These numbers measure the **ridge contribution** only. Lesson 02 showed final ground height. Here we isolate the 0–38 block mountain term from [Geography.broad](../../voxel-core/src/main/java/dev/jayms/net/Geography.java#L95-L100), leaving out the continental base, local valley, erosion, water and extra octaves.

## 3. Make two smooth offsets

[WarpLab.java](WarpLab.java) uses two copies of the game's noise function with different salts. A salt selects a distinct pattern for the same seed. Using the same pattern for both axes would make every offset point along one diagonal.

```java
double u = x + strength * (2 * sample(x, z, spacing, 101) - 1);
double v = z + strength * (2 * sample(x, z, spacing, 103) - 1);
double folded = 1 - Math.abs(2 * sample(u, v, 290, 43) - 1);
```

The sampler divides both coordinates by the spacing before calling noise. Multiplying by two and subtracting one converts a value between 0 and 1 into a signed value between −1 and +1. For a noise value of 0.75 and strength 96, the offset is +48 blocks.

Both offsets use the original X and Z. Only the final lookup uses U and V. Its spacing stays at 290 and its salt stays at 43. We apply the same smooth ridge mask and 38-block multiplier as V3. The experiment changes a single part of the recipe.

## 4. Separate strength from spacing

**Strength** limits travel along each axis. At strength 96, a point could move up to 96 blocks along X and another 96 along Z. Its diagonal travel could reach about 136 blocks.

**Spacing** controls how quickly the offsets vary across the map. Think of broad bends at large spacing and tighter twists at small spacing.

1. Press **Zero warp**. The two panels should match exactly. Change spacing. Why does the map stay fixed?
2. Press **Reset**. Keep strength at 96. Compare spacing 384, 192 and 96. Watch the grid around the pale loop. Hide the grid to judge the silhouette.
3. Set spacing to 96 and strength to 160. Inspect the pinched and stretched areas. Which setting would you keep for a long, continuous ridge?
4. Repeat with the second seed. Try to find a region where stronger bending barely changes the height.

The lab averages the absolute difference between the two panels at 66,049 points, four blocks apart. Here are the results at strength 96.

| Spacing | Seed 748291 | Seed 748292 |
| --- | ---: | ---: |
| 384 | 3.32 | 6.91 |
| 192 | 4.57 | 7.92 |
| 96 | 5.28 | 7.33 |

The smallest spacing gives the largest average change on only one seed. A high score measures how much the field moved vertically at the sampled points. It says little about the quality of the range.

## 5. What would it take to use this in the game?

Use world coordinates throughout. A column on a chunk boundary must get the same offsets whichever chunk asks for it. Preserve fractional coordinates until the final height calculation. Rounding a lookup early introduces artificial steps. Strong, rapidly varying offsets can fold the sampling grid back on itself and repeat a feature.

The lab changes no saved worlds. Before adopting a warp, compare several seeds, check chunk borders and inspect slopes at walking scale. Water and settlement placement would also need testing against the changed terrain.

**Check your understanding.** Why does changing spacing do nothing at zero strength? Both offsets are multiplied by zero. What happens if every point gets the same nonzero offset? The entire pattern shifts without bending.

**Next lesson.** We will measure how quickly height changes across neighbouring columns, and how to distinguish a steep cliff from a rounded crest.

[Continue to Lesson 04 · Slope and curvature](04-slope-curvature.md)
