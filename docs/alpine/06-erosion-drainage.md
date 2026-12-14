# Lesson 06 · Where does a raindrop go?

[Roadmap](README.md) · [Build the drainage lab](README.md#build-the-drainage-lab)

Stand on the steep bank from Lesson 04 at X = 205, Z = 49. Rain lands on the ground. You can see a river downhill, but will a drop following the steepest descent actually reach it?

![A gold runoff path descends from the high ledge to the blue V3 river. A linked profile marks the largest drop and shows the experimental cut.](drainage-comparison.png)

**Read the map.** Blue is water already present in Voxel One. Turquoise marks locations where at least 25 units of simulated runoff meet. Gold traces the selected drop. The graph follows that path from its source to its endpoint. The image shows **High ledge** with **Cross flats** selected.

## 1. Follow the river V3 already makes

[Geography builds a drainage graph](../../voxel-core/src/main/java/dev/jayms/net/Geography.java#L34-L54) from a main river and four tributaries. The main river has a node every 64 blocks along Z. Its level falls from 24 to 14 over 832 blocks. Seeded noise moves its bends sideways. Each pair of connected nodes defines a river segment called a reach.

To shape a column, [the generator finds the nearest reach](../../voxel-core/src/main/java/dev/jayms/net/Geography.java#L140-L158). It interpolates the local water level between the endpoints, lowers nearby ground towards a floodplain and cuts a bed along the centre. In the fully weighted part of the valley, the target bed at the centre is three blocks below the local water level. Already lower ground stays lower.

So the existing river helps decide the shape of the valley. Our experiment asks the reverse question. Given the finished terrain, where would rainfall collect?

## 2. Choose a downhill neighbour

In the lab, choose **Steep bank** and **Downhill only**. Starting at each dry column, inspect its eight surrounding columns. This approach is often called D8 routing.

Use the slope calculation from Lesson 04, this time in the direction of each possible step. Here we take downhill as positive.

```java
double grade = (height[i] - Math.max(water[j], height[j])) / Math.hypot(dx, dz);
```

A straight step travels one block. A diagonal step travels √2 blocks. Given a two-block drop in either direction, the straight step wins because 2 is greater than 2/√2. The water surface counts as the destination height when a neighbour is submerged.

The drop takes the steepest positive grade. Ties go to the first neighbour scanned, from north to south and west to east. This deterministic choice can produce parallel streaks in the map. If there is no lower neighbour, the drop stops.

**Try it.** The bank route descends 21 blocks in 11 steps and stops at (211, 60). The river is close, but the ground has become level.

## 3. Cross a flat without going uphill

Switch to **Cross flats**. The route now takes 16 steps, falls 23 blocks and reaches water at (213, 65). The terrain did not change.

Voxel heights are whole numbers. A gentle slope can become a staircase of level shelves. To find an exit, [DrainageLab.java](DrainageLab.java) works backwards from cells that already drain, plus water and boundary cells. It visits their equal-height neighbours, then the next ring of neighbours. This is a breadth-first search.

Each newly visited cell points towards an earlier one. That gives a shortest route in **steps** across the flat and prevents loops. A completely enclosed depression without an equal-height exit would still trap water. Real rain could fill it and spill over. This lab does not fill depressions.

## 4. Turn individual paths into streams

Give every dry column one unit of rain. Pass each column's total to its downstream neighbour only after all its upstream neighbours have contributed. If two branches bring 8 and 12 units into a dry column, it forwards **21** units including its own rain.

| Destination | Downhill only | Cross flats |
| --- | ---: | ---: |
| Reached V3 water | 0 | 11,758 |
| Reached the map edge | 851 | 24,027 |
| Stopped inland | 34,934 | 0 |
| Total rain | 35,785 | 35,785 |

Each column of totals must balance. A drop can pass through many cells, so summing every cell's flow would count it repeatedly. The lab sums only endpoints.

The map covers 193 × 193 columns on seed 748291. A boundary cell ends the calculation, even if a lower neighbour lies inside the map. **Reached the edge** means we have stopped tracking the rain. We cannot infer its eventual destination. Select **Crest** to trace a 113-step example.

## 5. Test a simple erosion rule

Drainage moves water. Erosion removes material. For a first experiment, let a steeper slope and more upstream runoff produce a deeper cut. We use a simplified rule inspired by stream power.

```text
grade = drop / horizontal distance
cut = min(drop, strength × grade × √(runoff / 100))
```

The 100 is a scaling choice for this exercise. The square root means four times the runoff doubles the proposed cut at the same grade. The cap keeps a column from being cut below its downstream neighbour's original surface. These are illustrative fractional blocks per pass, without a physical time scale.

Choose **High ledge**, **Cross flats** and **Find largest drop**. At step 15, the path runs diagonally from (224, 36) to (225, 37). It falls from Y = 45 to 41 and carries 25 units.

- Grade is 4 / √2, about 2.83.
- The runoff factor is √(25 / 100), or 0.5.
- At strength 1, the cut is about 1.41 blocks. The trial surface reaches Y = 43.59.

Move **Cut strength** to zero and back to one. The gold route stays fixed. Only the trial profile changes. The lab applies one cut to the original path. It does not reroute runoff, carry sediment, deposit it downstream or modify a save.

## 6. Would that drop make a waterfall?

A four-block step gives us a place to investigate. Does water actually reach the ledge? Does it flow often enough to sustain a fall? Is there a sharp lip and space below it? The lab supplies a drop and a contributing area under uniform rain. It cannot establish a persistent waterfall. In fact, **Downhill only** strands this same starting point before its first step.

**Design exercise.** Compare High ledge and Steep bank. Find the biggest drop on each, then move the step slider to look for the deepest cut. Do they coincide?

**Check your answer.** On Steep bank, the three-block diagonal drop at (207, 51) carries five units and cuts about 0.47 blocks. The two-block straight drop at (209, 54) carries 28 units and cuts about 1.06 blocks. The smaller drop cuts deeper because more water reaches it and the step is shorter.

**Next lesson.** We will combine slope, climate and drainage to explore where alpine trees could grow.
