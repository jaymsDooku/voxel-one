# Lesson 01 · Why does a mountain stay put when the seed changes?

[Roadmap](README.md) · [Build the offline experiment](README.md#build-the-interactive-guide)

Imagine standing at X = 210, Z = −72. X and Z locate you on the map. Y measures height. All the blocks stacked at that X and Z form a **column**. Our first question is how the game chooses its ground height. The second is why two columns of equal height can have different surfaces.

## 1. Predict the result

In the guide, select **Starting valley** and leave the snow controls at their defaults. The coloured edge shows the selected seed. The dashed line shows the other seed. Switch from 748291 to 748292. Repeat with **High ridge**. Before looking below, predict whether both peaks will move by the same amount.

| Profile at the selected point | X | Z | Ground Y at 748291 | Ground Y at 748292 |
| --- | ---: | ---: | ---: | ---: |
| Starting valley | 210 | −72 | 64 | 64 |
| High ridge | −300 | −728 | 64 | 52 |
| Cold coast | 181 | 232 | 15 | 31 |

These are V3 samples before player edits. The plot stretches the vertical axis to make small changes visible. Compare heights numerically when judging gradients.

## 2. Make one smooth hill

Read [Geography.value, noise, curve and mix](../../voxel-core/src/main/java/dev/jayms/net/Geography.java#L60-L87). The seed and integer grid coordinates produce a repeatable number between zero and one. A further number called a salt gives separate patterns to different inputs such as temperature and relief. Nothing needs to remember which chunk was generated first.

Suppose two neighbouring grid points have values 0.2 and 0.8. To fill the space between them, compute how far along the interval you are, from 0 to 1. Call this distance `t`.

```java
double weight = t * t * (3 - 2 * t);
double value = 0.2 + (0.8 - 0.2) * weight;
```

At a quarter of the way across, the weight is 0.15625 and the value is 0.29375. Halfway across, the value is 0.5. The curve flattens at either end so adjacent intervals meet smoothly. In two dimensions the game blends two pairs of corners along X, then blends those results along Z.

**Try it on paper.** At X = 45, dividing X by 180 puts you a quarter of the way to the next grid point. Dividing by 90 puts you halfway there. Smaller divisors fit more changes into the same distance. Multiplying the output instead changes how tall those variations are.

## 3. Find the part that stays fixed

[Geography.valleyMacro and broad](../../voxel-core/src/main/java/dev/jayms/net/Geography.java#L89-L100) use different recipes.

- **Starting valley.** Begin at Y = 26. Add up to two blocks of noise in either direction. Add a pair of rounded hills centred at X = ±210. A pass lowers them near Z = 160.
- **Wider world.** A slow pattern sampled at scale 950 raises the land. A second pattern at scale 290 is folded into ridges using `1 - abs(2 * noise - 1)`. Values of 0, 0.5 and 1 become 0, 1 and 0. The middle of the noise range becomes the crest. A smooth threshold then scales the ridge contribution up to 38 blocks.

At X = 210 the valley hill weight is 1. At Z = −72 the pass has almost no effect. The starting estimate is therefore 26 + 39 = 65, plus the small noise term. The two seeds happen to round down to 64 here. Nearby values need not match.

[Geography.sample](../../voxel-core/src/main/java/dev/jayms/net/Geography.java#L117-L196) blends these recipes as the larger of |X| and |Z| goes from 400 to 580. It adds detail on slopes, shapes riverbeds and the settlement terrace, and later shapes the ocean floor. Only then does it return an integer ground height. The far ridge at Z = −728 is outside the blend.

## 4. Separate mountain shape from snow cover

[Terrain.sampleColumn](../../voxel-core/src/main/java/dev/jayms/net/Terrain.java#L93-L105) tests temperature first. Below 0.28 the biome is Snowy Mountains. Otherwise it checks for desert, then forest, then plains. Each nine blocks above height 40 subtracts 0.10 from regional temperature before clamping. This cooling uses the height **before** ocean shaping, so final coastal elevation alone cannot explain the temperature.

At seed 748291 the low coast measures 0.2790 and the high ridge measures 0.2806. The coast gets snow and the ridge gets grass. [Terrain.block](../../voxel-core/src/main/java/dev/jayms/net/Terrain.java#L123-L170) can also expose stone in a snowy biome. The guide samples the ground block and draws water above it where applicable.

**Experiment.** Keep seed 748291. On Cold coast, set the experimental minimum height to 40. On High ridge, keep that minimum and increase the cutoff to 0.30. Reset the controls when finished.

| Slice | Dry snow columns in V3 | With the indicated experiment |
| --- | ---: | ---: |
| Cold coast, cutoff 0.28 | 76 | 0 |
| High ridge, cutoff 0.30 | 387 | 418 |

The controls reclassify the sampled columns in the browser. They leave the height profile fixed. Counts cover each 1,601-column slice only.

**Ready for Lesson 02?** Explain why raising the temperature cutoff can increase snow cover without sharpening a single peak. Then sketch what the folded ridge function would look like if a second, smaller ridge pattern were added. That sketch is our first hypothesis for improving the silhouette.

[Continue to Lesson 02 · Ridged noise and fractals](02-ridged-noise.md)
