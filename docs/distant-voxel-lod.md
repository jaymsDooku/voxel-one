# Sparse volume LOD

The distant mesh worker supplements the 16×16 heightfield at tile steps 1, 2, 4 and 8. Open F3 and look for **Bricks** to see how many 8³ bricks the selected tiles contain. **Nodes 1/2/4/8** counts occupied cubes in the cut by edge length, before faces merge. **Mixed splits** counts descents into nonuniform nodes. **Volume fallbacks** counts rejected groups or an aborted candidate search.

## Finding and sampling geometry

The worker reads ordered edits from the 32×32 spatial buckets before the structure pass reduces columns to runs. Each aligned 8×8 footprint owns a set of vertical layers. Floating structures only need their edited layers. An edit at or below ground can require every layer from the lowest affected brick to the surface. Flat surface paint alone uses the existing surface path.

At steps 1–4 the worker also checks the height halo for rises of at least six blocks. It probes up to 64 positions per tile, from six to sixteen blocks below the high surface and above the low side. Generated air under a solid lip seeds a volume. This bounded search can miss narrow openings and hidden caverns.

A brick stores 512 leaf materials and 64, 8 and 1 parents. Each parent records which of its eight XYZ children are occupied. Child material votes are weighted by occupied leaf count. Ties go to the material reaching the final weight first. Uniform nodes collapse immediately. Mixed nodes descend to the tile step, then keep the representative material when at least half the cube is solid. Authored edits, underground air, roofs over gaps and lines with multiple occupancy transitions force mixed nodes to descend to preserve shape. Generated terrain cells use their representative top material. Ordered fractional edits replay against the original cell and retain exact octants.

## Ownership and limits

The selected nodes fill an 8³ scratch grid. Each of six face directions merges adjacent exposed cells of one material into rectangles. Neighbour tests read selected bricks within the tile and full edits across tile seams. Water-bearing ground falls back to the surface path. Generated foliage stays with the forest pass. Ground replacements lower the heightfield and its skirts to the brick floor only after staging the faces. This leaves elevated-only groups on their original ground. Geometry enters the ordinary mesh before skirts and uses the existing material, caster, fade, visibility and memory accounting paths.

The worker scans at most 32,768 edit records for candidates and samples at most 48 bricks (24,576 leaves). Staged geometry is limited to 2,048 extra quads including fractional boxes. Overflow drops complete footprints and recomputes exposed faces before committing. Rejected groups and coarser tiles retain the prior surface and structure limits, so deep openings can disappear there.

Run `mvn -pl voxel-core -am test -Dtest=DistantVolumeTest -Dsurefire.failIfNoSpecifiedTests=false` for direct indexed face checks, including a shaft into the seeded V3 and V6 cave, a cliff exposure, a suspended arch, negative seams and both geometry limits.
