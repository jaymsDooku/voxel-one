# Lesson 8 generation plans in implementation order

V5 is opt-in. Preserve V1–4 inputs and output. The saved generator runs a
repeatable mature simulation. Expose earlier years and seasonal snapshots for
sampling. Bound work by local neighborhoods and test cross-chunk consistency.

1. Variable snow depth. Convert water-equivalent mass into voxel layers above
   ground. Check partial, deep and absent snow, including the ceiling.
2. Wind redistribution. Transfer a share of fresh precipitation eastward.
   Check that the donor's export equals the recipient's import.
3. Scoured crests. Increase export on exposed ridges. Compare retention with
   protected slopes under equal snowfall.
4. Sheltered drifts. Trap transported snow in lee hollows and compare deposits.
5. Accumulation. Add climate-driven snowfall each season. Test mass accounting.
6. Melt. Spend a temperature and light budget on seasonal snow then older
   stores. Compare winter and summer at the same coordinate.
7. Persistence. Carry remaining stores into the next year and check older mass.
8. Compaction. Densify survivors into firn without losing water equivalent.
   Check layer order and volume.
9. Glacier formation. Convert mature compressed firn into ice. Check multiyear
   buildup on cold slopes and absence under warm conditions.
10. Glacier flow. Transport ice from thick stores downhill. Verify conservative
    transfer and actual ice voxels downstream.
11. Alpine pines. Generate layered tapered evergreen crowns and check blocks
    across seams.
12. Species niches. Select woody species by elevation, moisture and exposure.
    Verify contrasting sites.
13. Succession. Advance stands from pioneer to mature communities across
    simulated years. Compare age snapshots.
14. Clustered forest. Modulate density by seeded stand-scale variation. Check
    clumps and gaps while retaining treeline and water exclusions.
15. Crossing flats. Route over plateaus to lower outlets. Check progress and
    termination on synthetic level surfaces.
16. Depression spill. Find a bounded low spill saddle, fill the basin and
    route overflow. Test surface heights and downstream joins.
17. Natural meanders. Displace stream interiors laterally with pinned joins and
    contiguous rasterization. Verify curved reaches and waterfall connectivity.
18. Sediment transport. Move entrained loads over successive reaches, depositing
    excess where capacity falls. Check transfer and conservation.
19. Time-dependent erosion. Advance incision and deposition with simulated
    time. Compare beds at early and mature ages.
20. Material transitions. Dither terrain boundaries by local climate and
    substrate. Check mixed neighborhoods and deterministic regeneration.
23. Geological variety. Expose coherent rock units and weathered gravel.
    Exercise distinct materials in actual terrain and verify block contracts.

Renderer changes are planned separately. Run focused tests per stage and the
compatibility and integration suites before merging.
