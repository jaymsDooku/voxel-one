# Engine physics

See the [physics performance roadmap](physics-perf/README.md) for headless reproduction, archived runs and fixed budgets.
See [sustained update costs](physics-perf/round2/README.md) for round two and the corresponding short controls.

Launch the native playground with `java -jar target/voxel-one-1.0-SNAPSHOT-client.jar --physics-lab` after `mvn package`. The lab uses synthetic scenes. It does not open a network connection, load an account, or edit a city or sandbox save. Escape closes it. F10 records the framebuffer through the game's recorder.

Use 1–6 to switch scenes. Scene 6 replays a truck crossing and river flood. In scene 3, V opens or closes the gate, H changes the channel elevation and N freezes or thaws a sealed water sample. S starts a storm, A repeats it with drainage and R returns to the water lab. Scene 5 has its own driving controls described below. In scenes 1–4, D cuts the central support; 28 connected voxels fall together as one rigid assembly. X applies a destructive blast. F loads the column and highlights the failed cell. R resets the scene, and Space pauses it. Left/Right orbit the camera; the mouse wheel zooms. I/J/K/L move the character and U jumps. Up/Down apply vehicle torque. B lowers joint break thresholds. W toggles uniform wind in scenes 1–3. In scenes 4 and 5 it starts or clears the regional weather cycle. P switches PBD/XPBD. G enables compute integration when OpenGL 4.3 is present, with a CPU fallback otherwise.

The engine package `dev.jayms.physics` exposes the following systems. Units are blocks/metres, seconds, kilograms and newtons. Simulations use bounded steps; the playground advances at 120 Hz.

| Systems | Implementation and entry points |
| --- | --- |
| AABB; swept AABB/CCD | `Aabb.overlaps`, slab `sweep`, and relative body sweeps in `PhysicsWorld` |
| voxel queries | `VoxelQueries` enumerates loaded full cells, partial octree leaves and model geometry; unloaded cells block motion; water does not |
| spatial hashing | `SpatialGrid` inserts every touched cell, deduplicates queries, and supports negative coordinates |
| controller; gravity; friction; restitution | `CharacterController`, `PhysicsWorld.gravity`, normal and Coulomb tangent impulses; low-speed restitution suppression |
| rigid bodies; impulse resolution | `RigidBody` has mass, shape-specific inertia, orientation, forces, torque and point impulses; `PhysicsWorld` resolves contacts |
| raycasting | `PhysicsWorld.raycast`; the existing `BlockRaycaster` remains the terrain picking path |
| ground/slope; stairs | `VoxelMotion.groundNormal` samples three feet contacts; controller support normals and slope limits; production walker sweeps exact voxel leaves and climbs 0.6-block steps, mounted walkers 1 block |
| platforms; triggers | `CharacterController` carries the supported character with a kinematic body; `PhysicsWorld` exposes overlaps, entered and exited sets |
| destruction; support; components; debris | `Destruction` owns an explicitly registered voxel scene; `StructuralIndex` checks support after edits and `VoxelStructures.analyze` remains available for a full scan |
| constrained bodies; hinges/doors; springs; cables | `Constraints.Distance`, `Hinge`, `Spring`; rope distance is unilateral, hinge aligns anchors and axes while leaving hinge rotation free. `TravelJoint` adds limited hinges, sliders and bounded motors |
| suspension; wheels | `VehicleForces.Wheel` computes spring/damper support, slip-limited traction, brake torque and wheel angular speed; four contacts drive the lab vehicle |
| buoyancy; cellular water | `WaterCoupler` links `FluidGrid` to `ShallowWater`, accounts for a floating box and applies buoyancy at its submerged centroid |
| wind; explosions; breakable joints | Relative-wind drag/lift, `RegionalWeather` and `WindRig` for gusts, radial impulse falloff; force/strain break thresholds cease solving broken joints |
| stacking/sleeping; layers/masks | Iterated contact correction and stable near-contact impulses; quiet bodies sleep and applied impulses wake them; bilateral masks filter collisions and triggers |
| sequential impulses | `PhysicsWorld` iterates contact normal/friction velocity resolution and position correction |
| PBD; XPBD; soft bodies; cloth | `Deformable`: particle distance constraints, compliance/lambda XPBD, tetrahedral soft body and cloth structural/shear/bending links with pinned top row |
| particle fluids; SPH | `ParticleFluid`: compact density kernel, symmetric pressure and viscosity forces, substeps and floor response |
| shallow water | `ShallowWater`: conservative Rusanov height/momentum flux, gravity waves, bed gradients and closed basin walls |
| stress; cracks; collapse | `Destruction.analyzeLoads` evaluates compression, tension, shear and bending. `fracture` breaks the most overloaded member and checks connectivity |
| erosion/landslides | `FluidGrid.erode` transports water/sediment, deposits soil and relaxes slopes above a talus angle; scene 3 shows the evolving height field |
| fire; smoke/gas; heat; pressure | Scene 3 uses `ThermalBody`, `TimberFire` and `FloodThermal` for heat, combustion and phase change. Standalone `FluidGrid` still models ignition threshold/fuel consumption, heat production/diffusion/cooling, smoke diffusion and upward transport, ideal-gas pressure from gas density/heat |
| drag/lift | `VehicleForces.dragLift` uses relative air velocity and dynamic pressure, with lift perpendicular to airflow |
| GPU compute | `ComputeParticles`: OpenGL 4.3 compute shader, SSBO state, bounds guard, pinned-particle guard, memory barrier and readback; matched CPU path on older GL |

These are bounded engine simulation primitives and an interactive lab, not a new server-authoritative world format. Production walkers and jeep collision queries share voxel geometry. Fluid, fire, vehicle force and advanced simulations remain explicit callers in the lab; they do not silently change persistent multiplayer worlds. City Builder also calls the physics engine through `CityMissiles` for the offline cheat missile: gravity, swept voxel collision, radial impulses, rotating shards and voxel bounce. Its crater edits use the offline world history, and whole-building removal uses city demolition cleanup. See [offline cheat controls](../CHEATS.md). A caller integrating `Destruction` into a saved world must also publish and persist every edit through its authoritative edit path.

The box contact solver uses conservative AABBs for candidate generation and oriented boxes for contact and trigger tests. Contact impulses change linear and angular velocity. Structural stress uses a lattice load approximation, not finite-element elasticity; cracks are failed cells. Each detached component becomes one rigid body with a collision box per voxel. Cloth uses distance/bending links; the soft body is an edge-constrained tetrahedron. SPH has a 2,048-particle cap and pairwise CPU forces. GPU acceleration covers particle integration, not collision/SPH force evaluation. Cellular water and the shallow-water height field exchange volume at registered openings. Gas pressure is an ideal-gas field, not a compressible Navier–Stokes solve. Scene 3 supports one upright box displacing cellular water. These limits make the current algorithms inspectable and deterministic at the lab scale.

## Validation

Run `mvn -Dmaven.repo.local=target/maven-cache -DargLine="-Djava.io.tmpdir=$PWD/target/tmp" test` after creating `target/tmp`. Run `python3 deploy/run_physics_smoke.py --display "$DISPLAY"` on the assigned native display. The harness inherits XAUTHORITY, uses isolated synthetic profiles, drives the production lab and sandbox with X11 keyboard input, asserts observed state, checks visible rendered geometry and GL errors, and captures fresh PNG/F10 MP4 evidence. To check the packaged entry point on a chosen runtime, use `python3 deploy/run_physics_cli_smoke.py --display "$DISPLAY" --java /path/to/java`; the final validation used OpenJDK 17.0.20.1. Fresh builds use `-Dmaven.compiler.release=17` and a JDK 21 test JVM. JDK 25 authentication test failures are recorded separately from the successful JDK 21 network checks. Browser playtesting does not apply to this native LWJGL application.

CCD advances all bodies to each earliest contact, resolves its impulse, then sweeps the remaining time. Normal-only clearance starts at 0.000001 blocks and adds up to 0.000020 blocks for angular motion. Each substep allows 256 contacts; if that budget is exhausted, remaining motion stays at the last checked pose. This bounds pathological contact piles and avoids unchecked tunnelling.

Tests cover frictionless floor travel, diagonal wall sliding, same-step rebound, a second wall, equal-mass impact travel, high-speed thin-wall CCD, ray hits, negative broadphase coordinates, momentum/restitution, friction, stacking/sleep/wake, collision masks and trigger transitions, joints and breakage, anchored/detached components and traversal limits, water/soil conservation, heat/smoke transport, pinned cloth, soft bodies, SPH momentum, CPU integration, moving platforms and exact partial-voxel sweeps. Native checks include synthetic sliding fixtures rendered and advanced by the production lab world, plus support removal, repeated cuts, independent anchored content, reset, joint breaks, water/fire, deformables, GPU/CPU equivalence and vehicle drive. The sandbox check covers a half-voxel stair, tall-wall rejection and jump/landing regression.

Applied force or torque wakes a sleeping dynamic body before integration. Loaded bodies do not sleep while torque is present. Angular impulses and torque use the world inverse inertia tensor `R * I_local^-1 * R^T`; static and kinematic bodies ignore these loads. Regression tests cover sleeping loads, rotated non-cubic boxes, oblique off-diagonal response, centre impulses and unloaded sleepers. Native synthetic fixtures exercise these paths in the rendered production lab.

Distance joints reset their XPBD multiplier once per physics substep (`Joint.beginStep`), then accumulate it across solver iterations. Position corrections also update velocity by correction/time. Rope multipliers carry tension only; break force is the accumulated multiplier divided by substep time squared. This keeps sustained loads from becoming false overloads and retains compliance. Direct joint callers must call `beginStep()` once before each timestep’s solver iterations.

Hinge anchor corrections likewise update linear velocity and accumulate anchor reaction per substep before estimating break force. Sustained-load and overload regressions cover this shared correction path.

`PhysicsWorld.entered()` and `exited()` collect transitions across every substep and actual CCD motion segment of one `step` call. A complete trigger crossing can appear in both sets while `overlaps()` is empty at the final pose. The sets reset on the next positive-duration step. Swept trigger checks use relative linear box motion, bilateral masks and a positive overlap interval; grazing touches do not count. Solid obstacles limit the tested motion segments. Trigger events are pair sets, so repeated transitions of the same pair within one call are coalesced. Meaningful contact impulses also wake sleeping dynamic bodies, including slow impacts below the restitution threshold.

The suspension demonstration in scenes 1–4 rotates wheel mount offsets with the chassis and samples mount velocity including `angularVelocity × offset`. Suspension uses vertical ground rays. Support acts vertically; traction follows the chassis's horizontal forward direction. Each wheel force adds `contactOffset × force` to chassis torque. Wheel traction requires compression and positive available normal load, capped by suspension support and the supplied load limit. An airborne wheel retains spin without drive/brake torque; engine and brake torque still affect free spin.

## Headless Physics Lab baseline (PHY-001)

Run from a clean Git checkout at the repository root with JDK 17+ and Maven.
The first command includes correctness checks in the regular suite. The loop
explicitly selects the benchmark twice in separate JVMs and saves both reports.

```sh
mvn -pl voxel-physics -am test -Djava.awt.headless=true
for run in 1 2; do
  mvn -pl voxel-physics -am test -Djava.awt.headless=true \
    -Dtest=PhysicsBenchmark -Dsurefire.failIfNoSpecifiedTests=false || exit 1
  cp voxel-physics/target/physics-baseline.json "voxel-physics/target/baseline-$run.json"
done
```

Each scene warms up for 360 ticks, then starts fresh for 360 measured
ticks at 120 Hz. The rigid scenes use the default ten solver iterations.
Seed 186 controls the four falling boxes' horizontal offsets. The other two
scenes have fixed layouts. A nine-plank span has fixed ends, eight distance
joints and a fivefold midspan mass. A 13 × 6 × 6 basin starts with 144 water
units above an empty floor on one side of a solid partition.

`PhysicsFixturesTest` checks stack heights and speeds, bridge sag and
supports, and water bounds, movement, conservation and containment. Its
negative control opens a single floor-level hole and prints the caught
containment assertion. A missing failure or unrelated assertion fails the test.

The JSON records Git HEAD (excluding uncommitted changes), JVM and
OS details, CPU model when available, and JVM-visible resources. Compare
nearest-rank p50 and p95 nanoseconds and allocated bytes per tick on the
same host and JVM. Only the step call is timed. Allocation deltas count
the calling thread's managed allocations, including any timer overhead.
Unsupported counters produce null byte values and `allocationTracked=false`.
These short runs include settling, JIT and GC variability. They exclude
rendering, native allocations and full game workloads. Timing is diagnostic
and has no pass threshold.

## Fixed-tick replay (PHY-002)

Use `PhysicsReplay` with a configured `PhysicsWorld`. Construction takes a private copy. Register bodies and joints in a reproducible order, since each initial list index is its permanent local ID. Topology is fixed. The solver visits bodies and joints in list order within each phase. Grid candidates follow deterministic cell traversal and bucket insertion order, with the lower body ID owning each pair. Identity maps are used for lookup only.

```java
var replay = new PhysicsReplay(world, 5);
replay.submit(new PhysicsReplay.Impulse(42, 7, 0, 1, 0, 2, 0)); // dynamic body 1
var checkpoint = replay.snapshot();
var frame = replay.advance(elapsedNanos);
var headless = checkpoint.restore();
for (var tick : frame.ticks()) {
    if (!tick.equals(headless.step())) throw new AssertionError(tick.index());
}
```

- Submit centre impulses before their zero-based tick. Each (tick, source, sequence) key must be unique. Commands execute in that order before integration. Applied commands lead the event list, followed by trigger enters then exits (each sorted by body pair), then new breaks by joint ID. A swept crossing records both events. The underlying world coalesces repeated transitions of one kind per pair within a tick. This is a phase order, without sub-tick timestamps.
- Supply differences of monotonic nanosecond timestamps. Each nanosecond contributes 120 units and each tick consumes one billion. A frame retains and reports whole deferred ticks and fractional units. Call `advance(0)` to drain up to another frame budget. Arithmetic overflow is rejected. Headless `step()` runs one tick independently of the frame accumulator.
- Snapshots capture the clock, cap, pending commands, solver settings, bodies, cached contacts, active overlaps and built-in joints including breakage. Scratch multipliers reset each substep. Restore creates independent state. Use `copyWorld()` for detached poses and `Tick.events()` for transitions.
- SHA-256 covers the tick index, ordered post-step world state and applied events using big-endian primitive fields. Future input and render timing (including backlog) are excluded. Compare equivalent builds, JDKs and floating-point settings. Snapshots are in-memory and single-threaded. Custom joints, persistent replay files, network synchronization, lab subsystems outside PhysicsWorld and production loop integration are outside this API. Existing `PhysicsWorld.step(float)` callers retain their own timing.

Run `mvn -pl voxel-physics -am -Dtest=PhysicsReplayTest -Dsurefire.failIfNoSpecifiedTests=false test` without a display. The seeded stack and bridge each run 360 ticks with shuffled commands and a swept sensor. The test compares every hash and event against headless execution at synthetic 30, 60 and 144 FPS, with restores at different boundaries. Changing an impulse at tick 212 must leave all prior ticks equal and change that tick's hash. Separate cases exercise retained time, invalid inputs, overlap continuity and broken joints.

## Structural materials (PHY-003)

`PhysicalMaterials.DEFAULTS` reads [materials.conf](../voxel-physics/src/main/resources/dev/jayms/physics/materials.conf) once. These are game tuning values. For a local override, open a UTF-8 reader and pass `PhysicalMaterials.withOverrides(reader)` as the third argument to `Destruction`. Close the reader after loading. Use one key per line. Blank lines and lines beginning with `#` are ignored.

```ini
block.165=stone
material.stone.density=2450 kg/m3
material.stone.strength=90000000 Pa
```

Existing materials inherit omitted fields. New lowercase names require all six base fields. Density accepts 0.001–100000 kg/m3, strength 1–10¹² Pa, and specificHeat 1–100000 J/(kg*K). Include the unit exactly as in the file, separated by whitespace. Friction, restitution and moisture are dimensionless in [0, 1]. All fields must be finite. Duplicate keys within one file, unknown fields, unknown references and invalid base IDs fail loading.

| Base ID or fallback | Material | kg/m³ | Friction | Restitution | Strength (MPa) | J/(kg·K) | Moisture |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Wood 6, planks 165 | timber | 600 | 0.4 | 0.25 | 30 | 1700 | 0.12 |
| Stone 3 | stone | 2600 | 0.8 | 0.10 | 100 | 790 | 0.01 |
| Bricks 166 | brick | 1800 | 0.6 | 0.15 | 20 | 840 | 0.03 |
| Other solids and unassigned models | generic | 1000 | 0.6 | 0.15 | 10 | 1000 | 0 |

Use `fallback=timber` to change the fallback. Bind a registered model with `model.<fingerprint>=timber`, substituting the lowercase 64-digit SHA-256 from `ModelDefinition.fingerprint()`. It includes name and voxel data, so renaming or editing requires a new binding. Missing definitions, air and water cannot be placed. The configuration is external to saves. Supply the same registry on each runtime.

Resolution happens at placement. Static bodies and debris use the assigned contact coefficients. Detached mass is density times occupied cubic metres, independent of collision clearance. A model occupies its octree fill fraction, with one conservative box for collision. A piece inherits `Blocks.material` and occupies 1/8 per subdivision level. Destruction owns one placement per cell and places pieces at the minimum corner. Connectivity stays cell-based. The optional single-argument `stressFracture` tests the existing lattice under a uniform load in newtons per cell with nominal 1 m² support area. The legacy two-argument threshold is also available. The lab uses the physical load analysis below. Heat and moisture are metadata for future consumers.

Reproduce the swap and cost comparison with `mvn -pl voxel-physics -am -Dtest=PhysicalMaterialsTest,MaterialBenchmark -Dsurefire.failIfNoSpecifiedTests=false test`. The same 1 m³ plank starts sliding at 6 m/s for 20 ticks at 120 Hz. The 600 kg timber specimen should retain more speed than 2600 kg stone. Under 50 MPa timber should fail and stone should hold. The optional benchmark compares wood, stone and a fingerprint-bound half-filled 8³ model over 21 batches of 1000 lookups after 10 warmup batches. Medians measure resolution only. They exclude world edits, integration and rendering. Model bindings add serialization and hashing at placement.

On the Linux OpenJDK 21.0.13 test host, the swap retained 4.04 m/s for timber and 3.23 m/s for stone. Only timber failed. Median resolution cost was 88 ns for wood, 83 ns for stone and 2058 ns for the model. Treat these as local observations. JVM warmup and host load can affect timing.


## Oriented rigid boxes (PHY-004)

`PhysicsWorld` keeps the spatial grid and conservative `RigidBody.bounds()`. For a rotated candidate pair, `BoxContact` projects both boxes onto six face normals and up to nine normalized edge cross products. Parallel edges (cross length at most 10⁻¹²) contribute no usable axis. Positive penetration on every axis gives overlap. The shallowest axis supplies the separation direction from the second body toward the first. For motion, each axis limits the time interval during which its projections overlap. The latest entry gives the impact normal. Trigger crossings require positive overlap duration. To reject grazing caused by float roundoff, tilted projections within one float spacing of contact with normal travel within one float spacing of the displacement magnitude count as tangent. Identity-oriented solids keep the AABB slab sweep and the existing 0.002-block near-contact allowance.

Non-spinning boxes retain the linear sweep. For spinning rigid bodies the angular sweep described below advances translation and orientation together. Resolution uses one separating normal and a set of shared contact points. Raycasts and the axis-aligned character proxy test each oriented child box. Voxel geometry and terrain sweeps are unchanged.

Run `mvn -pl voxel-physics -am -Dtest=BoxContactTest,CcdMotionTest,ContactTriggerTest,PhysicsFixturesTest,PhysicsReplayTest,PlatformCarryTest -Dsurefire.failIfNoSpecifiedTests=false test`. The oriented fixtures check both argument orders, opposite unit normals, depth and impact time. They include skew rods separated only along an edge cross product, near-parallel faces, grazing, free passage through an empty corner of a rotated box's bounds, a thin tilted wall and complete trigger crossings.


## Contact impulses (PHY-005)

At impact and during position iterations, the solver clips incident faces against the reference rectangle. It solves the mean of nearby vertices first, followed by the vertices to resist rocking. Skew edges use the midpoint of their closest points. Each shared point samples both surface velocities as `v + ω × r`. For a unit direction `d`, each dynamic body contributes `1/m + (r × d) · I_world⁻¹(r × d)` to the inverse effective mass. Static and kinematic bodies supply surface motion with zero response. After the normal impulse the solver measures slip again and limits the opposing tangential impulse to the geometric mean friction coefficient times the normal impulse.

After resolving an impact the sweep suppresses residual closing motion along the contact normal for the remaining segment. This approximation leaves physical velocities intact. Each new segment uses the updated spin. Position corrections, sleep and prescribed surfaces can change system momentum or energy. Low-speed contacts reuse the support impulses described below.

Run `mvn -pl voxel-physics -am -Dtest=ContactImpulseTest,CcdMotionTest,PhysicsFixturesTest,PhysicsTest -Dsurefire.failIfNoSpecifiedTests=false test`. With gravity, friction and restitution zero, a 1 kg cube travelling at 12 m/s hits a stationary 2 kg cube. The centred hit yields zero target spin and 24 J combined kinetic energy. Offsets of ±0.35 m yield ∓6.924 rad/s about Z and 33.38 J, from 72 J initially. The test checks linear and angular momentum, both body orders, swept arrival and initial overlap. Other fixtures cover rotated inertia, skew edges, spinning contact, Coulomb limits, stacking and sleep.


## Persistent support contacts (PHY-006)

Each world keeps its own body pairs and contact points. Once per substep the solver matches each refreshed point to at most one prior point within 0.02 m on **both** local anchors. Normals must have a dot product of at least 0.999. Matching points apply the stored normal and reprojected tangential impulses before solving. Later iterations apply signed changes to the accumulated load, keeping normal load nonnegative and friction within the Coulomb limit. Impacts at the restitution threshold of 0.5 m/s or faster use the uncached impact response. Previously touching boxes have a 0.002 m allowance for sweep clearance. Triggers never use this allowance.

At substep boundaries, separation beyond the allowance, removal, external pose edits, size changes, order changes and collision filtering invalidate affected pairs. A moved or removed support wakes its former dynamic neighbors and their connected boxes before integration. Static ground does not link unrelated stacks. A connected group sleeps together once every member has been quiet for 0.75 s. Replay snapshots and hashes include previous poses, local anchors, normals and accumulated impulses in body-ID order. Matching is geometric and assumes small changes between substeps. Joints have their own solver and do not participate in this contact graph.

Run `mvn -pl voxel-physics -am -DstackDrift=true -Dtest=StackDriftTest,ContactCacheTest,PhysicsReplayTest -Dsurefire.failIfNoSpecifiedTests=false test`. For the comparison, copy only StackDriftTest.java into the same test package on PHY-001 revision `03e0f6cd7dbddd75f2be9ea5d4148983653fcbdb` and select only StackDriftTest. Both runs used the four-box stack, seed 186, 360 settling ticks and 7,200 measurement ticks at 120 Hz. Drift is the maximum departure from each box’s pose at the end of settling.

| Revision | Horizontal / vertical drift (m) | Angular drift (rad) | Peak speed (m/s) / spin (rad/s) | Ticks with all four asleep |
| --- | --- | --- | --- | --- |
| PHY-001 | 0 / 0 | 0 | 0 / 0 | 7,172 |
| PHY-006 | 0 / 0 | 3.0 × 10⁻¹¹ | 0 / 0 | 7,200 |

Both runs ended with four sleeping boxes. The tiny angular reading is consistent with float roundoff in the quaternion difference. This compares revisions including the intervening oriented-box and angular impulse changes. The minute at rest does not isolate warm-start performance. ContactCacheTest separately verifies nonzero reuse, correction after reducing gravity, invalidation, wake propagation and restoration with friction.


## Rigid voxel assemblies (PHY-007)

In lab scene 1, press D to remove the support. The 25 bricks and three remaining planks fall as one 46,800 kg body. The debris counter reports 28 detached voxels. The anchored tower remains in place. Repeating the cut creates no additional body.

`Destruction.detach()` sorts cells by X, Y and Z before summing each component. Each immutable `RigidBody.children` entry records its offset from the centre of mass, physical half-side, mass, block ID and surface properties. The inertia tensor adds each cube’s intrinsic moment and the parallel-axis term `m (|d|² I − d dᵀ)` for offset d. Products of inertia participate in the rotated inverse tensor. Mass uses occupied volume. A sparse custom model still uses its enclosing cube for inertia and collision geometry.

The spatial grid indexes the union of transformed child bounds. Contacts, sweeps, character movement, triggers and rays test child boxes with the existing 98% collision size. Rendering uses the same boxes. Child friction and restitution govern the contact, while the parent receives the linear and angular impulses. Trigger events and ray results identify the parent. Swept trigger tests merge child overlap intervals so crossing an open gap produces an exit and re-entry, while continuous handoffs stay inside. Detachment removes references to the former static colliders immediately, allowing a snapshot before the next tick. The contact cache and replay state retain child indices. Snapshots are for the same engine build only. The fixed-topology replay API can start from a detached scene.

Construction costs O(n log n) for sorting and O(n) for the mass and inertia sums. A candidate pair with n and m boxes can require n × m child checks per sweep or solver iteration. There is no child spatial index. The default connectivity budget is 8,192 visits per call. Large components can span calls and still have to fit the spatial grid bounds. This implementation assumes rigid connections after detachment, with no secondary fracture. Orientation stays fixed within a linear sweep.

Run `mvn -pl voxel-physics -am -Dtest=VoxelCompoundTest,PhysicsTest,PhysicalMaterialsTest,ContactCacheTest -Dsurefire.failIfNoSpecifiedTests=false test`. Three unit cubes of 1 kg at cells (0,0,0), (1,0,0) and (0,1,0) have centre (5/6, 5/6, 1/2) m. Diagonal inertia is (7/6, 7/6, 11/6) kg·m² and Ixy is 1/3 kg·m². Tests cover that tensor, mixed densities, rotated point impulses, 480 m/s probes through the gap and into the arm, two overlapping compound bounds, and byte-identical snapshots with 120 subsequent tick comparisons.


## Incremental structural support (PHY-008)

`Destruction` tracks six-face adjacency. Corners and edges alone supply no support. Place cells with the foundation flag or call `setFoundation(cell, supported)` to change it without editing the block. Placement and foundation changes queue work for `detach()`. Destroy, fracture and explosion run a pass after applying their direct edits. The index seeds each changed cell and its six neighbors, so cutting a connector checks every surviving branch. It keeps component labels and chunk dependencies for unaffected structures. A removed collider wakes its former dynamic contacts and their connected neighbors.

Existing constructors and the lab use isolated scenes. In that mode the registered set is the entire structure. For streamed data use an explicit constructor, for example

```java
var scene = new Destruction(world, physics, PhysicalMaterials.DEFAULTS,
        Destruction.Boundaries.STREAMED, 8192);
scene.registerLoaded(cell, true); // An already loaded foundation
scene.setStructuralReady(chunk, true); // After registering the whole chunk
int detached = scene.detach();
var report = scene.lastScan();
```

- The owner supplies structural membership and foundation metadata. Use `registerLoaded` to mirror existing complete blocks, including removals to air or water, without generating new world edits. Use `place` to author a structural cell. Arbitrary partial-cell imports are outside this interface.
- Each visited cell depends on its own chunk and all face-neighbor chunks. The index uses `ChunkPos.fromBlock` for negative and positive coordinates. A loaded chunk is unknown until the owner confirms registration, even if it contains no structure. Use `setStructuralReady(chunk, false)` before refreshing an incomplete registration. Unloading or replacing a chunk revokes its confirmation at the next scan. Existing registrations remain until the owner reconciles them. Refresh changed registrations, confirm readiness again and call `detach()`. No terrain sampling or world edits are required merely to report residency.
- A component touching unknown data stays in place. The scan retries it when its dependencies change. The report lists missing chunks and completed but deferred components. For local work, `budgetExhausted()` means more seeds remain. Call `detach()` on later ticks until it clears. `overruns()` counts calls that hit the budget with unfinished work. Pending seeds are starting points, not a remaining cell estimate. An edit touching an active search restarts it. Unrelated edits leave it resumable.
- The budget counts cells dequeued by connectivity searches. A complete component can publish while another is still pending. Final label updates, compound creation, edits, checking ready chunks and the separate stress and blast calculations are outside that budget. A change in one large connected structure can still require visiting all of it. This in-memory index does not subscribe to world edits or persist structure state.

Run `mvn -pl voxel-physics -am -Dtest=StructuralIndexTest,PhysicsTest,VoxelCompoundTest -Dsurefire.failIfNoSpecifiedTests=false test`. Seed 193 starts with eight 12-cell spans. Across 240 cuts, repairs and foundation changes the incremental result matched an independent flood from foundations at every edit. Excluding the initial build, the index visited 995 cells versus 14,784 input cells for full scans, with 68 detached cells and zero budget overruns. These are traversal counts, not wall-clock timings. A four-visit budget test used three overruns across an interrupted search, repair and renewed cut. The five-cell span detached only after its final visit.


## Structural loads and local failure (PHY-009)

In a fresh lab scene 1, press F. The demonstration applies 32 MN downward at (7, 4, 7) on top of the existing weight. The red cross marks the broken plank at (7, 2, 7). The banner reports compression of 33.12 MPa against a 30 MPa limit. The remaining 27 unsupported cells fall together. The independent stone tower stays standing. Press R to clear the marker and rebuild the scene.

`Destruction.analyzeLoads(Map<Cell, Vector3f>)` adds each registered cell’s mass times world gravity to any supplied force in newtons at its centre. It returns per-mode stresses, support forces and deferred cells without editing the world. The optional material keys `compression`, `tension`, `shear` and `bending` each accept 1–10¹² Pa and inherit the material’s `strength` unless specified. For example, `material.timber.shear=4000000 Pa` changes only timber’s shear limit.

`Destruction.fracture(forces)` runs the analysis and removes at most one non-foundation cell whose stress exceeds its limit. The highest stress-to-limit ratio wins, with ties resolved by X, Y, Z and mode order. The connectivity index then detaches unsupported components under its normal budget. Run a new analysis for any further failures. Missing structural readiness anywhere along a component or its face boundary defers that whole component. Components without foundations are also deferred to connectivity handling.

### Model and limits

- For one or more than two foundations, a deterministic shortest-path tree or forest carries forces and moments toward the supports. Each transfer adds the lever-arm cross force. A cantilever member is checked at its support-side node.
- With exactly two foundations, a shortest path between them forms a simply supported span. Branch loads feed that path. The solver balances transverse moments, splits axial reaction equally and checks both sides of each interior node. A central point load P over length L gives peak moment PL/4, compared with PL at the root of a tip-loaded cantilever.
- With occupied volume V, use equivalent square side s = ∛V, area A = s² and section modulus Z = s³/6. Axial stress is signed force divided by A, positive for tension. Peak shear is 1.5 times transverse force divided by A. Bending stress is transverse moment divided by Z.
- This is a static gameplay approximation. It omits torsion, buckling, combined stress interactions and elastic redistribution across redundant paths. Reinforcement changes material capacity and mass. Analysis visits the full registered scene separately from the connectivity budget.

Run `mvn -pl voxel-physics -am -Dtest=StructuralLoadsTest,StructuralIndexTest,PhysicalMaterialsTest,PhysicsTest -Dsurefire.failIfNoSpecifiedTests=false test`. The 4 m fixtures use zero gravity and deliberately weak bending limits of 120 Pa for timber and 180 Pa for stone. At 4 N both survive. With 1 N increments the first failing loads were as follows.

| Fixture | Timber | One critical cell replaced with stone | Original failure |
| --- | ---: | ---: | --- |
| Cantilever, tip load | 6 N | 7 N | First free member breaks, three cells detach |
| Bridge, central load | 21 N | 31 N | Midspan breaks, both anchored halves remain |

Tests also cover off-centre reactions, gravity, axial reversal, reduced cross-sections, material validation, stable failure selection, unrelated structures and unknown boundaries.

## Offline Sandbox bridge collapse (PHY-010)

Build a straight deck of 3–15 full wood or plank blocks along X or Z. Put a full stone abutment at each end, at deck height. Leave the top and both sides clear, and leave 1–12 air blocks below every deck cell down to a level solid floor. On foot in offline Sandbox, capture the mouse, aim at a deck block within six blocks, and press **B** (rebind **Load timber bridge** in controls). The load deliberately breaks the bridge. Stand clear of the drop.

For a five-block example, place the deck at x=6…10, y=80, z=9 with stone at x=5 and 11. Use a stone floor at y=76. The deck lands intact at y=77. Both abutments stay in place. Once settled, the blocks are normal editable terrain again.

- Only explicitly edited decks qualify. The command refuses unloaded cells, side branches, fractional blocks, models, obstructed drops, insufficient edit capacity and occupied paths. Player and city entity checks cover each cell. Vehicle clearance is conservative. City games have no bridge command. Multiplayer Sandbox uses the server validation described below.
- The owner stages a local structural scene with two foundations. Two downward 8 MN gameplay loads must overload both end timbers. Severing both seat connections in that scene leaves the complete deck, including the failed timber, as one unsupported compound. Only the owner writes to live terrain. Structural membership is limited to this template. Neighboring structures and the strength of the abutments are outside the calculation.
- The compound falls vertically under game gravity (24 m/s²) at 120 Hz. Frame input is capped at 0.1 s. The deck stays level and snaps to the voxel grid on first floor impact. There is no bounce, rotation, debris damage or transport of riders. A blocked or unloaded path pauses the fall, hides its preview and keeps the timber pending until the original landing is available.
- `LocalGame` accepts one active command and requires consecutive positive IDs. `SurvivalWorld` validates both batches against edit capacity before removing the deck, reserves the source cells and keeps space for settlement during ordinary mining. Settlement rechecks every column. The owner commits these permanent moves without an editor undo snapshot. Empty landing cells can therefore contain more than 8,192 prior fractional air edits in total. Neither batch produces drops or consumes inventory.
- The existing temporary-file save includes the terrain edits and bridge state together. Offline versions 3–9 remain readable. Saves that have accepted a bridge command use v10, with a CRC-checked extension of 19 bytes plus 24 per pending cell. It stores the last ID, source coordinates and materials, drop distance and completed tick count. Reopening reconstructs the compound and replays those ticks before new commands. This assumes equivalent physics settings, ignores fractional frame time and requires a v10-capable reader. At rest only the last ID remains alongside the normal terrain edits.

Run `mvn -pl distribution -am -Dtest=BridgeFallTest -Dsurefire.failIfNoSpecifiedTests=false test`. The tests reopen temporary offline saves at detachment, in flight, while blocked and at rest. They check both axes, unloaded chunks, occupancy, invalid geometry, city and repeat-command rejection, history limits, truncated records and checksum errors.

One local JUnit run on OpenJDK 21.0.13 used seed 42 and generator 6 with a loaded 16³ test chunk, four planks, one wood block and a three-block drop. Detachment took 2.00 ms. The 496-byte pending world reopened in 9.05 ms including chunk replay and sandbox startup. After saving again at tick 12, the remaining 48 ticks took 4.93 ms and the settled world occupied 459 bytes. These single-run timings exclude rendering and file sizes exclude the city sidecar. Across every save boundary the combined world, pending span, inventory and drops held ten planks and three wood blocks. The two stone abutments, floor and an independent stone block survived.

## Rigid-body diagnostics (PHY-011)

In `--physics-lab`, press **F3** to start or stop collecting. **O** replaces one running frame's elapsed time with exactly one second while diagnostics are enabled. At 120 Hz with an empty clock, the frame runs five ticks and retains 115. Later frames serve the backlog before any time is lost. Space pauses both simulation and catch-up, ignoring elapsed pause time. R clears the scene, clock and measurements, keeping the active tab and diagnostics setting.

The panel gives the latest completed tick and the worst observed tick, including the most expensive phase of the latter. In views 1, 2 and 5, cyan labels identify parent bodies. Orange dots mark contact patch centres before correction. Yellow arrows show the projection of the normal from body B toward A. Moving and kinematic bodies get label priority. Labels that overlap other labels, the failure marker or panel edges are hidden. Orbit or zoom to separate them. Trigger volumes can have labels even when their geometry is invisible. Water and cloth views show the rigid-world panel without projecting hidden bodies.

### Reproduce headlessly

After packaging, run the client with the following arguments. No display, account or terrain save is needed.

```sh
java -jar target/voxel-one-1.0-SNAPSHOT-client.jar --physics-diagnostics 60 16666667 > ticks.jsonl
java -jar target/voxel-one-1.0-SNAPSHOT-client.jar --physics-diagnostics 1 1000000000 > overload.jsonl
```

Arguments are the frame count (1–10,000) and elapsed nanoseconds per frame (0–60,000,000,000). The first example uses the defaults. Both run the initial lab scene with idle inputs. Each line is one completed tick with zero-based tick and frame indices. Frame budget fields repeat for every tick of the same frame. An idle frame emits one row with a null tick. In the second example ticks 0–4 all report `executed=5`, `deferredTicks=115` and `remainderUnits=0`. Each remainder unit is one billionth of a tick. A zero-time call to `PhysicsClock.advance` can drain up to five retained ticks.

- The clock's retained debt and collision work are separate. `ccdImpacts` counts swept impacts, capped at 256 per substep. If exhausted, the solver holds the last safe pose. `ccdUnservedSeconds` reports unchecked motion time, which does not enter the clock backlog.
- `phaseNanos` splits the timed portion of `PhysicsWorld.step` into integration including cache preparation, swept collision search and travel (CCD), grid rebuilds and queries (broadphase), contact solving including swept impacts, joint solving, trigger passes and sleep including final bookkeeping. The total includes observation overhead inside these phases. It excludes preparation of diagnostic IDs, construction of the completed report, replay hashing, input forces outside the world, character updates, fluids, deformables, rendering and output.
- `bodyIds` follows solver order. Fixed-topology replay IDs match the original indices. IDs stay with retained body identities during an observed lab session, with fresh numbers for new debris. Starting a new session or world restarts numbering. `contactVisits` counts solver visits including repeated iterations and sleeping contacts. `samples` records the first patch per child pair with parent IDs, child indices, world point and normal. Collection stops at 32 samples and flags any truncation. The collector keeps only the latest and worst reports.
- Use `replay.diagnostics(observer)` to attach a `PhysicsDiagnostics` instance, or pass null to disable it. Reattach after restoring a snapshot. Timings and diagnostic data are excluded from events, hashes and snapshots. Timing results depend on CPU load, compilation and garbage collection. The clock's five-tick limit bounds tick count, not wall time. Sustained overload can grow the backlog.

### Test evidence and cost

Run `mvn -pl voxel-physics -am -Dtest=PhysicsDiagnosticsTest,PhysicsReplayTest,PhysicsDiagnosticsBenchmark -Dsurefire.failIfNoSpecifiedTests=false test`. Tests compare all 360 hashes and event lists on the stack and bridge against headless steps at 30, 60 and 144 FPS with snapshot restoration. They also drain a one-second overload, force CCD exhaustion independently, check bounded contact capture and inspect compound IDs after support removal.

A local OpenJDK 21.0.13 run parsed 120 scene ticks from 60 frames. The seven durations summed to each tick total and 295 samples referenced valid parent IDs. The costliest tick was the cold first step at 33.42 ms, including 14.80 ms in broadphase. The following separate comparison uses the seed-186 fixtures, alternating collection off and on. Entries are medians across 11 batches of 360 steps after six warmup batches. Thread allocation uses the JDK management bean. Setup, replay hashing, drawing and JSON output are excluded. These observations are not performance thresholds.

| Fixture | Collection | ns per tick | Allocated bytes per tick |
| --- | --- | ---: | ---: |
| Stack | Off | 399,563 | 847,453 |
| Stack | On | 421,240 | 852,960 |
| Bridge | Off | 45,677 | 125,152 |
| Bridge | On | 51,086 | 125,784 |

## Rounded and convex rigid bodies, rolling and angular sweeps (PHY-012)

The rigid-body solver accepts these two additional collision shapes. Positions are centres of mass. Dimensions are in metres and mass is in kg. Zero mass creates a static body. Use a positive radius, width, height and depth, and a nonnegative half-segment length.

```java
var capsule = RigidBody.capsule(new Vector3f(0, .75f, 0), .25f, .5f, 1);
var prism = RigidBody.triangularPrism(new Vector3f(1, .45f, 0), .55f, 1.35f, .4f, 1);
prism.friction = .2f;
prism.staticFriction = .8f;
prism.rollingResistance = .02f;
```

- A capsule sweeps a sphere along local Y. The example has total height 1.5 m. A zero half segment gives a sphere. Inertia combines a uniform cylinder and two hemispheres, including their offsets.
- The convex solid is an isosceles triangle extruded along local Z. Arguments after the centre are half base width, full height, half depth and mass. The base is one third of the height below the centroid. Inertia uses the uniform triangular cross section and extrusion depth. The `halfSize` field encodes half width, centroid-to-base distance and half depth. Leave factory dimensions unchanged.
- All unordered pairs of boxes, capsules and triangular prisms support discrete and swept solid contact. A voxel compound dispatches each child as a box with the parent’s point velocity and inertia. Box pairs retain their existing separating-axis tests and contact clipping. The other pairs test face axes, edge crosses and capsule endpoint/edge axes. Their contact points come from projecting supporting features onto the opposing surface, with closest edge witnesses when needed. A small support tolerance stabilizes resting faces. Snapshots and hashes include shape, dimensions, inertia, resistance and cached contacts.
- `friction` remains the sliding coefficient. A negative static override inherits it. Each surface’s effective static coefficient is at least its sliding coefficient. Each pair uses the geometric mean for each coefficient. When a stopping impulse would exceed the static limit, the contact uses the lower sliding limit. Rolling resistance defaults to zero. The larger of the two rolling lengths times the normal impulse bounds the opposing angular impulse. The solver also clamps it at the amount needed to stop relative rolling. It leaves spin about the contact normal alone. Cached supports use the final accumulated load once per substep.
- Only the explicit rigid-body API creates the new shapes. The character’s own movement proxy, terrain blocks and lab renderer remain box-based. Ray queries and the character’s sweeps against these bodies use their shape. Trigger passages test translation at each segment's starting orientation plus actual final overlaps. A rotation-only pass through a trigger can be missed. Arbitrary user-supplied hulls, continuous joint corrections and deformable shapes are outside this solver.

### Thin surfaces and overload

The broadphase expands swept bounds by the maximum rotational arc, capped at the diameter. A rotating pair advances using the separating gap divided by a bound on closing speed that includes each angular speed times its reach from the parent centre. Near contact it bounds the second derivative of vertex separation on fixed and co-rotating planes. The latter allow two touching objects to turn together. Capsule skin radii remain constant offsets. The earliest solid impact advances every moving body to the same time, applies contact impulses and starts a new sweep from the updated poses. Pure rotation counts even with no centre travel.

The pair search allows 64 advances. A stall or exhausted search holds all bodies at the last checked time and reports the remaining seconds through `PhysicsDiagnostics.Tick.ccdUnservedSeconds()`. The separate 256-impact budget still applies. These limits can shorten travel under extreme angular speeds or dense piles. Floating-point rounding, micrometre contact tolerances and the 0.002 m support margin limit accuracy at very small scales and large coordinates. The tests use metre-scale geometry with 0.01 m obstacles.

Run `mvn -pl voxel-physics -am -Dtest=ShapeSweepTest,ShapeResistanceTest,PhysicsReplayTest,StackDriftTest -DstackDrift=true -Dsurefire.failIfNoSpecifiedTests=false test`. The 120 Hz fixtures include a 4 m beam making a half turn with clear endpoints, a 480 m/s capsule, reversed body orders, a clear spin, a rounded corner miss and an exact graze. A 12,000 rad/s probe intentionally exhausts the advance budget and compares its orientation with an independent translating body at the same served time. Resistance checks compare 10 N and 30 N loads on a 1 kg prism under 24 m/s² gravity and roll a horizontal capsule with and without resistance.

In the 720-tick asymmetric fixture the 1 kg prism starts at 5 m/s with −13 rad/s about Z. It tips onto a sloping face, reaches 1.98783 rad and sleeps at x=1.71158 m, y=0.33996 m. All three nearby cubes sleep with maximum displacement 0.0000041 m. No motion time was withheld. The separate seed-186 four-box stack stayed asleep for all 7,200 measured ticks after 360 settling ticks, with zero measured translation. Use the PHY-001 benchmark above for same-host comparisons of step cost and allocation.

## Truck test route (PHY-013)

Start `--physics-lab` and press **5**. Use **Up** for throttle, **Down** for reverse, **Left/Right** to steer and **Left Shift** for the service brake. **C** swaps between empty and loaded and restarts the route. **R** restarts with the current cargo. **Space** pauses, **F3** shows rigid-body diagnostics and **F10** records. Returning to scenes 1–4 resumes the separate playground.

Follow the yellow line onto blue ice at x=16–34 m. Leave room to brake. The 0.9 m crest ahead can unload the wheels at speed. Slow to about 8 m/s (29 km/h) for the left bend and follow it to the chequered finish. If you leave the elevated track, use R. The trees, grass, lane markings and posts are visual references. The HUD reports signed speed, cargo, braking and each wheel's surface, suspension compression, longitudinal slip speed and available grip in kN. FL and FR are front left and front right. RL and RR are rear left and rear right.

### Model and limits

`TruckController.apply` supplies forces once before each 120 Hz `PhysicsWorld` step. Local +X is forward, +Z is right. The route uses 9.81 m/s² gravity and fixed, full-width road colliders on layer 1. The other playgrounds and Sandbox Jeep keep their existing controls and physics.

- The chassis and cab weigh 1,200 kg. Four 200 kg rear cargo cells raise the centre of mass from 0.20 to 0.52 m above the chassis reference and move it from x=0.10 to −0.34 m. `VoxelCompound` recomputes inertia including products of inertia. The 2.72 m wheelbase and rear hitch stay fixed in chassis coordinates.
- Wheel rays follow the chassis down axis. A spring (40 kN/m) and damper (4 kN·s/m) support each compressed wheel. Tyre forces use relative contact velocity including angular motion. Longitudinal slip compares wheel peripheral speed with road speed. Lateral slip opposes motion across the steered wheel. The combined force is limited to normal load times 0.95 for asphalt, 0.12 for ice or 0.55 for other materials. All forces act at the road contact and contribute chassis torque.
- Four driven wheels each supply up to 980 N·m with torque tapering to zero at 60 rad/s. Service braking cuts drive and applies up to 2,600 N·m per wheel without reversing wheel spin. Airborne wheels can spin under torque but supply no tyre force. This simplified drivetrain omits gears, differentials and ABS. The truck payload is fixed to its body. The optional trailer carries a separate movable load. Vehicle state lasts for the current session. Wheel and driver state live outside rigid-body snapshots. Each test starts with a fresh controller and world.

### Reproducible comparisons

Run `mvn -pl voxel-physics -am -Dtest=TruckControllerTest,WheelContactTest,TruckBenchmark -Dsurefire.failIfNoSpecifiedTests=false test`. For both comparisons the truck settles for three seconds with the brake on. The fixture then sets chassis speed and matches all four wheel speeds to free rolling before applying the same inputs.

- From 8 m/s the empty truck slowed below 0.1 m/s under full braking in **3.795 m on asphalt** and **26.099 m on ice**.
- Starting at 9 m/s on asphalt, one second of 55% right steering without throttle or braking produced the following measurements.

| Bed | Lateral centre-of-mass travel (m) | Final heading (rad) | Peak roll (rad) | Peak lateral slip (m/s) |
| --- | ---: | ---: | ---: | ---: |
| Empty | 2.278 | 0.536 | 0.050 | 0.841 |
| Loaded | 1.670 | 0.551 | 0.124 | 1.312 |

Other fixtures verify mixed road materials, the combined grip bound, airborne torque without traction, recontact, pause and restart. A headless steering test drove the loaded truck through the bend to x=95.86 m, z=−49.01 m. The native smoke test uses keyboard input to drive both loads, steer, brake on ice and restart. It captures `physics-vehicle.png`. The current F10 clip covers the weather cycle in scene 4.

On OpenJDK 21.0.13, median headless time per route tick was **1.091 ms empty** and **1.118 ms loaded**. The opt-in benchmark alternates both configurations, using three warmup runs and seven measured runs per load. Each run starts on a fresh route and applies full throttle for 360 ticks. This measures the complete controller and world step, excluding setup, drawing and recording. The trucks cover different distances at full throttle. Timings are observations on one host.

## Trailer and powered cargo lift (PHY-014)

In scene **5**, press **C** to load the truck and **T** to restart with a trailer. Drive straight with **Up**, then press **L** as you approach the blue ice. Watch the turquoise crate rise and the HUD show actual and target lift height, positive motor work and hitch angle. Brake with **Left Shift**. **L** also lowers the crate. **B** cuts lift power and pulls the trailer rearward with a 1,200 N·s test impulse to overload the hitch. The unpowered carriage can drop onto its lower stop. Use **R** to rebuild the truck and trailer at rest with coincident anchors, fresh suspension and lowered cargo. There is no moving reattachment. **T** returns to the truck alone. **C** and **R** retain the selected trailer configuration.

The 600 kg trailer has two free-rolling wheels with the same surface model as the truck. Only the truck wheels brake. The hitch permits ±60° yaw and locks pitch and roll. The 250 kg carriage includes the strapped load and travels 0–1.5 m along the trailer's up axis. Its motor is rated for 7 kN, 0.75 m/s and 3.5 kW. The hitch releases above 50 kN or 50 kN·m and the carriage guide above 18 kN or 18 kN·m. The tyres use ray contacts. The tongue and lift rods are visual details. This setup models a secured load, without cargo pickup, loose contents or hydraulic pressure.

### Solver and scope

`TravelJoint` takes two local anchors, an axis in matching local frames and lower and upper travel limits. Use `HINGE` for signed twist in radians or `SLIDER` for distance in metres. The joint starts passive. Set ratings with `motor`, command a clamped position with `target` and set independent reaction limits with `releaseAt`. Each row accounts for the anchor lever arms and world inverse inertia. Passive stops correct penetration and cancel outward velocity while allowing travel away from the stop. The speed setting limits the requested velocity. External loads can back-drive the motor. Overload uses the accumulated linear impulse and angular couple divided by the substep duration. A broken joint stays inactive.

Each physics substep resets the absolute motor impulse and positive work counters once. Across all solver iterations their respective budgets are effort × time and power × time. For motor impulse `j`, dynamic velocity along the constraint `v` after passive response, and inverse effective mass `k`, the kinetic energy change is `j v + k j² / 2`. The solver limits positive work before applying the impulse. Braking earns no credit, even if a single impulse reverses direction. Passive constraints and geometric pose corrections are outside these budgets. The HUD sums positive motor work at 120 Hz. It excludes electrical losses.

Limits are discrete. Keep per-step rotation small enough to avoid crossing the signed angle discontinuity at ±π. Joint projection happens after swept motion and can leave small residuals or move bodies into nearby geometry. Rigid-body snapshots preserve frames, limits, ratings, targets and broken state. Wheel history, route input and the cumulative HUD reading belong to the lab controller outside the snapshot.

### Reproduce the tow

Run `mvn -pl voxel-physics -am -Dtest=TravelJointTest,TrailerRigTest,TrailerBenchmark -Dsurefire.failIfNoSpecifiedTests=false test`. Tests cover both ends of travel under momentum, local alignment, rated hold against gravity, overload, reset, snapshots, zero power and reversals. Motor bounds are checked at 120, 240 and 480 Hz with 1, 10 and 40 solver iterations.

In the 660-tick tow, the loaded truck drove at full throttle for 500 ticks. The lift started at tick 180. The front tyres reached ice while the trailer was still on asphalt, then the trailer wheels reached ice too. Full braking lasted 160 ticks with 60% left steering for the first 55. Speed fell from **9.079 to 7.630 m/s**. The cargo rose **1.466 m** in world space before braking. Final slider travel was **1.499 m**, total positive motor work was **5.566 kJ** and maximum hitch separation was **0.0133 mm**.

On OpenJDK 21.0.13 the median step took **1.044 ms** with the loaded truck alone and **1.096 ms** towing and raising cargo, about 5% more. The benchmark alternates the two setups for three warmup and seven measured runs each. Each run starts on a fresh route and holds full throttle for 360 ticks. Timing includes control and physics, excluding setup, rendering and recording. Different vehicle masses produce different trajectories. These measurements describe one host.

## Basin and river gate (PHY-015)

Start `--physics-lab` and press **3**. The dark blue basin holds 121.6 m³. The cyan channel holds 86.4 m³. The gate starts closed on the chunk boundary between x=15 and x=16. Both grids use world metres.

1. Press **V** to open the gate. The raised channel floods the basin. Watch the yellow float and the positive flow reading.
2. Press **H** to lower the channel bed by 2.2 m. The water stays in the channel as the bed moves, then the basin drains through the same openings. Flow changes sign.
3. Press **V** again to close the gate. Exchange stops while waves and the float settle. **H** returns the channel to its original height. **R** resets the scene.

The HUD shows flow into the basin in m³/s, volume on each side, total volume and signed error from the initial total. The mean levels are volume divided by wetted plan area plus bed elevation. The basin estimate omits the float's occupied volume. A solid partition protects the dry timber control from water. The erosion strip uses a separate water field.

### Exchange and displacement

Construct `WaterCoupler` after filling the two grids. Supply their integer origins and a loaded-chunk predicate. Register each east-facing basin outlet with its world Y and Z. The lab owns both grids, so both sides are always available. It opens twelve faces, y=1–3 and z=4–7. At 120 Hz the coupled step updates hull occupancy and buoyancy, advances cellular and shallow flow, then exchanges water in ascending basin cell order. Closed, solid, fully occupied or unavailable faces carry no flow. `ChunkPos.fromBlock` resolves both sides, including negative coordinates.

The sill starts at the higher of the outlet floor and channel bed. A hull covering the full outlet width at the sill raises it to the hull top, closing the face in both directions if no opening remains. A linear relaxation moves up to `min(0.5, 2 dt)` times the difference in water heights above the sill over 1 m². A submerged outlet includes water in the connected column above it. The donor can only supply available water above the sill. Incoming basin water is limited by the receiving cell's free capacity. Later faces see updated volumes. Withdrawal reduces both shallow momentum components in proportion to remaining depth. Returning water enters at rest. Each `ledger()` entry reports paired, opposite m³ transfers from the last exchange. `totals()` independently sums cellular water, shallow volume and retained excess in double precision.

An upright box reduces each intersected cell's capacity by its overlap volume. Flow uses the free height profile in partially occupied cells. A hull just touching the water surface displaces zero volume. Fully covered faces block both cellular flow and displacement searches on all three axes. A six-neighbour search routes excess to connected free space. If the compartment is full, the source retains the unplaced amount outside the cell array and retries on later steps. Moving the hull away restores capacity. Hydrostatic reconstruction estimates the submerged volume and centroid across columns. Buoyancy applies density × gravity × submerged volume there, including torque. The lab guides the float against rotation and applies velocity damping.

This coupling supports one upright rectangular float, unit cells, an east/west interface and a height field with no upper depth cap. Partly open faces use the same relaxation rate regardless of gap width. The model conserves water volume within float precision. Momentum and energy can change at the interface, during displacement and when the bed moves. The gate models head-driven exchange without resolving jets or pressure waves. Availability checks protect the interface only. The lab does not stream or persist fluid chunks or change live city terrain. The thermal experiment below uses the gate ledger and local water depth.

### Evidence and cost

Run `mvn -pl voxel-physics -am -Dtest=WaterCouplerTest,PhysicsFixturesTest,WaterBenchmark -Dsurefire.failIfNoSpecifiedTests=false test`. The native smoke harness also toggles **V**, **H**, **V**, checks the sign of flow and closed-gate conservation, and captures both water and timber states.

The 2,400-tick moving-hull test checks total volume on every tick against **max(0.000001 m³, 0.00001 × initial volume)**. The 208 m³ fixture allows 0.00208 m³. Maximum absolute error was **0.000159841 m³**. After 120 closed ticks the test opens for 480 ticks, closes for 120, lowers the channel and drains for 600. Basin water changed from **121.600 to 129.807 to 94.147 m³**. Repeated opening and closing followed. No water crossed the sealed partition. Additional tests cover the −1/0 and 15/16 chunk edges, either missing side, solid faces, dry and full cells, shared donors, sill elevation, withdrawal momentum, trapped water recovery, first contact with the water surface, buoyancy torque and moving a hull across an outlet to seal and reopen it in both flow directions. The existing intentional breach still triggers its containment assertion.

On OpenJDK 21.0.13, independent cellular and shallow steps took **72.8 µs** per tick versus **90.0 µs** coupled with the float and open gate, about 24% more. The benchmark alternates three warmup and seven measured runs per configuration. Each fresh run holds the float fixed for 360 ticks and lowers the bed halfway through. The medians include both water solvers and exclude world stepping, setup, HUD and drawing. These are single-host observations.

## Flood cooling, combustion and ice (PHY-016)

Launch `--physics-lab` and select **3**. Two timber samples start equally hot. The left sample stays dry behind the partition. The sample beside the gate touches floodwater when it reaches y=3.02 m. The readouts show temperature, remaining strength and cumulative smoke production for each sample.

1. Press **N** to start chilling the 1 kg sealed sample in front of the basin. The white fraction shows how much has frozen. Temperature pauses at 0 °C during freezing.
2. Press **V** to admit water from the raised channel. Compare the flames and smoke. Once the exposed sample falls below ignition temperature, it stops burning while the dry control continues.
3. Press **N** again to thaw the sample. **H** lowers the channel to drain the basin and **V** closes the gate. Use **R** to reset. The native smoke check captures this sequence before starting the storm.

### Model and accounting

`ThermalBody` stores mass in kg and energy in joules relative to 293.15 K. Pairwise conduction debits the hotter body and credits its neighbour by the same amount. Transfer is proportional to temperature difference, conductance and elapsed time, limited by the heat capacities to prevent overshoot. The sealed sample uses 2,100 J/(kg·K) for ice, 4,180 J/(kg·K) for liquid and 334 kJ/kg latent heat of fusion. Its heater and chiller deliver at most 200 kW, stopping at 20 °C and −10 °C respectively. Only accepted heat enters the ledger.

`FloodThermal.step` follows each `WaterCoupler.step` once. Each side of the gate is a well-mixed liquid reservoir, including any retained basin water. A transfer carries its donor's sensible heat and mass at 1,000 kg/m³. The water in the moving grids stays liquid. The sealed sample has its own mass and never contributes to the hydraulic total. The exposed timber exchanges heat with the basin in proportion to the water depth above a 2 cm lip in the upper outlet cell at (15, 3, 5). Contact reaches 18 kW/K at 10 cm depth. The dry control receives the same heater input and has no water contact.

`TimberFire` takes a 0.01 m³ timber sample from `PhysicalMaterials` with density 600 kg/m³ and specific heat 1,700 J/(kg·K). Each starts at 610 K and receives 60 kW for six seconds. A fixed effective heat capacity represents the original sample throughout burning. The 12% moisture fraction stays in the inert residue. Above 560 K combustion consumes up to 0.06 kg/s, limited by remaining dry fuel, oxygen and available thermal capacity below 1,473.15 K. Each kg of fuel consumes 1.4 kg of oxygen and produces 0.2 kg residue, 0.12 kg smoke and 2.08 kg other gases. The model credits 30% of the 12 MJ/kg chemical heat to the timber and 70% to the lower gas layer.

Each gas layer has a fixed effective 1.2 kg air mass, 1,000 J/(kg·K) specific heat and initially 0.28 kg oxygen. Timber conducts heat to the lower layer at 130 W/K. Hot gas rises through an open passage by exchanging a fraction of the two layers' energy, smoke, combustion products and oxygen. Ventilation replaces upper-layer gas with ambient air and tracks expelled heat and species. Thermal storage change equals heater input plus combustion heat minus chiller removal and net vent losses. The HUD reports the residual in joules. Separate checks account for oxygen, reaction products and water mass.

`remainingSolid()` returns a local material and section for `StructuralLoads`. Density reflects remaining mass. Strength decreases with unburnt fraction and temperature above 100 °C, with a 5% floor. Cooling reverses thermal softening while consumed fuel stays lost. The shared material registry is unchanged. The experiment uses accelerated rates and enlarged visual samples. It omits evaporation, ice expansion, detailed gas chemistry, flame propagation between objects, automatic collapse and persisted city edits. The standalone cellular fire example remains available separately.

### Evidence

Run `mvn -pl voxel-physics -am -Dtest=ThermalTest,ThermalBenchmark,WaterCouplerTest,PhysicsTest -Dsurefire.failIfNoSpecifiedTests=false test`. The 1,440-tick fixture opens the gate at tick 240, lowers the channel at 840 and closes at 1,200. The float stays fixed. The cup completes two freeze–thaw cycles. Each tick checks bounds and conservation.

| After 12 seconds | Dry control | Flooded timber |
| --- | ---: | ---: |
| Temperature | 883.49 K | 294.95 K |
| Fuel burned | 0.720 kg | 0.155 kg |
| Smoke produced | 86.4 g | 18.6 g |
| Remaining strength | 15.84% | 97.06% |
| 700 kN axial load on the same section | Failed | Held |

The exposed timber transferred 4.1392 MJ to water. Heater input was 1.5972 MJ and combustion released 10.5000 MJ. The chiller removed 0.8772 MJ and ventilation removed 6.6616 MJ, leaving a 4.5584 MJ storage increase. Peak ledger error was 1.31 × 10⁻⁸ J against a 0.001 J test limit. Other tests cover conduction equilibrium, liquid enthalpy transfer, oxygen starvation, sealed and open convection, burnout and eight repeated partial and full phase cycles.

On OpenJDK 21.0.13 the same hydraulic run took a median **27.74 µs/tick** with water alone and **28.41 µs/tick** with thermal simulation, about 2.4% more. Directly timing the thermal call gave **0.263 µs/tick** including timer overhead. The benchmark alternates nine warmup and fifteen measured runs per configuration, 1,440 ticks each, excluding setup, rigid-body stepping, HUD and drawing. The total difference is sensitive to timing noise. A shorter preliminary run even reversed the ordering.

## Storm, drainage and fire spread (PHY-017)

In **3**, press **S** to start an eight-second rain pulse. Water travels from the catchment on the right through the channel and into the building. Watch the pillar at the near end of the doorway. Its footing narrows as water washes away soil. The red pillar has detached. The dry control to the left shows how quickly heat can ignite a second piece of timber. Compare it with the lower timber inside the building.

Press **A** to replay the same rain with a pump and pipe. The outfall on the right carries water and sediment away. The building stays dry and its footing holds. The timber inside now catches fire too, since water no longer cools it. **S** and **A** always start fresh runs. **Space** pauses and **R** returns to the original gate and heat experiment. The native smoke test captures `physics-storm.png` and `physics-drain.png`.

### Where the water and soil go

- Rain supplies 22 m³/s for 8 seconds. The catchment absorbs up to 2.5 m³/s until 12 m³ is stored in soil. A pump can draw 20 m³/s from the remaining surface water into a 4 m³ pipe. The outfall first drains up to 18 m³/s of water already in the pipe. A full pipe restricts the next pump stroke. With no power or no pipe capacity, no pumping occurs.
- Ponding above 1 m³ feeds up to 22 m³/s into six shallow cells at the channel's far end. The channel starts with 24 m³, 0.5 m below the sill. The opening across x=15/16 links it to a dry 8 × 6 m floor. A no-rain control with an open door and a rainy control with a closed door both stay dry.
- Water balance includes the soil, pond, pipe, outfall, channel, building and any trapped water. The model accounts for accepted inflow and paired gate transfers in double precision. In this connected, unobstructed fixture, each reservoir carries a small float storage discrepancy into a wet cell with room on both sides. Correction stops above four float spacings of that reservoir's expected volume. The largest pre-correction discrepancy was 0.00000255 m³. The test checks actual stored volume on every tick against the PHY-015 tolerance.
- Runoff detaches 0.15 kg of sediment per m³ of excess rain from a 40 kg supply. Incoming doorway flow scours another 0.8 kg/m³ from a 50 kg bank. Transfers carry proportional suspended loads. Surface, channel and indoor sediment settles at 8% per second. Sediment left on a dry pond bed deposits there. The outfall exports its share. Once 12 kg of bank soil has gone, `Destruction.setFoundation` withdraws support at (15, 2, 9). A connectivity scan detaches three masonry cells as one dynamic body. The protected pillar at (15, 2, 2) remains anchored.
- Rain enters at 10 °C. Soil, pond, pipe and outfall stay at rain temperature. The channel and building exchange water, sensible heat and sediment through the same gate ledger. Each timber pair has a 6 kg source initially at 610 K and a 0.6 kg neighbour at 293.15 K. They conduct at 300 W/K. Only the indoor neighbour touches water, with conductance increasing to 1,500 W/K at 10 cm local depth. All four samples use the PHY-016 reaction, oxygen and vent balances. The heat residual includes rain input, discharged heat, combustion and vent losses. Mechanical pump work and gravitational energy are outside the thermal balance.

### Reproduce and compare

Run `mvn -pl voxel-physics -am -Dtest=StormTest,StormBenchmark,WaterCouplerTest,ThermalTest -Dsurefire.failIfNoSpecifiedTests=false test`. Each main test applies 176 m³ of rain and measures 3,600 ticks at 120 Hz. Peak depth is the largest **mean indoor depth over 30 seconds**. It can keep changing after rain stops.

| Measurement | No drainage | Pump and pipe |
| --- | ---: | ---: |
| Peak indoor depth | 1.44389 m | 0 m |
| Soil / pond / pipe at 30 s | 12 / 1 / 0 m³ | 12 / 0 / 0 m³ |
| Channel / indoor water | 117.6933 / 69.3067 m³ | 39.15 / 0 m³ |
| Discharged water | 0 m³ | 148.85 m³ |
| Sediment still in ground and bank | 15.4 kg | 65.4 kg |
| Suspended / deposited / exported | 11.6739 / 62.9261 / 0 kg | 0.3338 / 1.9916 / 22.2746 kg |
| Near footing | Failed at 5.492 s | Held |
| Indoor neighbour ignition / fuel burned | No ignition / 0 kg | 7.025 s / 0.528 kg |

The dry neighbour ignited at 7.025 s in both runs. Across the two runs the largest absolute errors were 1.45 × 10⁻⁷ m³ water, 3.44 × 10⁻¹² kg sediment and 0.000084 J heat. Other tests cover pipe blockage, power loss, pause, replay from a clean scene and actual movement of detached masonry.

On OpenJDK 21.0.13 the opt-in benchmark cycled through the same building, thermal pairs and channel with no rain, unprotected rain and pumped rain. Three warmup runs preceded five timed runs per mode. Each run sampled 1,440 ticks from a fresh scene, including the first 12 seconds of hydraulic, thermal, structural and rigid-body work. Setup, HUD and drawing were excluded.

| Per-tick latency, 7,200 observations per mode | Median | 95th percentile |
| --- | ---: | ---: |
| No rain | 56.4 µs | 95.0 µs |
| No drainage | 55.8 µs | 478.6 µs |
| Pump and pipe | 55.8 µs | 77.6 µs |

The unprotected case includes moving debris and contact solving. These timings describe one host. This accelerated lab uses a lumped catchment, a single pipe and a fixed opening. It has no pressure network, infiltration recovery, sediment feedback into channel geometry, spatially resolved gas transport or city persistence. The cutaway and timber sizes illustrate the model. The fluid grid excludes the exterior pillars, and detached masonry does not obstruct the opening.

## Regional gusts, snow and ice (PHY-018)

Select **4** and press **W**. Over 8.5 seconds a gust pushes the hanging cloth, cable and rooted stems. Snow collects, a water film freezes, the snow melts and the film thaws. Use **I/J/K/L** to walk and **U** to jump. The HUD reports wind speed, surface temperature, cover and grip at the yellow walker. Try changing direction on ice. **P** switches PBD and XPBD, **G** toggles the particle compute demonstration, **Space** pauses and **F10** records.

In **5**, press **W** to try the same cycle while driving. The weather readout samples the truck centre. The wheel rows show available grip in kN at individual contact points. Drive on asphalt and brake with **Left Shift** before reaching the permanently icy blue section. **T** adds the passive trailer. Switching between scenes 4 and 5 carries the same weather frame. Other scenes suspend its clock. The uniform wind setting in scenes 1–3 stays independent, including when the regional cycle is cleared. Press **W** during a cycle to clear it immediately, or after thaw to replay it. Restarting the truck retains the weather. **R** in scene 4 rebuilds the lab.

### Model and scope

`RegionalWeather` uses a seed and a 120 Hz tick. Two smooth spatial waves set the arrival delay, from zero to half a second, and local intensity. Each frame can be sampled repeatedly at world X/Z coordinates with no mutable random stream. Seed 203 drives the lab. The gust builds for 0.75 s and fades by local second 4. `Deformable.step` relaxes each free point's velocity toward the field at that point. The cloth, slack cable and stems use drag rates of 2.4, 1.2 and 2 per second respectively. The cloth header, cable ends and first two nodes of each stem have zero inverse mass. Elastic recovery pulls stems upright.

The prescribed weather cycle uses two `ThermalBody` samples. Snow accumulates over 1.5 seconds, scaled by regional cover. The reference snow layer starts at −10 °C. A 1 kg/m² surface film starts at 5 °C. It cools from local seconds 2–4 under a 210 kW/m² sink capped at −10 °C. Snow receives 240 kW/m² from second 4 and the film receives 210 kW/m² from second 6, each capped at 5 °C. The accelerated heat inputs include the latent heat plateau. The profile is computed once and interpolated at local arrival times.

The grip multiplier is `(1 − 0.42 × snow) × (1 − 0.72 × ice)`, where both cover fractions range from zero to one. Each truck and trailer wheel samples the actual ray hit and scales the road material coefficient before limiting combined longitudinal and lateral force. Airborne wheels have zero grip. Thaw restores each substrate's original coefficient, including permanent ice. The walker scales horizontal control response on the ground. Jump and airborne response stay unchanged.

This lab experiment models horizontal wind and surface films. It omits aerodynamic occlusion, snow depth geometry, meltwater runoff and snowfall feedback into terrain or city services. Road tint samples each road slab's centre. The weather clock, deformable state and wheel state live outside rigid-body snapshots. The lab does not persist them or change sandbox movement.

### Reproduce the cycle

Run `mvn -pl voxel-physics -am -Dtest=WeatherTest,WeatherBenchmark,TruckControllerTest,TrailerRigTest -Dsurefire.failIfNoSpecifiedTests=false test`. The headless fixture repeats 1,080 ticks at synthetic 30, 60 and 144 FPS. Every tick compares SHA-256 of field samples, particle positions and velocities, and six wheel grip, spin and traction readings on a stationary suspension fixture. Tick 540 produced `f9ca3969bf81bc3624a598b8a8c05246b37e88079bd7e07d3244a0e90010e5ac` on OpenJDK 21.0.13. Seed 204 changes the trace. Tests also cover a negative-coordinate boundary, pause, clearing, scene switching and the production scene 4 simulation path.

The XPBD gust produced maximum downwind offsets from calm of **2.476 m** for cloth, **1.195 m** for cable and **1.056 m** for stems. All pins remained exact under both solvers. For the braking comparison the empty truck settled for three seconds, then started at 6 m/s with matching wheel speeds. Each run held the selected weather frame fixed on asphalt until speed fell below 0.1 m/s.

| Surface | Weather tick | Stopping distance |
| --- | ---: | ---: |
| Dry | Off | 2.3700 m |
| Snow only | 240 | 2.8905 m |
| Ice only | 720 | 6.8909 m |
| Thawed | 1,020 | 2.3700 m |

On OpenJDK 21.0.13 the median tick cost was **42.03 µs calm** and **47.95 µs active**, about 14% more. The benchmark alternates five warmup and nine measured runs of 1,020 ticks per condition. Timing covers the three wind probes and six stationary tyre queries. It excludes setup, world stepping, soft-body and SPH updates, rendering and recording. These are observations on one host.

The native smoke run exercises both solver settings, GPU integration and the **W** cycle. It checks movement of all three probes, fixed pins, snow, ice and recovery. It saves `physics-cloth-sph.png`, `physics-weather-ice.png` and `physics-weather-thaw.png`. The F10 recording now covers scene 6.

## City street wear and repair (PHY-019)

In **Voxel City One**, open the isometric inspector, select a public street and choose **Repair** below Delete. The mayor pays $4 per damaged cell through the road spending account. The receipt shows the number of cells, cost and lowest remaining support on the section. A second click before new damage costs nothing. Missing streets and insufficient funds leave the subgrade and budget unchanged. Regrading clears compaction, ruts and slope movement. It leaves water in place so a repaired street can still be slow.

### From weather to travel time

The city samples the terrain seed's `RegionalWeather` at road cell centres. One 0.1 s city step advances twelve 120 Hz weather ticks. The experiment repeats once a minute of simulation time. Snow starts melting after four seconds. During the melt, each step adds the drop in regional snow cover to soil saturation, reduced by up to half with compaction. Paving admits 40% as much water as dirt. Between melts saturation drains at 0.025 per second. A road built after the melt starts dry.

Both lane and approach travel charge the current cell's time multiplier **after** choosing walking, riding or paid passenger speed. A successful movement of at most 25 cm contributes its actual horizontal distance to the midpoint cell. Waiting contributes zero. The wear calculation never calls the fare or fuel system. For each metre, the equivalent load is 1 for motorised passengers, 0.35 for mounts or 0.025 for walkers. Paving carries a quarter of this load into the soil. Repeated passes compact the remaining pore space and deepen tracks faster when wet. Wet loads also creep on slopes, proportional to the largest pre-grading height difference to a cardinal neighbour, capped at two metres.

Support starts at 1 and loses up to 0.24 from saturation, 0.14 from plastic compaction, 0.28 from rutting (18 cm maximum) and 0.22 from lateral movement (12 cm maximum). Time per metre is multiplied by `1 + 1.6 * (1 - support)`. These are gameplay coefficients. Displacement is a scalar damage measure. It does not move voxel geometry or solve a building foundation. The city uses the same weather field as the lab with its own clock. The city has no rendered snowfall or separate hydrothermal simulation. The route planner, freight economy, rail simulation, procedural stress grid and sandbox vehicles are outside this model.

### What survives a save

A crossing has one physical record. Repainting preserves it. Deleting a road removes only cells with no surviving owner. The authoritative city file uses version 18 (magic `0x43495442`) for active state. It adds the 600-step phase, fractional step remainder and a sorted list of at most 8,192 cells. Each entry contains x, z and four floats. Loading rejects duplicate or missing road references, invalid counts, out-of-range values and non-finite numbers. Older saves start with intact dry roads and phase zero. Saving an empty wear state still uses version 17. Unversioned full-frame streams identify extended frames with a leading byte 18.

The server's join and update messages retain the explicit version 17 city snapshot. The owner applies travel cost and reports repairs through command 16. On protocols 30, 31 and BRICKS, the client requires the exact successful greeting `Welcome <normalized username> [road-repair-v1]` before sending command 16. Legacy clients ignore this text. When the marker is absent, Repair displays an update notice locally and other commands stay available. Serialized road state determines cost and support under the same traffic. A city reload can replan jobs, trades and transient lane queues, so arbitrary future itineraries and company fuel purchases can diverge.

### Reproduce the service comparison

Run `mvn -pl voxel-city -am -Dtest=RoadWearTest,RoadWearBenchmark -Dsurefire.failIfNoSpecifiedTests=false test`. Run `mvn -pl distribution -am -Dtest=ProtocolCompatibilityTest,CityMultiplayerTest -Dsurefire.failIfNoSpecifiedTests=false test` for the TLS compatibility checks and live owner response. The road fixture uses the default terrain seed, a 1,200 s day starting at 02:00 and an isolated dirt street from (90, 90) to (120, 90). It equips a real private bus provider and fixes the passenger itinerary. Over 40 calls of 0.1 s, including one initial waypoint, the same fare and 351 fuel inventory units bought **23.2791 m dry** and **17.4882 m wet**. At cell (94, 91) after six wet passes, saturation was 0.8083, compaction 0.2155, rut depth 61.15 mm and lateral movement 14.65 mm. Support fell to 0.6539 and travel time reached 1.5538 times nominal.

The reload test saves at step 52 plus 0.07 s during melting. It replays six more bus trips on the saved and live roads, compares all cells, fuel, travel distance and budget, then repairs 20 cells for $80 in each run. The 47.80 mm rut and 10.98 mm movement at (94, 91) return to zero while saturation stays at 0.5148. Both runs match on the next trip and after resuming the weather through step 63. The native inspector check repaired 22 cells for $88 and cleared a 0.185 mm track.

On OpenJDK 21.0.13, 40 warmups and 100 measurements gave the following single-host timings. Route trials alternate wet and dry trips and accumulate wear. Frame trials use the same wet city with 840 road records and exclude disk I/O, history, rendering and network transfer. The extension adds 16 bytes plus 24 per stored cell. Timings vary with scheduling, garbage collection and JIT warmup.

| Work | Median ms | p95 ms | Payload bytes |
|---|---:|---:|---:|
| Dry passenger trip | 1.689 | 6.165 | — |
| Wet passenger trip | 1.510 | 7.883 | — |
| v17 encode | 0.325 | 0.797 | 43,875 |
| v18 encode | 0.354 | 1.029 | 64,051 |
| v17 decode | 1.044 | 4.395 | 43,875 |
| v18 decode | 0.821 | 1.647 | 64,051 |

## Multiplayer Sandbox bridge collapse (PHY-020)

Build the same clear 3–15 block timber deck and level landing as in offline Sandbox. On a supporting surface, stand clear of the fall, aim at one visible deck cell within six blocks and press **B**. The client sends its usual movement update followed by the request. It displays the deck until the server places the landed timber. A denied request consumes no material.

### Ownership and ordering

- Sandbox servers advertise `Welcome <normalized username> [bridge-load-v1]` in the existing successful login message. City servers keep the repair greeting. Protocol 30, staging 31 and BRICKS keep their snapshot and roster layouts. The client subscribes explicitly after READY. The response supplies the server tick and last sequence for that account. A legacy peer receives ordinary voxel changes without extra physics messages. A client on a legacy server declines the action locally.
- A load contains a positive 64-bit sequence and three integer coordinates. The server accepts only a live authenticated Sandbox player with health, footing, clearance and no flight or mount. It raycasts from the last accepted pose using the server's terrain, models and voxel edits. It checks the hit, explicitly placed timber, stone seats, headroom, sides, floor, player occupancy and capacity for **both** batches. This inherits the existing server's pose validation. It does not validate the entire path used to reach that pose.
- The world owner serializes checks and mutations under the same monitor. It keeps 32 recent requests and replies per normalized account, with room for 4,096 accounts per world. Repeating the same sequence and target returns the original reply, including its original tick. Conflicting targets and older uncached sequences fail. New accounts fail closed at capacity. Saved worlds retain receipts and monotonically assigned deck IDs across restarts.
- One deck may fall at a time. The server builds the compound before removing the deck in a single batch. It reserves the shaft, seats and landing plus the required edit capacity against other writes. Occupied paths pause the simulation. The server runs fixed 120 Hz steps, normally grouped at the 100 ms server cadence, with up to one second of elapsed time per advance. Settlement places the original materials as one batch. Both batches use ordinary world publication and preserve global BRICKS revisions. Neither batch creates drops or takes inventory.

### Interest and persistence

Every subscriber within one chunk on each axis of **any** traversed chunk gets the complete body on entry. Subsequent changes carry only tick, body ID and vertical offset. Exiting interest or settling removes the body. Re-entry sends its current pose and materials again. Legacy and distant clients still receive the global voxel stream, so they retain the same revision sequence. The controls and solver remain limited to straight, level decks with vertical translation.

The owner saves moving and resting decks as described in the recovery section below.

### Reproduce the checks

Run `mvn -pl distribution -am -Dtest=NetworkBridgeTest,BridgeWireBenchmark,BridgeFallTest,BrickSessionTest,ProtocolCompatibilityTest,CityMultiplayerTest,HistoryProtocolCompatibilityTest,AdmissionTest,ServerMetricsTest -Dsurefire.failIfNoSpecifiedTests=false test` with TLS loopback available.

The scenario places four planks and one wood block at x=14…18, y=80, z=24 across the x=15/16 boundary. Stone seats are at x=13 and 19, and the floor is at y=69. Two subscribed players submit competing loads on distinct sockets. One wins. Replays before and after settlement return the original result. An observer leaves interest at x=48.5 and rejoins at x=32.5, where only the eastern end is in range. Both subscribers and a third unsubscribed client receive the same five removals and five placements at y=70. Tests also exercise blocked sight, occupied paths, flight, invalid sequences, conflicting payloads, eviction, account reconnect, malformed packets, insufficient revisions, reserved edits and a mid-fall checkpoint.

Before adding the journal, one OpenJDK 21.0.13 loopback run took 19.03 ms for both competing replies on standard, 9.36 ms on staging and 9.44 ms on BRICKS, including polling. Two subscribers together received 942–984 body bytes depending on tick timing. These single observations are sensitive to scheduling and warmup.

The separate codec benchmark alternates 500 warmup and 1,000 measured trials per layout on one host. It encodes and decodes the same 11 frames for one continuously interested observer. The experiment excludes world updates, TLS, socket transport and rendering. A five-cell baseline uses 143 bytes, a motion update 21 bytes and removal 17 bytes.

| Body stream | Bytes | Median µs | p95 µs |
|---|---:|---:|---:|
| Full pose and materials each update | 1,447 | 23.55 | 38.74 |
| Baseline and motion deltas | 349 | 7.31 | 8.94 |

## Bridge motion, restart and reconnect (PHY-021)

### Display under lag

The client's `bridge()` is the authoritative pose. The renderer samples `displayedBridge(now)` on the game thread. After an accepted request and its baseline, the requesting player sees predicted vertical motion. Each update estimates speed from the change in height over server ticks and the solver's 24 m/s² downward acceleration. The prediction extends at most 100 ms and stays within 0.5 m of the server pose. Corrections blend over 60 ms within that limit. Large errors snap to within the bound. Silence, including a blocked shaft, returns the display to the confirmed pose by 200 ms.

Other players interpolate between received heights for the tick interval, capped at 100 ms. They hold the last sample if data stops. Older ticks and duplicate motion updates cannot rewind the pose. The client tracks up to 32 outstanding loads by sequence. A denial clears only the matching request, so a later click cannot cancel prediction for an accepted deck. Interest exit, settlement and disconnect discard displayed motion. Re-entry starts from the latest baseline. Neither display path edits voxels, changes collision or predicts whether the load will succeed. The network format and subscription rules remain unchanged.

### World checkpoints

A Sandbox server with a save path writes version `-10` once it has bridge history. The world retains the packed voxel baseline and its revision, inventories and drops. A CRC32-protected section in the same file holds the physics clock and fractional remainder, body IDs, geometry, vertical pose, velocity, completed fall steps, and recent per-account commands and results. The existing `-8` and `-9` readers still accept earlier worlds. A journaled world requires an updated server.

- Every body has one record. Loading rebuilds membership in each affected chunk from that geometry. There can be up to 4,096 body records and one moving deck. The journal is limited to 32 MiB. The owner verifies counts, canonical account names, ordered IDs and sequences, revision, receipt targets, terrain consistency and the available landing reservation.
- A moving body owns the timber while the source and landing cells are empty. The server replays just the completed fall steps with the same physics settings and checks the resulting pose and speed. Time spent blocked stays in the server clock. Reconnecting players can block the path again. The server advances from restored simulation time and ignores wall time spent offline.
- After settlement, a sleeping record retains the ID and exact landed pose with zero velocity. Only the ordinary voxel stream supplies its visible timber. Editing a member cell retires that record across all chunks and leaves the remaining terrain in place. Sleeping decks do not continue to solve contacts.
- For accepted loads and settlement, the owner stages the entire next world, atomically replaces the save, then publishes the voxel batch. A failed load checkpoint denies the request. A failed landing retains the reserved body and retries. This requires atomic file replacement and can pause the world during disk I/O. There is no power-loss guarantee beyond the filesystem. Other movement, denials and unrelated changes resume from the latest periodic, explicit or shutdown checkpoint. A crash can replay motion since the last checkpoint. A server without a save path has only in-memory state.

### Reproduce the interruption

Run `mvn -pl distribution -am -Dtest=NetworkBridgeTest,BridgeJournalTest,BridgePresentationTest,BridgeJournalBenchmark -Dsurefire.failIfNoSpecifiedTests=false test` with TLS loopback available. The cross-chunk scenario above uses two builders and a reconnecting observer on real sockets with a controlled server physics clock. It takes a copy at tick 66 after 30 fall steps, a fractional tick and 36 blocked ticks. One owner continues. A fresh owner reads the copy, the clients rejoin and a duplicate command returns the original receipt. Both runs produce **body 1 at −4.379998 m and −14.399991 m/s** at tick 108 after 72 fall steps. Both finish with five landed timbers, identical edits and journal, and revision 31. A further restart through the standard profile preserves the sleeping ID and allocates ID 2 on the next load.

The lag test supplies an authoritative offset of −0.121 m at 100 ms. At 200 ms the requester displays −0.482 m. After a long interruption a −4.2 m packet immediately reduces the error to 0.5 m and the remaining error reaches zero within 200 ms. The remote test observes the halfway pose 25 ms into a six-tick interval. The tests also cover malformed records with recomputed checksums, mismatched revisions and voxels, write failures, stale updates and removal.

The restart benchmark rotates three small worlds on OpenJDK 21.0.13. Each receives 15 warmups and 50 measurements. Timings include reading the world, constructing the server, binding a loopback socket and rebuilding the simulation or sleeping index. They exclude writing the fixture, TLS identity setup, client login and shutdown. The fixture uses three timber cells, no inventory or drops and one receipt for journaled worlds. The moving case replays 72 steps. Host scheduling and JVM warmup affect these samples, especially the tail.

| World checkpoint | Bytes | Median ms | p95 ms |
|---|---:|---:|---:|
| Legacy packed, settled | 252 | 5.882 | 17.807 |
| Journaled, moving | 413 | 8.517 | 43.672 |
| Journaled, sleeping | 466 | 3.790 | 20.399 |

## Distance bands and sleeping islands (PHY-022)

A simulation owner can call `world.focus(point)` before stepping a `PhysicsWorld`. The point is copied in world metres. Update it at tick boundaries. The default and `focus(null)` use the existing full solver. This is an opt-in engine API. It does not change the city traffic model, network interest or the bridge journal.

The scheduler joins dynamic bodies through cached support contacts, unbroken built-in joints and overlapping candidate sweeps (including angular travel). The lowest body index represents a group. A shared static floor or kinematic anchor cannot join otherwise independent groups. Each group uses its nearest member's centre. The outward thresholds are 14 and 32 m, the return thresholds 12 and 30 m. A new member initially uses 12 and 32 m.

| Band | Iterations per active island at the default setting |
|---|---:|
| Near | 10 |
| Middle | 7 |
| Far | 4 |
| Asleep and unchanged | 0 |

The configured world iteration count caps each band. Integration, force consumption, swept collisions, trigger checks and the CCD budget retain their original cadence. The first active step, new contacts, applied forces and torques, speeds over 0.5 m/s or 0.5 rad/s, travel joints and springs use full iterations. An unknown joint forces full work throughout the world. Contact and joint corrections stay in world order. A contact discovered during a solve promotes its group for the remaining passes.

Quiet bodies sleep together after the existing 0.75 s threshold. Before integration, the previous support graph handles broken contact links. Joint membership, distance or hinge break-force edits, pose, shape extents, collision filters, gravity and nearby new obstacles can also wake the group. Existing sleeping stacks survive enabling the scheduler. At initial adoption a penetration over 2 mm counts as a new obstruction. A subsequent change can wake an entire group conservatively through bounding boxes. Tick snapshots retain the focus, band history, boundary state, joint membership and previously solved break forces. Disabling scheduling wakes sleeping joint endpoints and their contact neighbours once, so removing an anchor immediately afterwards leaves the load free to fall. Diagnostics report island counts per band, skipped groups, summed island passes and body wakes across substeps. These counters are zero when the scheduler is disabled.

### Route comparison

Run `mvn -pl voxel-physics -am -Dtest=IslandSchedulingTest,IslandBenchmark -Dsurefire.failIfNoSpecifiedTests=false test`. Two seed-186 four-box stacks settle for 600 ticks at x = ±4 m. Each then has a separate two-link hanging load above it, with a 0.35 m/s initial sideways velocity on its lower mass. The focus moves from x = 0 to 48 m and back at y = 4 m in 0.2 m increments. The full-rate reference starts from the same state.

The test sets a **1 cm limit** on both position error and change in displacement relative to the reference at every tick. Across 481 ticks and 12 changes in band counts, peak position error was **9.051 mm** and peak one-tick displacement difference **0.497 mm**. Both stacks skipped iterative work every tick. The moving route used 6,500 active island passes compared with 9,620 at fixed near focus. Other checks cover shared floors, hysteresis, support edits, inserted colliders, joint removal, motors, external forces, a 720 m/s kinematic impact with trigger passage, and matching replay hashes and events after restoration.

A separate test suspends a 1 kg load on a rope or hinge for 240 ticks and verifies the island sleeps. Reducing the break limit to 1 N under the 24 N load wakes the island and breaks the joint on the next tick. A snapshot taken after the edit and before that tick yields the same break event and hashes through 36 further ticks.

### Cost on OpenJDK 21.0.13

The benchmark rotates seven modes through three warmups and five measured runs each. Each row has 2,405 individual tick timings including focus updates. Allocation comes from the current JVM thread. Diagnostics run separately. Fixed near, middle and far use x = 0, 22 and 48 m respectively.

| Mode | Median µs | p95 µs | Bytes/tick | Island passes per 481 ticks |
|---|---:|---:|---:|---:|
| Full rate | 148.61 | 226.42 | 422,729 | — |
| Near | 129.66 | 205.74 | 398,870 | 9,620 |
| Middle | 98.81 | 168.05 | 300,732 | 6,740 |
| Far | 67.28 | 117.31 | 202,411 | 3,860 |
| Moving route | 100.00 | 177.51 | 308,936 | 6,500 |
| Loads alone, full rate | 31.30 | 45.94 | 110,278 | — |
| Loads alone, near | 34.29 | 51.77 | 118,834 | 9,620 |

The full-rate run visited sleeping contacts 38,480 times. Scheduled runs skipped these visits. With only the active loads, scheduling added 3.0 µs median and about 8.6 kB per tick. Grid rebuilds still cover the entire world while any island needs another pass. Sweeps and trigger checks also remain global. This small fixture measures solver costs without rendering or networking. The error bound applies to this route only. Long chains, sensitive impacts and dense scenes need their own comparisons. Host load and garbage collection affect tail timings.

## Scaling the physics workload (PHY-023 and epic #184)

The [headless measurements](physics-scaling/physics-scaling.json) and [OpenGL measurements](physics-scaling/physics-compute.json) were taken on source revision `52060c0c0b87d668a46472be542cba48793d1360`. Both record seed 208, the host, workload size, median and p95 times in nanoseconds, allocations in bytes and validation results. **The OpenGL renderer was Mesa llvmpipe on the CPU.** The shader measurements establish correctness and software dispatch costs. Physical GPU performance remains unmeasured.

![Six physics scaling curves for cell processing, allocations, workers, mixed city districts and CPU and shader particles](physics-scaling/curves.svg)

### Reproduction and measurement

Run from the repository root. The first two commands work without a display. The third selects a deliberately absent driver library in a fresh test JVM. The LWJGL load warning is expected.

```sh
mvn -pl voxel-physics -am -DstackDrift=true test
mvn -pl voxel-physics -am -Dtest=PhysicsScalingBenchmark -Dsurefire.failIfNoSpecifiedTests=false -DargLine=-Xmx768m test
mvn -pl voxel-physics -am -Dtest=ScalingTest#noContextUsesCpuAndPreservesPins -Dsurefire.failIfNoSpecifiedTests=false -Dorg.lwjgl.opengl.libname=absent-physics-test-driver test
```

The native benchmark creates a hidden GLFW window and requires OpenGL 4.3. To repeat on Linux with Mesa and Xvfb, use the following commands. To test local hardware, run the Maven command directly in a graphics session and check the recorded renderer. The optional plotter uses Matplotlib and reads both reports.

```sh
LIBGL_ALWAYS_SOFTWARE=1 MESA_SHADER_CACHE_DISABLE=true xvfb-run -a mvn -pl voxel-physics -am -Dtest=ParticleComputeBenchmark -Dsurefire.failIfNoSpecifiedTests=false -DargLine=-Xmx768m test
python3 deploy/plot_physics_scaling.py voxel-physics/target
```

OpenJDK 21.0.13 saw four processors on an AMD EPYC 9V74 host. Each benchmark discarded a complete pass. Each subsequent row warmed up for 120 iterations before timing 120 more in one JVM. Times use nearest-rank percentiles. Setup, replay hashing, validation runs and allocation reads are outside the timed steps. The curves use evenly spaced size labels and separate vertical scales. Small samples are sensitive to compilation, garbage collection and host contention. For example, the single water pair took longer at p95 than two pairs in this run.

The allocation counter sums the calling thread and all pool threads. Heap samples cover the process at the start of each row and after each measured step. They include other live objects and garbage awaiting collection. The maximum sampled heap was 161.5 MiB in the headless process and 57.2 MiB in the native process. The measured intervals saw ten and zero collections respectively. These figures exclude native buffers, graphics driver memory and allocations by driver threads.

### Sparse storage and collider work

Each sparse step changes 64, 256 or 1,024 distributed cells in a 256³ octree, reads each cell and probes one empty neighbour. Each collider step mirrors all selected stone cells of a loaded 16³ chunk through `Destruction.registerLoaded`. This includes material lookup, removal, replacement and dirty marking. Connectivity scans and terrain generation are excluded. At 1,024 cells, p95 was 331 µs for the octree and 2,077 µs for collider replacement.

Both broadphase modes rebuild a 2 m spatial grid and query every collider. One allocates the grid and query results afresh. The other retains the grid and refills one caller-owned ordered set. At 1,024 cells both returned 15,618 total candidates. Median allocations fell from 1,495,928 to 1,199,776 bytes per batch and p95 went from 1,030 to 999 µs. Bucket lists, keys and set entries still allocate. The scratch overload requires a distinct set for any query whose previous results are still needed.

### Independent worlds and deterministic replay

The test harness assigns each independent `PhysicsWorld` a stable index. Each holds one two-link suspended load, a moving kinematic cart and a trigger. A caller steps the serial control directly. Fixed pools submit one strided batch per worker to a queue bounded by the worker count and join all results every tick. No worker mutates a shared solver or contact cache. The benchmark covers up to 16 independent worlds. It does not split interacting bodies across workers or enable parallel play.

| Worlds | Serial p95 µs | 2 workers p95 µs | 4 workers p95 µs |
|---:|---:|---:|---:|
| 4 | 150.81 | 178.94 | 183.88 |
| 8 | 222.47 | 232.92 | 386.31 |
| 16 | 451.71 | 404.33 | 377.81 |

Only the largest case improved at p95. A separate run compared every tick's canonical hash and ordered events against uninterrupted serial replay for both pool sizes, restoring all worker snapshots at tick 60 of 120. Two impulses and the cart's entry and exit produced four events per world. All 6,720 tick comparisons matched, including the command scheduled after restoration. The JSON contains a SHA-256 digest of the individual hashes concatenated in tick and world order.

### Mixed district workload

Each synthetic district adds three swinging loads spanning the near, middle and far bands, a sleeping crate on a support, and a loaded cell alternating between stone and planks every tick. The fixture mirrors the changed collider, scans its support, steps the common rigid world, exchanges water between an 8×2×8 basin and an 8×8 channel, and integrates 1,024 particles per district on the CPU. The edit is separate from the moving loads. This measures concurrent demands on a tick budget without traffic, rendering, networking or fluid forces on those loads.

| Districts | Full p50 / p95 µs | Scheduled p50 / p95 µs | Full / scheduled median allocated bytes |
|---:|---:|---:|---:|
| 1 | 123 / 208 | 117 / 190 | 196,296 / 209,256 |
| 2 | 135 / 242 | 141 / 249 | 398,920 / 425,000 |
| 4 | 283 / 431 | 304 / 445 | 798,392 / 850,056 |

For four districts the separate 240-tick check counted eight near islands, four middle and four far per tick. Four sleeping groups skipped solving each tick. The active groups used 20,196 passes within the 28,800 limit. Each support scan visited four cells within its 8,192 limit. No CCD impacts or budget exhaustions occurred. This case exercises quiet work. The fast-impact and exhaustion regressions run separately in the reactor.

Peak position error against full solving was 4.322 mm or less at all three scales, within the 1 cm fixture limit. Peak per-basin water balance error stayed below 0.000004 m³. Particle arrays matched. The four-district p95 used about 5.3% of an 8.33 ms physics tick. Global grid and trigger work persists while near islands remain active. The small pass savings here did not offset scheduling costs consistently, so full solving remains the default.

### Particle fallback and shader comparison

Both paths advance eight floats per particle at 120 Hz using semi-implicit Euler with −24 m/s² gravity. Every seventh particle is pinned. The test checks 63, 64 and 65 particles around a 64-lane workgroup boundary, then 1,024, 16,384 and 65,536. Across 120 consecutive validation steps the maximum absolute component error was zero for both automatic fallback and software OpenGL. Pins stayed fixed. The shader test allows 0.001 absolute error for driver arithmetic and also checks the final timed arrays within 0.002.

At 65,536 particles, headless p95 was 111 µs for direct CPU integration and 123 µs for automatic fallback. Without a current context the repeated LWJGL capability check allocated 2,104 bytes per call. Known headless loops can call `ComputeParticles.cpu` directly. In the separate native process CPU p95 was 175 µs and software compute p95 was 766 µs. The latter includes a 2 MiB upload, dispatch, memory barrier and a blocking 2 MiB readback each step. Rendering, cloth constraints and fluid transport are excluded. A missing context or GL library selects the CPU path. Native compilation or dispatch failures on an advertised 4.3 context still surface as errors.

## Scene 6 · Bridge load and upstream flooding (PHY-024)

Press **6** in the physics lab to start the seven-second overload replay. The camera looks downstream. Increasing world X points left on screen. The truck starts on the right, runs across the timber panel and brakes on the left approach. In the overload case it still has enough forward speed to clear the falling panel. It ends at X = 14.73 m. The orange slab and two survey posts mark the obstructed section. On the near bank the red room has a low sill and the green room stands one metre higher.

| Key | Action |
|---|---|
| E | Restart with a 1,200 kg empty truck |
| C | Restart with 800 kg of cargo on the original deck |
| B | Repeat the cargo trial with reinforced timber |
| M | Restart in manual mode or return to the recording |
| Up / Down / Left Shift | Apply forward torque, reverse torque or brake during a manual trial |
| R / Space | Restart the current trial or pause and resume |
| F3 / F10 | Inspect rigid contacts and timings or record the framebuffer |

The scene holds the last pose after 840 steps. Manual driving uses the same rain and time window. The road is finite. Returning to the scene resumes the selected trial. The native smoke test drives the mode keys, checks the three outcomes and saves the overload clip as `physics-crossing.mp4` along with five `physics-crossing-*.png` stills.

### Reproduce the chain without graphics

The [version 1 input recording](../voxel-physics/src/main/resources/dev/jayms/physics/crossing-v1.csv) specifies seed 209, 120 Hz, 840 ticks and zero-based change points. Values hold until the next row. Throttle begins at tick 48, rain at 180, braking at 342 and rain ends at 780. Only the payload and timber bending limit vary between trials. Build the client with `mvn package` and run from the repository root.

```sh
java -cp target/voxel-one-1.0-SNAPSHOT-client.jar dev.jayms.physics.CrossingReplay
java -cp target/voxel-one-1.0-SNAPSHOT-client.jar dev.jayms.physics.CrossingReplay --ticks > crossing.txt
awk '$2 ~ /^tick=(1|266|336|600|720|840)$/' crossing.txt | diff - docs/crossing-v1-checkpoints.txt
mvn -pl voxel-physics -am -Dtest=CrossingTest,CrossingBenchmark -Dsurefire.failIfNoSpecifiedTests=false test
```

The [checkpoints](crossing-v1-checkpoints.txt) count completed steps. Failure and obstruction use zero-based input ticks, with −1 for no event. The overloaded case releases its seats at tick 265, first restricts flow at 335 and holds 0.01527 m³ in the low room after 600 steps. At step 266 the detached panel still has zero wet area. This 70-tick delay follows its fall.

The headless run checks all 4,096 chunk cells, fixed material locations, attached and detached timber counts and both water ledgers each step. SHA-256 covers the voxels, rigid poses, velocities, cache, contacts, wheel response, structural state, drainage, room cells, river depth and momentum. The regression compares the three headless traces with synthetic 30, 60 and 144 FPS frame intervals, a total of 7,560 matching per-tick digests. It also checks for unserved CCD time. The checkpoints target the same build and an equivalent floating-point runtime.

### How the deck controls flow

Two bearing cells support a six-by-three panel of 18 one-metre timber cubes at 600 kg/m³. The test uses a longitudinal guide to keep the truck upright and the panel level. The same four suspension rays and normal loads that drive the truck supply downward forces on the struck deck cells. The beam approximation adds self-weight at 9.81 m/s². The scene uses illustrative bending limits of 398 kPa and 650 kPa. These intentionally low values distinguish the two proof loads and leave the global material defaults unchanged.

A demand above its limit releases both seats of the single bonded panel. The structural index detaches the whole connected deck as one rigid compound. Its 18 children retain all 10,800 kg of timber. The abutments are separate from the released assembly. Their 18 stone voxels and the 24 brick foundation voxels remain in place. Wall and truck details are display geometry. The lab assumes simultaneous bearing release and one-way wheel loading. It does not model individual cracks, steering, rollover or a truck striking the water.

The 6 × 16 metre channel starts at 0.3 m depth. A lumped catchment admits 65 m³ of rain and releases 52 m³ after infiltration and pond storage. Water moves along +Z. At Z = 7 the solver intersects the upright child cubes with the wet portion of each metre-wide face. It reduces the signed flux by the covered fraction, transfers the same water between neighbours and reflects pressure on the closed area. Overtopping restores partial flow. The floor contact skin leaves 5.94 m² of effective blockage at peak. The restriction models a porous cross-section. It excludes displaced storage volume, buoyancy and debris transport by current.

The downstream edge drains above a 0.2 m crest. The bank exchanges water with two isolated rooms at 1 and 2 m elevation using local head. The reported upstream depth averages the first seven rows. Individual bank cells can differ from that mean. The flow control runs the same cargo, seat release, slab trajectory and storm with only the face restriction disabled. Its river depths match the obstructed case until first immersion.

| Trial | Peak load kN | Peak demand / limit | Detached cells | Peak upstream m | Net through section m³ | Outfall m³ | Low room m³ |
|---|---:|---:|---:|---:|---:|---:|---:|
| Empty | 11.772 | 0.941 | 0 | 1.019 | 26.418 | 6.507 | 0 |
| Overloaded | 19.620 | 1.035 | 18 | 1.372 | 8.495 | 3.176 | 1.158 |
| Reinforced | 19.620 | 0.634 | 0 | 1.019 | 26.418 | 6.507 | 0 |
| Overloaded, open-flow control | 19.620 | 1.035 | 18 | 1.019 | 26.418 | 6.507 | 0 |

The high room stayed dry throughout. In the overloaded trial, initial water plus rain was 93.8 m³. The final partition was 13 m³ retained upstream in soil and pond, 76.46595 m³ in the river, 1.15822 m³ in the low room and 3.17583 m³ discharged. The largest absolute balance error was below 0.000008 m³. Each step allows the larger of 0.000001 m³ and 0.001% of the water input.

### Cost and related weather checks

On OpenJDK 21.0.13 the benchmark rotated four trials through two warmups and five measured repetitions, or 4,200 steps per row. It excludes scene creation, rendering, diagnostics and hashing. The released panel replaces 18 static deck bodies and ends the beam analysis. Timings vary with JVM warmup and other host work.

| Trial | Median µs | p95 µs |
|---|---:|---:|
| Empty | 306 | 597 |
| Overloaded | 215 | 418 |
| Reinforced | 321 | 596 |
| Overloaded, open-flow control | 222 | 563 |

Epic #182 also covers [scene 4 weather and footing](#regional-gusts-snow-and-ice-phy-018) and [city road service after reload](#city-street-wear-and-repair-phy-019). Use **4**, then **W** to observe cloth, cable and vegetation bending, grip loss on ice and thaw. Run `mvn -pl voxel-city -am -Dtest=WeatherTest,RoadWearTest,RoadWearBenchmark -Dsurefire.failIfNoSpecifiedTests=false test` to compare the weather trace and city service. The bus covered 23.2791 m dry and 17.4882 m wet for the same fare and fuel. Saving mid-melt and resuming preserved wear and service comparisons through repair. The city persists its weather clock and road state. Scene 6 is an isolated experiment reset from recorded inputs and does not alter that save.
