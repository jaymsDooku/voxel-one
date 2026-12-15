# Lesson 05 · Why is there snow by the sea?

[Roadmap](README.md) · [Build the climate lab](README.md#build-the-climate-lab)

In Lesson 01 we found snow at Y = 15 on the coast and grass at Y = 64 on a ridge. Today we can explain both results. First, hold elevation nearly constant and change location. Then hold location fixed and change how the generator applies cooling.

![A high ridge with two temperature curves. A regional shift of +0.05 lifts the trial temperature above the snow cutoff along part of the ridge.](climate-comparison.png)

**Read the graphs together.** The top profile shows the ground, with snow in white. The lower graph shows temperature at the same X coordinates. The dashed coral line is the 0.28 cutoff. The image shows a warmer experiment. Press **Reset V3** to restore the original climate at any point.

## 1. Compare two points at the same height

Open the climate lab. Select **West ridge**, then **East ridge**. Both ground blocks are at Y = 64, on seed 748291 and Z = −728. Predict whether both will have snow.

| Point | X | Regional warmth | Cooling | Temperature | Ground |
| --- | ---: | ---: | ---: | ---: | --- |
| West ridge | −661 | 0.49498 | 0.26676 | 0.22822 | Snow |
| East ridge | −300 | 0.55834 | 0.27778 | 0.28056 | Grass |

The eastern point actually gets slightly more cooling. It starts warm enough to stay just above the cutoff. The two points also have different fractional heights before rounding.

## 2. Build a temperature from two numbers

[Geography.sample](../../voxel-core/src/main/java/dev/jayms/net/Geography.java#L164-L178) starts with smooth regional noise. Recall the grid from Lesson 01. Here the spacing is 420 blocks and salt 91 picks the temperature pattern.

```java
double regional = noise(x / 420.0, z / 420.0, 91) * .9 + .2;
double cooling = Math.max(0, h - 40) / 90;
double temperature = clamp(regional - cooling);
```

The game uses a temperature index. It clamps the final value to the range 0–1. These numbers have no Celsius units. Regional warmth can exceed 1 before the subtraction and clamp.

The **lapse rate** describes how fast temperature falls with elevation. Here the first 40 blocks above Y = 0 receive no elevation penalty, and neither does ground below zero. Above Y = 40, every additional nine blocks subtract 0.10. Only that extra height matters.

Try a column with regional warmth 0.48. At Y = 49 its temperature is 0.38. At Y = 58 the mathematical result is 0.28. [Terrain.sampleColumn](../../voxel-core/src/main/java/dev/jayms/net/Terrain.java#L93-L105) uses a strict less-than comparison. At exactly 0.28, the game moves on to the moisture and fertility tests. At Y = 59 the result is about 0.269 and the column qualifies for Snowy Mountains.

## 3. Solve for a local snowline

Keep the regional warmth fixed. How high must the ground be to reach the cold biome? For regional warmth at least 0.28 and normal cooling, rearrange the comparison.

```text
regional − (h − 40) / 90 < 0.28
                       h > 40 + 90 × (regional − 0.28)
```

For the west point the threshold is about Y = 59.35. For the east point it is about Y = 65.05. A small difference in regional warmth makes almost six blocks of difference to the local threshold.

If regional warmth is already below 0.28, every elevation passes the temperature test. With cooling switched off, only the regional value matters. The lab shows those cases separately.

**Try it.** Select East ridge, reset and set **Regional shift** to +0.05. The local threshold rises by 4.5 blocks. Dry snow on this entire slice falls from 387 to 199 columns. Set **Cooling strength** to zero and reset the shift to zero. None of the sampled ridge columns is cold enough on regional warmth alone.

## 4. Solve the coastal puzzle

Select **Coast** and press **Reset V3**. At X = 181, Z = 232, the final ground is only one block above sea level. Yet the lab shows a cooling deduction of about 0.21261. Where did it come from?

1. The generator builds land and computes temperature using fractional height.
2. [Ocean shaping](../../voxel-core/src/main/java/dev/jayms/net/Geography.java#L176-L196) then lowers the land towards the seabed.
3. The generator rounds down the resulting ground height. The earlier temperature stays in place.

Recover the earlier height from the cooling term. It was approximately 40 + 90 × 0.21261 = **59.14**. Subtracting that cooling from regional warmth 0.49159 gives a temperature of about **0.27898**. The final Y = 15 column inherits the cold classification.

Switch **Cooling height** to **Final ground**. The same column now gets zero cooling. Its temperature rises to 0.49159 and it loses its snow.

| Profile | V3 dry snow columns | Cooling from final ground |
| --- | ---: | ---: |
| High ridge | 387 | 374 |
| Coast | 76 | 0 |
| Starting valley | 0 | 0 |

Each profile contains 1,601 columns. The comparison changes both the timing of cooling and the precision of the height. Even away from the ocean, rounding down can remove almost 1/90 of a temperature unit of cooling. That explains the smaller change on the ridge. To isolate the ocean effect in a future engine experiment, use the fractional height immediately after ocean shaping.

## 5. Design an alpine zone

Cold biome, visible snow and alpine habitat are three different decisions. [Terrain.block](../../voxel-core/src/main/java/dev/jayms/net/Terrain.java#L136-L150) gives exposed rock priority over snow. Water can cover the ground. The lab counts only dry snow blocks, even when the ground is hidden by foliage.

A proposed alpine rule could use final elevation to identify high ground, regional warmth to set the local snowline and Lesson 04's slope measurement to keep steep faces rocky. Cold coastal ground could still receive snow without being classified as a mountain. V3 does not yet separate these ecological zones.

**Your experiment.** Reset, select **Valley crest**, then increase cooling strength to 1.5×. Count the dry snow columns. Switch to Coast without resetting. Would a single stronger lapse rate solve both problems?

**Check your result.** The valley goes from 0 to 41 dry snow columns, while the coast goes from 76 to 110. Stronger cooling makes the original coastal effect more pronounced. The order of the calculations matters as much as the tuning.

**Next lesson.** We will follow runoff downhill and explore how drainage and erosion shape valleys.

[Continue to Lesson 06 · Erosion and drainage](06-erosion-drainage.md)
