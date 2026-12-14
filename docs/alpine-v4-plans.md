# Alpine generator V4 implementation order

Use a separate seed-based generator for V4. Preserve V1–3 sampling and fixed V4
defaults for persisted worlds. Keep all calculations in world coordinates. Each
step lists the intended change and how to check it.

## Relief

1. Large vertical ranges. Reserve room above summits for trees and players, extend
   streaming and validation limits, and sample peaks above the old ceiling.
2. Multi-octave ridges. Combine normalized folded noise bands and check that
   additional octaves change the profile.
3. Persistence. Validate the amplitude ratio and compare low and high settings.
4. Lacunarity. Validate the frequency ratio and compare scales at a fixed seed.
5. Fractal detail. Modulate fine relief by the parent range so lowlands remain
   passable. Check local variation on a mountain transect.
6. Coordinate distortion. Generate independent horizontal offsets and check
   repeatability and independence.
7. Warped ranges. Sample the range envelope and ridges at displaced coordinates.
   Compare against unwarped relief.
8. Multi-scale warp. Cascade coarse and fine displacements and test the fine
   contribution independently.
9. Warp strength. Bound displacement in blocks and test the zero setting.

## Landforms

10. Curvature. Estimate signed second differences on the displaced surface and
    test opposite signs on synthetic valleys and crests.
11. Ridge and hollow classification. Threshold curvature with a neutral band.
    Check that all classes occur.
12. Scree. Place loose stone and sand on steep debris slopes below rock faces.
    Verify actual surface blocks.
13. Multi-scale slopes. Compare near and regional gradients and verify a planar
    incline gives the same result at both scales.
14. Geological cliffs. Use rock resistance and slope to shape scarps and expose
    stone. Check cliff geometry and material.

## Climate

15. Alpine ecological zones. Map elevation and local climate into woodland,
    alpine meadow, bare rock and snow. Check surface and vegetation transitions.
16. Natural treelines. Taper tree probability with climate and exposure. Check
    generated trunks against the local limit.
17. Orientation and sunlight. Project normals onto a southern sun and compare
    opposing slopes.
18. Rain shadows. Measure upwind barriers for westerly winds, attenuate moisture
    and check sheltered versus open terrain.
19. Seasonal snowlines. Use an immutable seasonal phase for reproducible
    summer and winter worlds. Compare snow cover at fixed coordinates. Compute
    cooling only after ocean blending and erosion, then verify coastal climate.

## Water and erosion

20. Terrain-driven drainage. Select strictly descending neighbors on a global
    lattice. Check paths terminate and channels join across chunk boundaries.
21. Flow accumulation. Sum bounded upstream runoff deterministically, then use
    it for channel selection. Verify a confluence and traversal-order invariance.
22. Hydraulic erosion. Incise beds according to discharge and gradient and
    compare against uncut heights.
23. Thermal erosion. Transfer material across slopes exceeding a repose limit.
    Check paired transfer and signs.
24. Sediment transport and deposition. Carry eroded material downstream and
    deposit as capacity drops. Check a source and receiving bed.
25. Procedural waterfalls. Fill vertical water columns where connected reaches
    drop sharply. Check continuous water blocks through the drop.

Run generator tests after each stage and integration tests on the final branch.
Keep caches bounded and verify deterministic results after clearing them.
