# Lesson 07 · Where does the forest end?

[Roadmap](README.md) · [Build the vegetation lab](README.md#build-the-vegetation-lab)

Two hikers stop at Y = 80 on sunny slopes. One stands beside a trunk. The other sees open ground. Both are below the local treeline. What decided which site grew a tree?

![Share of candidate sites with trunks by height. At Y 70–79 the sunward side leads 6.3% to 4.6%. At Y 80–89 the shaded side leads 1.3% to 0.7%.](vegetation-comparison.png)

Lessons 01–06 explored V3 and experimental changes. Here we switch to **Terrain V4**, available when creating a world with `--terrain-version 4`. The lab reads actual wood blocks from seed 748291. We count trunk bases because a single crown can spread leaves across many columns. V4 uses generic wood and leaves for these trees. You can treat them as stand-ins when designing pine distribution.

## 1 · Give each tree a place to try

Imagine laying graph paper over the mountain. Each square covers 12 × 12 blocks. [Terrain.block](https://github.com/jaymsDooku/voxel-one/blob/304df788c60579e182687a111574e2cc0b358f07/voxel-core/src/main/java/dev/jayms/net/Terrain.java#L185-L204) picks one candidate inside each square. Two numbers derived from the seed and square coordinates move that point along X and Z. This avoids regular rows and keeps the same locations when a chunk reloads.

One trunk per square gives an upper bound of one per 144 blocks of ground area. If 25 of 100 candidates grow, that is one trunk per 576 blocks on average. This is why a percentage of candidates tells us something about forest density.

## 2 · Find the local treeline

The treeline is the local elevation at which tree chance reaches zero. It bends across the mountain. Trace [AlpineLandscape](https://github.com/jaymsDooku/voxel-one/blob/304df788c60579e182687a111574e2cc0b358f07/voxel-core/src/main/java/dev/jayms/net/AlpineLandscape.java#L114-L158) from sunlight to tree chance.

- **Aspect** means which way the slope faces. In V4 the sun is toward +Z. When height falls as Z increases, the slope faces the sun. The lab groups sites with height gradient dz ≤ −0.1 as sunward and dz ≥ 0.1 as shaded. It leaves the middle out of this comparison.
- **Warmth and moisture** raise the potential treeline. Steep regional slopes lower it. Local noise breaks up the boundary. The result must stay at least eight blocks below the snowline.
- **Headroom** is treeline minus ground height. As you climb the final 22 blocks below the line, trees thin out. Farther down, additional headroom stops helping.

Try a controlled example. Keep moisture, slopes, local noise and regional climate fixed. Raising sunlight from 0.6 to 0.9 adds 0.18 × 0.3 = 0.054 to warmth. Both treeline formulas include 65 × warmth, so the local limit rises by about **3.51 blocks**. Real slopes change several inputs together.

## 3 · Turn a suitable site into a trunk

For eligible forest sites, V4 multiplies three factors. Each ranges from zero to one.

```text
height factor   = smooth((treeline − ground Y) / 22)
moisture factor = smooth((moisture − 0.29) / 0.28)
slope factor    = smooth((1.2 − local slope) / 0.8)
chance          = 0.84 × height factor × moisture factor × slope factor
```

Clamp the input to the interval from 0 to 1, then compute `smooth(t) = t² × (3 − 2t)`. Eleven blocks below the line, the height factor is 0.5. Even with ideal moisture and slope, chance is only 0.42. Water, settlements, exposed rock and unsuitable biomes can rule a site out entirely.

The last step uses a third seeded number, the **roll**. A trunk grows when the site passes the checks and the roll is at most the chance. Press **Compare Y=80** twice to visit these two candidates.

| X, Z | Treeline | Chance | Roll | Result |
| --- | ---: | ---: | ---: | --- |
| −544, −747 | 93.84 | 0.5792 | 0.2002 | Trunk |
| 231, −449 | 95.38 | 0.2892 | 0.7393 | Open |

The second site has more headroom, but its moisture is only 0.42. Its roll also exceeds its chance. Reloading the world repeats that decision.

## 4 · Test your prediction

Select **Y 70–79**. At the original setting, 15 of 238 sunward sites and 8 of 175 shaded sites grew trunks. Predict what happens at **0.50×**. Will exactly half the trees disappear?

**Check your answer.** Five sunward and four shaded trees remain. Each candidate keeps its roll. Halving the chance removes only those whose rolls now exceed the threshold. Press **Reset to V4** to recover the recorded result.

Now select **Y 80–89**. The sunward mean treeline is higher, yet only two sunward trees grew compared with three shaded trees. With so few trunks, a single roll matters. Comparing different places also mixes moisture, rock and slope effects. Avoid concluding that shade improves growth from this band alone.

[VegetationLab.java](VegetationLab.java) checks all 9,216 candidate sites against V4 blocks before exporting the lab. The chart displays a subset by elevation and aspect. Changing the multiplier is a local experiment and leaves the world untouched.

**Next lesson.** Follow the mountain above the trees and investigate where wind removes snow and where it collects.
