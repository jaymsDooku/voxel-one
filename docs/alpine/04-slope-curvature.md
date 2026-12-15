# Lesson 04 · How can a summit be almost flat?

[Roadmap](README.md) · [Build the slope lab](README.md#build-the-slope-lab)

Stand on top of a rounded hill. You may be able to balance a cup on the ground at your feet even though the land falls away in every direction. How could Voxel One tell that spot apart from a level meadow?

![Slope angle and signed curvature on the same V3 mountainside. The ring marks the crest and the four dots mark its neighbours.](slope-comparison.png)

**Read the maps.** Follow the diagonal river valley from lower left to upper right. The bright bands on the left are steep banks. On the right, blue marks ground that bends up around a low point, while orange marks ground that bends down around a high point. The dark area on the slope map at the white ring is a crest.

Lesson 03 isolated a ridge pattern. Today we measure the finished V3 ground **before player edits**, including the beds of rivers. We will use five heights to answer two different questions. How steep is the ground? Which way does it bend?

## 1. Take five measurements

Open the slope lab. Choose **Crest** and set the radius to **8 blocks**. Our centre is X = 209, Z = 108 on seed 748291. Move eight blocks in each compass direction and record the height there. North means decreasing Z.

| Position | West | East | North | South | Centre |
| --- | ---: | ---: | ---: | ---: | ---: |
| Ground Y | 54 | 55 | 52 | 52 | 57 |

The centre sits above all four neighbours. Before reading on, predict which pair of opposite points will give the steeper slope.

## 2. Slope measures the tilt

Imagine laying a straight board between west and east. The east end is one block higher. The ends are **16 blocks apart** because each is eight blocks from the centre. The board rises 1/16 of a block per horizontal block. The north–south board is level.

These two signed rates make a **gradient**. They tell us the uphill direction and how steep the rise is. We combine them using the same rule that gives the length of a right triangle's diagonal.

```java
double dx = (east - west) / (2.0 * r);
double dz = (south - north) / (2.0 * r);
double grade = Math.hypot(dx, dz);
double degrees = Math.toDegrees(Math.atan(grade));
```

At the crest the grade is 0.0625, or a 6.25% rise. That corresponds to **3.6°**. A grade of 1 would mean one block up per block across, or 45°. The angle assumes equal horizontal and vertical block sizes.

Now choose **Steep bank**. The X difference is −14 and the Z difference is −30. The combined grade is about 2.07, or **64.2°**. The minus signs tell us the ground falls towards increasing X and Z.

## 3. Curvature measures the bend

The board between opposite neighbours misses the height under your feet. Put the centre back into the calculation. Compare the sum of the four neighbours with four times the centre height.

```java
double bend = (west + east + north + south - 4.0 * centre) / (r * r);
```

This is a **discrete Laplacian**, a simple estimate of net bending along the two axes. The squared radius accounts for the spacing of the samples. Its units here are inverse blocks.

- **Negative** means the centre is higher than the average of its neighbours. Look for a crest or shoulder.
- **Positive** means the centre is lower. Look for a hollow or the foot of a slope.
- **Zero** means the centre matches the average. A flat plain, a tilted plane and a saddle can all give zero.

At the crest the calculation is (54 + 55 + 52 + 52 − 4 × 57) / 64 = **−0.234375**. The centre stands 3.75 blocks above the neighbouring average, even though its measured tilt is small.

**Try a saddle on paper.** Set centre Y to 40, west and east to 44, north and south to 36. The two axes bend in opposite directions. Both slope and net bend are zero. Inspecting the separate axes reveals what the combined numbers hide.

## 4. Read one mountainside

Keep radius 8 and select each landmark. These values come from the same 193 × 193 patch.

| Landmark | X, Z | Slope | Net bend | Interpretation |
| --- | --- | ---: | ---: | --- |
| Crest | 209, 108 | 3.6° | −0.2344 | A rounded high point |
| Steep bank | 205, 49 | 64.2° | 0.0000 | A steep face with little net bend |
| Hollow | 284, 19 | 0.0° | +0.2813 | A riverbed below the water |
| Footslope | 265, 19 | 37.3° | +0.1094 | A possible place for loose rock to collect |
| Flat | 210, 19 | 0.0° | 0.0000 | All five samples have equal height |

**Change just the radius.** At the crest, try 1, 8 and 16. The measured angles are about 26.6°, 3.6° and 17.8°. A one-block step dominates the smallest span. The largest span reaches beyond the rounded top. The terrain never changed. Compare the numbers as well as the colours because the bend legend rescales with radius.

## 5. Decide where rock belongs

V3 already [measures slope with a two-block radius](../../voxel-core/src/main/java/dev/jayms/net/Geography.java#L117-L137) on the underlying terrain **before** carving channels or rounding to whole blocks. It uses that slope to vary fine detail. The [rock exposure rule](../../voxel-core/src/main/java/dev/jayms/net/Geography.java#L188-L196) also checks for a quarry or a grade above 0.55 together with height above 40. A steep bank carved later can therefore look cliff-like in this lab without triggering the game's exposed-rock rule.

Scree is loose rock that collects below a rock face. The footslope is a **candidate** because it bends upward beneath steeper ground. To place scree convincingly we would also need a source of rock uphill, a downhill route and a check for water. The submerged hollow shows why a positive bend by itself is a poor placement rule.

**Your design exercise.** Choose a radius for detecting individual block steps and another for identifying broad shoulders. Test both on the bank and the crest. Which feature would a single slope cutoff miss? Which would a single curvature cutoff miss?

The lab only reads terrain. It adds no cliff or scree generation to the game.

**Next lesson.** We will combine elevation and climate to examine where the alpine snowline should begin.

[Continue to Lesson 05 · Climate and the snowline](05-climate-snowline.md)
