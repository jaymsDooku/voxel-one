# Lesson 09 · Where did the snow go?

[Roadmap](README.md) · [Build the materials lab](README.md#build-the-materials-lab)

You’re standing on snow at X = −72, Z = −584. Walk across the valley and look back. A tan square fills the spot where you stood. Did the snow melt?

![Two overhead maps of the same V4 hillside. A mostly snowy patch outlined in orange becomes a single sand face at a cell width of eight blocks.](materials-comparison.png)

Both maps use seed 748291. Time stands still. The orange square encloses the same 64 columns in each view. The small dot explains the colour change.

## 1 · From a hillside to a coloured face

A **zone** describes the local environment. A **material** tells us what a block is made of. A **face** is one flat side the renderer can draw. Trace the distinction through this hillside.

1. [AlpineLandscape](https://github.com/jaymsDooku/voxel-one/blob/304df788c60579e182687a111574e2cc0b358f07/voxel-core/src/main/java/dev/jayms/net/AlpineLandscape.java#L133-L158) checks for bare terrain before applying the snowline and treeline tests. An exposed strip of rock can interrupt a snowfield.
2. [Terrain.block](https://github.com/jaymsDooku/voxel-one/blob/304df788c60579e182687a111574e2cc0b358f07/voxel-core/src/main/java/dev/jayms/net/Terrain.java#L165-L181) chooses a block at the surface. Loose rocky slopes called scree can have stone or sand on top. Here every grass block belongs to the meadow zone.
3. [DistantTerrainMesher](https://github.com/jaymsDooku/voxel-one/blob/304df788c60579e182687a111574e2cc0b358f07/voxel-core/src/main/java/dev/jayms/DistantTerrainMesher.java#L119-L139) builds a mesh, a collection of faces. It gives each corner a position, a direction facing outwards and a colour from [Blocks](https://github.com/jaymsDooku/voxel-one/blob/304df788c60579e182687a111574e2cc0b358f07/voxel-core/src/main/java/dev/jayms/net/Blocks.java#L28-L39). The direction helps lighting distinguish a horizontal top from a vertical wall.

[MaterialsLab.java](MaterialsLab.java) reads 32 × 32 surface blocks from X = −96 through −65 and Z = −608 through −577. There are 200 meadow grass, 323 stone, 494 snow and seven sand blocks.

## 2 · How much ground can one face cover?

A distant tree or ledge might occupy only a few pixels. A game can save work by drawing larger, simpler shapes as the view changes. This is called **level of detail**, or LOD.

The [distant mesh](https://github.com/jaymsDooku/voxel-one/blob/304df788c60579e182687a111574e2cc0b358f07/voxel-core/src/main/java/dev/jayms/DistantTerrainMesher.java#L45-L77) divides a tile into 16 × 16 cells. A cell of width eight spans eight columns along X and eight along Z. One sample supplies the height and material for the entire top face.

    sample X = smallest X in cell + floor(width / 2)
    sample Z = smallest Z in cell + floor(width / 2)

The floor operation rounds down. At width one the offset is zero. At width eight the offset is four. Since an even square has four central blocks, the exact choice matters.

## 3 · Solve the sand puzzle

Open the lab and select **Sand patch**. The cell begins at X = −72, Z = −584. Add four to each coordinate. The dot lands at X = −68, Z = −580. The block at Y = 136 there is sand.

| Inside the outline | Up close | Shown at width 8 |
| --- | ---: | ---: |
| Snow | 51 | 0 |
| Stone | 10 | 0 |
| Meadow grass | 1 | 0 |
| Sand | 2 | 64 |

Only two columns agree with the distant face. The other **64 − 2 = 62** change appearance. Choosing the most common material would give snow and only 13 differences here. That alternative would need information about more blocks. It could also erase a narrow stripe of rock.

## 4 · Can a meadow disappear?

Select **Meadow edge**. The outline contains 31 grass, 28 snow and five stone blocks. The dot falls on grass. Predict how many columns change appearance. Then set **Cell width** to 16. Can you still see the meadow anywhere on the distance map?

**Check your answer.** At width eight, 28 + 5 = 33 columns inside this cell turn green. At width 16, only four samples cover the whole map. Two hit stone and two hit snow. All 200 meadow columns still exist underfoot.

Try width four. Across the map, snow now covers 496 positions, just two more than the original 494. Does that mean the boundaries are accurate?

| Width in blocks | Top faces over this area | Columns showing a different material |
| ---: | ---: | ---: |
| 1 | 1,024 | 0 |
| 2 | 256 | 136 |
| 4 | 64 | 197 |
| 8 | 16 | 349 |
| 16 | 4 | 534 |

At width four, 197 positions differ across all materials. Snow gained along one edge can cancel snow lost elsewhere in the total. To check a transition, compare the same locations side by side.

## 5 · What can these maps tell us?

The lab reproduces the sampling rule on unedited V4 ground. It draws flat overhead colours and lets you choose the cell width. Actual play also involves camera angle, lighting, side faces, vegetation and automatic tile selection. These maps cannot tell us exactly when the tan square will appear on screen.

Doubling the width quarters the number of top faces over a fixed area. Side walls and other work still cost time. **Next lesson** we’ll measure generation cost and check whether sampling the terrain in a different order changes the result.
