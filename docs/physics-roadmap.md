# Voxel One physics roadmap

**Goal:** Share a deterministic, destructible voxel simulation across Sandbox, Voxel City One and Battle Simulator. Make the way a player builds a structure matter as much as the blocks they choose.

## The bridge test

Build a timber bridge across a flowing river. Drive an empty truck across it, then repeat with cargo heavy enough to overload one span. The supports should flex or crack before the span breaks free as a connected body. Debris should obstruct the river, raise the upstream water level and change flood risk downstream as water finds another path. Nearby buildings should remain intact unless the simulation gives them a reason to fail.

Repeat with reinforcement. Compare the failure load, remaining material, flow and wet cells. Save halfway through collapse and reconnect a second player. Both clients should recover the same bridge, cargo and river. Keep a deterministic lab version of each step so failures can be isolated before playing the full scenario.

## Where we start

See the [engine guide](physics.md) for the implemented algorithms, controls and limits. At revision `2c2bcf7`, walkers and jeeps query voxel geometry in `voxel-core`. The lab and arena drive their own rigid-body worlds. The solver has swept motion and joints, but uses conservative rotated bounds and linear contact impulses. A detached structure becomes individual voxel bodies. Water, heat, cloth and vehicle forces already have useful lab fixtures.

Start by preserving those fixtures. Keep the existing walker, partial-block geometry and unloaded-cell behaviour covered while introducing new shapes. Persistent changes must pass through the owning game mode's authorized world-edit and save path.

## Proposed design

```mermaid
flowchart TD
  Games["Sandbox · City · Battle · Lab"] --> Commands["Tick-stamped commands and stable IDs"]
  Commands --> Clock["Fixed-step scheduler and budgets"]
  Clock --> Bodies["Contacts, joints and vehicles"]
  Clock --> Structures["Connectivity and loads"]
  Clock --> Fields["Fluids, heat and weather"]
  Clock --> Soft["Cloth and deformables"]
  Materials["Material registry"] --> Bodies & Structures & Fields & Soft
  Bodies & Structures & Fields & Soft --> Events["Ordered events"]
  Events --> Authority["World owner and journal"]
  Events --> Effects["Audio, particles and diagnostics"]
  Authority --> Storage["Chunks and snapshots"]
  Authority --> Network["Interest-filtered replication"]
```

The server validates commands and owns persistent state. Clients predict local movement and reconcile against authoritative ticks. Give each edit a stable identity so retries, streaming and replay cannot create a second copy of a detached span. Keep visual particles outside authoritative state. Establish these boundaries in phase 1 even though full multiplayer integration lands later.

## Delivery plan

Each epic links to GitHub Issues. Estimates assume one full-time developer and total **36–60 developer-weeks**. Re-estimate after baseline measurements. These ranges describe effort, not delivery dates. The existing development dashboard remains the execution queue.

| Phase | Weeks | Demonstration |
| --- | ---: | --- |
| [1. Foundations and replay](https://github.com/jaymsDooku/voxel-one/issues/176) | 2–3 | Replay the same commands headlessly and at 30, 60 and 144 FPS. Compare tick hashes on equivalent runtimes and report per-system cost. |
| [2. Rigid bodies and contact quality](https://github.com/jaymsDooku/voxel-one/issues/177) | 4–6 | An asymmetric load rolls, tips and settles. A nearby stack stays stable and fast bodies respect thin obstacles. |
| [3. Physical materials](https://github.com/jaymsDooku/voxel-one/issues/178) | 2–3 | Swap materials on the same geometry and demonstrate predictable changes in weight, grip and strength without code changes. |
| [4. Structural integrity and destruction](https://github.com/jaymsDooku/voxel-one/issues/179) | 5–8 | A loaded timber bridge loses only its unsupported span. Intact structures survive and the resulting rubble persists. |
| [5. Vehicles and machinery](https://github.com/jaymsDooku/voxel-one/issues/180) | 4–6 | A loaded truck and trailer cross different surfaces and move cargo with a powered lift. |
| [6. Fluids and thermodynamics](https://github.com/jaymsDooku/voxel-one/issues/181) | 6–10 | Track water, heat and material changes as runoff floods a building and cooling slows fire spread. |
| [7. Living environments](https://github.com/jaymsDooku/voxel-one/issues/182) | 4–8 | Weather changes cloth, footing and terrain. The changes survive a save and affect a city service. |
| [8. Multiplayer and persistence](https://github.com/jaymsDooku/voxel-one/issues/183) | 5–8 | Two clients and a reconnecting observer converge on one authoritative bridge collapse across a chunk boundary. |
| [9. City-scale simulation](https://github.com/jaymsDooku/voxel-one/issues/184) | 4–8 | Measure a mixed city workload, verify bounded work and document fidelity and cost at each simulation distance. |

### Engineering decisions to test

1. **Foundations.** Record stable command order, seed, simulation snapshots, event logs and per-system budgets. Compare headless and rendered replays on equivalent runtimes. Keep a failing seed for every regression.
2. **Contacts.** Retain swept broadphase bounds. Test oriented boxes with separating axes, then evaluate GJK/EPA for convex shapes and capsules. Use angular effective mass, persistent manifolds, warm starts and static, sliding and rolling friction. Preserve safe stops when continuous collision budgets run out.
3. **Materials.** Validate density, restitution, elasticity, compressive, tensile and shear limits, fracture toughness, thermal capacity, conductivity, ignition and phase transitions, porosity, cohesion and moisture. Give old blocks safe defaults and let models inherit or override values. Compare brittle glass and stone, flexible timber, dense steel, reinforced concrete, rubber, slippery ice and wet clay, sand or soil.
4. **Structures.** Invalidate local support graphs after edits. Distinguish missing neighbour data from a lost foundation. Accumulate bending and fatigue, crack overloaded bonds and rebuild only affected components. Preserve mass and inertia as connected pieces become compound bodies. Bound secondary collapse and reintegrate settled rubble exactly once.
5. **Machines.** Bring suspension and slip into production driving. Add torque curves, gears, differentials, payload distribution, trailers and damage. Start with a working lift before extending motors, sliders and joints to ropes, pulleys, pistons and hydraulics.
6. **Environment.** Use shallow water for regional flow, volumetric cells for enclosed spaces and local particles or SPH for detailed splashes. Account for displacement, pressure, pumps, pipes, groundwater, drainage, sediment and erosion. Couple oxygen, smoke, conduction, convection, evaporation, condensation and freeze/thaw to strength.
7. **Living worlds.** Use the same wind for lift, cloth, nets, cables and vegetation. Persist snow, ice, compaction, tracks, landslides and weathering. Let road condition affect freight times and maintenance costs.
8. **Multiplayer.** Exercise permissions, prediction, interpolation, compressed deltas, snapshots, journal recovery and cross-chunk ownership with delayed packets and reconnects. Include moving and sleeping bodies.
9. **Scale.** Profile island scheduling, parallel constraints, incremental collider rebuilds, sparse active cells, SIMD-friendly storage and allocation reuse. Keep optional GPU integration and fluid work comparable with a CPU fallback.

## Validation and performance

Use the lab as a permanent regression suite. Pair each interactive scene with scripted inputs, automated invariants, replay and profiling. Capture short native recordings when motion matters.

| Fixtures | Evidence |
| --- | --- |
| Gravity chamber, friction ramp, stacking warehouse, pendulum hall | Fall time, stopping distance, stack drift, anchor error and energy bounds |
| Bridge, collapse site and vehicle proving ground | Failure load, material balance, wheel slip, stopping distance and cargo stability |
| Hydraulic lab, dam, harbour and fire lab | Water and heat balances, displacement, smoke and phase transitions |
| Wind tunnel and weathered road | Pin drift, lift, grip, erosion and persisted wear |
| Stress city and multiplayer lab | Tick hashes, p50/p95 timings, memory, replication traffic and recovery |

Start near the player at 120 Hz, test nearby activity at 60 Hz, distant structures at 10–30 Hz and remote districts at 1–5 Hz. Sleep unchanged structures and wake unloaded areas through events. Promote interacting islands together and measure transition errors against full-rate runs.

**Independent research targets** on a documented reference desktop are 2,000 active bodies, 100,000 sleeping bodies, 250,000 active fluid cells, one million visual GPU particles and a one-million-voxel support graph. Aim for a typical physics budget of 4 ms per rendered frame at 60 FPS. Count all substeps in that frame. Publish hardware, JVM, warm-up, memory, percentiles and quality settings for each isolated test and a separate mixed city run. No target is a measured capacity yet.

## Story index

Start with PHY-001. P0 covers the first eight foundation stories. P1 connects load modelling to sandbox persistence. The remaining stories are sequenced by their dependencies and await prioritization. Use [open physics stories](https://github.com/jaymsDooku/voxel-one/issues?q=is%3Aissue%20is%3Aopen%20label%3Aphysics%20label%3Astory) for current status.

| Story | Phase | Priority | Depends on |
| --- | ---: | --- | --- |
| [PHY-001 · Benchmark the Physics Lab and capture regressions](https://github.com/jaymsDooku/voxel-one/issues/186) | 1 | P0 | — |
| [PHY-002 · Run ordered commands on a deterministic simulation clock](https://github.com/jaymsDooku/voxel-one/issues/187) | 1 | P0 | PHY-001 |
| [PHY-003 · Load a validated physical material registry](https://github.com/jaymsDooku/voxel-one/issues/188) | 3 | P0 | PHY-001 |
| [PHY-004 · Resolve oriented box contacts](https://github.com/jaymsDooku/voxel-one/issues/189) | 2 | P0 | PHY-002 |
| [PHY-005 · Couple contact impulses to angular motion](https://github.com/jaymsDooku/voxel-one/issues/190) | 2 | P0 | PHY-004, PHY-003 |
| [PHY-006 · Cache contact manifolds for stable stacks](https://github.com/jaymsDooku/voxel-one/issues/191) | 2 | P0 | PHY-005 |
| [PHY-007 · Build compound bodies from connected voxels](https://github.com/jaymsDooku/voxel-one/issues/192) | 2 | P0 | PHY-006 |
| [PHY-008 · Update structural connectivity after local edits](https://github.com/jaymsDooku/voxel-one/issues/193) | 4 | P0 | PHY-002, PHY-003 |
| [PHY-009 · Propagate structural loads by material](https://github.com/jaymsDooku/voxel-one/issues/194) | 4 | P1 | PHY-008 |
| [PHY-010 · Persist a sandbox collapse through world edits](https://github.com/jaymsDooku/voxel-one/issues/195) | 4 | P1 | PHY-007, PHY-009 |
| [PHY-011 · Inspect simulation events and budgets](https://github.com/jaymsDooku/voxel-one/issues/196) | 1 | — | PHY-002 |
| [PHY-012 · Extend shape support and continuous collision tests](https://github.com/jaymsDooku/voxel-one/issues/197) | 2 | — | PHY-006 |
| [PHY-013 · Drive a loaded vehicle on material-dependent surfaces](https://github.com/jaymsDooku/voxel-one/issues/198) | 5 | — | PHY-005, PHY-007 |
| [PHY-014 · Connect a trailer and operate a powered lift](https://github.com/jaymsDooku/voxel-one/issues/199) | 5 | — | PHY-013 |
| [PHY-015 · Exchange water between terrain and voxel volumes](https://github.com/jaymsDooku/voxel-one/issues/200) | 6 | — | PHY-002, PHY-003 |
| [PHY-016 · Model heat transfer and material state changes](https://github.com/jaymsDooku/voxel-one/issues/201) | 6 | — | PHY-003, PHY-015 |
| [PHY-017 · Route rainfall through drainage and erodible soil](https://github.com/jaymsDooku/voxel-one/issues/202) | 6 | — | PHY-015 |
| [PHY-018 · Apply regional weather to cloth and terrain](https://github.com/jaymsDooku/voxel-one/issues/203) | 7 | — | PHY-016 |
| [PHY-019 · Persist ground wear and infrastructure damage](https://github.com/jaymsDooku/voxel-one/issues/204) | 7 | — | PHY-017, PHY-009 |
| [PHY-020 · Authorize and replicate physics commands](https://github.com/jaymsDooku/voxel-one/issues/205) | 8 | — | PHY-002, PHY-010 |
| [PHY-021 · Reconcile clients and recover streamed bodies](https://github.com/jaymsDooku/voxel-one/issues/206) | 8 | — | PHY-020 |
| [PHY-022 · Schedule islands by distance and activity](https://github.com/jaymsDooku/voxel-one/issues/207) | 9 | — | PHY-011, PHY-021 |
| [PHY-023 · Profile parallel simulation and optional GPU work](https://github.com/jaymsDooku/voxel-one/issues/208) | 9 | — | PHY-022, PHY-015 |
| [PHY-024 · Validate the bridge-to-flood scenario](https://github.com/jaymsDooku/voxel-one/issues/209) | 7 | — | PHY-010, PHY-013, PHY-015, PHY-017 |
