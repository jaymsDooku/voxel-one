# Lesson 02 · Can a taller mountain have a lower summit?

[Roadmap](README.md) · [Build the ridge lab](README.md#build-the-ridge-lab)

Go back to the high ridge from Lesson 01, at X = −300 and Z = −728. The ground is at Y = 64 on seed 748291. We want smaller crests and notches along its smooth skyline. If we add three layers of detail, will the ground under your feet rise?

## 1. Read the skyline

Select **Zero layers** in the ridge lab. The dashed gold line shows the ground sampled from V3. The green line follows the experiment. They should coincide. Increase **Extra layers** to 1, then 3, leaving persistence at 0.50. Compare the height at X = −300 with the highest point anywhere on the line.

The original column drops four blocks. Elsewhere on this same slice the new highest point reaches 76. To find out how both can happen, start with one number.

## 2. Fold a hill into a ridge

Imagine tracing a smooth rise from 0 to 1. Fold the second half back down. Now the midpoint is the crest. This is the operation in [Geography.broad](../../voxel-core/src/main/java/dev/jayms/net/Geography.java#L95-L100).

```java
double ridge = 1 - Math.abs(2 * n - 1);
```

| Noise n | 0 | 0.25 | 0.50 | 0.75 | 1 |
| --- | --- | --- | --- | --- | --- |
| Folded ridge | 0 | 0.5 | 1 | 0.5 | 0 |
| Signed detail | −1 | 0 | +1 | 0 | −1 |

V3 takes that folded value, subtracts 0.52, divides by 0.48, then applies a smooth curve. The result is a **mask**, a weight from 0 to 1. A folded value of 0.52 or less gets no mountain contribution. At 0.76 the weight is 0.5, so the mountain contributes 19 of its possible 38 blocks. At 1 the weight reaches 1.

The lab reuses this mask to keep detail concentrated on the original ridges. It also converts each **new** folded value to signed detail using `2 * ridge - 1`. Positive values raise the ground. Negative values cut notches.

## 3. Repeat at smaller scales

An **octave** here samples a similar pattern at twice the frequency. Halving the grid spacing fits twice as many intervals into the same distance. Repeating that idea at several scales gives us fractal detail. We stop after four extra layers because we are working with discrete blocks.

**Persistence** controls amplitude. With 0.5 persistence, each new layer has half the vertical reach of the last. At full mask the first extra layer can move a column eight blocks in either direction.

| Layer | Grid spacing in blocks | Maximum change at 0.50 persistence |
| --- | ---: | ---: |
| V3 ridge | 290 | Already in the ground |
| Extra 1 | 145 | ±8 |
| Extra 2 | 72.5 | ±4 |
| Extra 3 | 36.25 | ±2 |
| Extra 4 | 18.125 | ±1 |

Each band uses its own salt to vary the pattern. The original band uses 43, followed by 44 through 47. [RidgeLab.java](RidgeLab.java) samples the game's noise function directly. Its height calculation is:

```java
double detail = 0;
for (int i = 1; i <= layers; i++) {
    detail += Math.pow(persistence, i - 1) * (2 * fold(n[i]) - 1);
}
return (int) Math.round(ground + 8 * mask(n[0]) * detail);
```

The original ground already includes the broad ridge. Adding that ridge a second time would inflate the range. We apply only the extra detail and round once so fractions from different layers can add up to a block.

## 4. Check one column by hand

Reset the lab. At X = −300, the original noise is about 0.5002, so the mask is almost 1. The first extra noise value is about 0.1884. Folding gives 0.3768. Scaling to the signed range gives −0.2464. Multiply by eight for a change of about −1.97 blocks.

The next two layers contribute about −0.71 and −1.03. Together they take the ground from 64 to about 60.29, which rounds to 60. Move the inspection slider to check a different point. Can you find two layers that pull in opposite directions?

## 5. Decide how much detail to keep

These results cover X = −800 through 800 at Z = −728, with three extra layers and persistence 0.50. Total rise and fall is the sum of absolute height changes between neighbouring columns.

| Seed | Highest Y | Total rise and fall | Columns changed |
| --- | --- | --- | ---: |
| 748291 | 64 → 76 | 102 → 295 | 1,469 of 1,601 |
| 748292 | 62 → 72 | 229 → 289 | 911 of 1,601 |

**Try a controlled comparison.** With just one extra layer, move persistence from 0 to 0.80. Nothing changes because the first layer always has weight 1. Now enable four layers and repeat. At zero persistence only the first extra layer survives. Choose the lowest persistence that gives you distinct crests on both seeds.

A higher total can also mean more stair steps. A single profile cannot establish whether a slope is climbable, or whether the range looks good from above. This experiment offsets the finished ground in a dry sample area. It does not regenerate climate, rivers, caves or world saves.

**Next question.** What if the crest looks good from the side but too straight on a map? In Lesson 03 we will explore bending the sampling coordinates with domain warping.

[Continue to Lesson 03 · Domain warping](03-domain-warping.md)
