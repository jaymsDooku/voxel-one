# Lesson 08 · Where does the snow stay?

[Roadmap](README.md) · [Build the snow lab](README.md#build-the-snow-lab)

Stand on a ridge at Y = 210. Eight blocks east, the ground drops to Y = 200. Both sites are white in Voxel One. If you returned at the end of summer, which one would still have snow?

![V4 ridge with white snow blocks above a dashed snowline. After five simulated winters, seven columns east of the crest each hold three units of snow.](snow-comparison.png)

**Read the two panels separately.** The upper profile comes from V4. White marks actual snow blocks. The lower bars are a teaching experiment. They show how much snow could survive if wind moved some of each winter’s snowfall before summer melt.

## 1 · What does a white block tell us?

In Lesson 07 we followed the treeline. Keep climbing and you meet another local boundary, the **snowline**. For seed 748291, V4 selects autumn. Its season remains fixed for the life of the world.

[AlpineLandscape](https://github.com/jaymsDooku/voxel-one/blob/304df788c60579e182687a111574e2cc0b358f07/voxel-core/src/main/java/dev/jayms/net/AlpineLandscape.java#L133-L158) computes the threshold in blocks.

```text
snowline = 84 + 65 × warmth − 12 × moisture + season offset
```

Warmer sites need more height to qualify. Wetter sites qualify lower down. The autumn offset adds eight blocks. At X = 48, Z = −480 the threshold is Y ≈ 126.11. The crest clears it by nearly 84 blocks.

V4 classifies qualifying ground as **nival**, the high snow zone. Water, cliffs and scree can take priority. [Terrain](https://github.com/jaymsDooku/voxel-one/blob/304df788c60579e182687a111574e2cc0b358f07/voxel-core/src/main/java/dev/jayms/net/Terrain.java#L165-L181) then chooses the surface block, including a separate riverbed rule. A snow block tells us the surface material. It carries no record of last winter’s depth.

## 2 · Move snow across a crest

Wind can lift loose snow on an exposed ridge. When air slows on the sheltered side, called the **lee**, some snow settles. A drift can therefore grow below a nearly bare summit.

The lab takes a slice from X = −16 to 112 at Z = −480. [SnowLab.java](SnowLab.java) checks all 129 ground columns against the game. Exactly 96 have snow. Give each of those columns one unit of fresh snow per winter. A unit represents relative mass per column, with no conversion to metres.

To keep the experiment easy to inspect, use three rules.

1. Call a snowy column exposed if it rises at least four blocks above **both** neighbours eight blocks away. Skip the edges where either neighbour is missing.
2. Move the selected fraction of its fresh snow eight blocks downwind if the destination also has V4 snow. Subtract and add the same amount. All transfers happen together.
3. Melt up to the selected summer allowance at each column. Carry the remainder into the next winter.

This narrow model keeps the original snow footprint fixed. Real wind can deposit snow on previously bare ground, and shelter depends on terrain in more than one direction.

## 3 · Do the arithmetic before moving the slider

Start with wind blowing east, 60% transfer and one unit of summer melt. The crest at X = 48 sends 0.60 units to X = 56. Follow just those two columns through one year.

| Site | Fresh | Drift | Before melt | Melted | Left |
| --- | ---: | ---: | ---: | ---: | ---: |
| Crest, X = 48 | 1.00 | −0.60 | 0.40 | 0.40 | 0.00 |
| Lee, X = 56 | 1.00 | +0.60 | 1.60 | 1.00 | 0.60 |

The pair started with two units. After drifting it still has two. The difference comes in summer, when the crest runs out of snow before it can use its full melt allowance.

```text
end of summer = max(0, previous snow + fresh snow + net drift − melt allowance)
```

After five identical years the sheltered site holds 5 × 0.60 = **3 units**. Across the entire section, 480 units fell, 459 melted and 21 remain. Wind changed where snow survived without creating any.

## 4 · Can you move the snowfield?

Select **East face**. Reverse the wind to **East → West** and keep all other settings fixed. Predict the value at X = 56, then select **West face** at X = 40.

**Check your answer.** The eastern site now receives only its own snowfall and ends summer empty. The western site keeps three units after five years. The white V4 surface above stays the same.

Now set wind transfer to **0%**. Every snowy site breaks even. Reduce summer melt to **0.80**. Each of the 96 sites keeps 0.20 per year, so the section retains 96 units after five years. This separates the effect of a cooler summer from that of a stronger wind.

## 5 · When does a snowfield become a glacier?

A **persistent snowfield** survives successive summers. Buried snow can compact into granular firn and eventually dense ice. A **glacier** is a mass of ice that flows under its own weight. Ice can move downhill into warmer ground even where each summer removes more snow than winter brings.

Our seven blue bars identify a place where snow could build up. The lab has no compaction, ice thickness, downhill ice motion or changing weather. It cannot tell us whether a glacier will form. A useful next experiment would track how much ice crosses from one column into the next and verify that the mass leaving one arrives in the other.

**Next lesson.** Look at how snow, meadow and exposed rock meet, both underfoot and from the opposite side of the valley.
