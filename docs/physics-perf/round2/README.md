# Round two · sustained 120 Hz updates

See the [final measurements](#perf-09-final-measurements) for the aggregate results, variability and archived checks.

The first suite remains a short control. Each sustained sample covers the same work,
but repeated fixtures let the JVM warm up without leaving water and bodies settled.

## Roadmap and acceptance

1. [Water and timing #372](https://github.com/jaymsDooku/voxel-one/issues/372)
   starts with [PERF-06 #374](https://github.com/jaymsDooku/voxel-one/issues/374),
   this baseline. [PERF-07 #375](https://github.com/jaymsDooku/voxel-one/issues/375)
   must improve water p95 and meet the limits below, including ≤4,000 median bytes
   for four channels. Check evolving arrays, conservation, wet/dry boundaries,
   moving hulls, obstructions, heat, smoke, flooding and mixed controls.
2. [Sparse and end-to-end updates #373](https://github.com/jaymsDooku/voxel-one/issues/373)
   continues with [PERF-08 #376](https://github.com/jaymsDooku/voxel-one/issues/376).
   Improve sparse p95, with p50 ≤200 µs and ≤614,400 median bytes. Verify arbitrary
   coordinates, immutable snapshots, shared regions, freezing and serialization.
   Include randomized equivalence and short 64/256 controls.
3. [PERF-09 #377](https://github.com/jaymsDooku/voxel-one/issues/377) covers retained
   grid and mixed updates. Preserve candidate order, corrections, CCD, triggers
   and solver behavior. Publish all raw runs and both sets of controls, investigate
   misses and disclose trade-offs.

## Baseline

Harness `0967ba876d5d9a941492566743f944a8e2446512` adds only a test to production
`9c6e255ec90ea6b802260b6667209eac2294b1f6`. Three separate JVMs ran sequentially
on Linux 6.18.64 amd64, AMD EPYC 9V74, four available processors,
OpenJDK 21.0.13+9 Debian, 768 MiB heap. [Raw 1](base-1.json),
[2](base-2.json), [3](base-3.json) include run IDs, counts and checks.
[Full report](base.report) includes the first window for each task. Later tasks
can share compiled code with earlier ones, so “early” describes the task's first
episode in this order.

Warm medians across JVMs, in µs per tick or batch and bytes per tick or batch.
All seven baseline p95s exceed the future limits. Sparse meets its allocation
ceiling exactly. Water allocation and sparse p50 miss their respective limits.

| Task | p50 | p95 | p99 | p95 min–max | p50 B | p95 limit |
|---|---:|---:|---:|---:|---:|---:|
| Water 1 | 5.959 | 6.380 | 21.723 | 6.240–9.233 | 1960 | 6 |
| Water 2 | 11.818 | 16.825 | 43.856 | 12.969–23.786 | 3920 | 12 |
| Water 4 | 23.646 | 36.355 | 92.009 | 26.119–40.551 | 7840 | 24 |
| Sparse 1024 batch | 253.934 | 407.296 | 707.129 | 394.566–417.701 | 614400 | 275 |
| Retained grid 1024 batch | 433.254 | 616.301 | 863.856 | 515.579–828.522 | 706640 | 550 |
| Mixed full 4 | 106.711 | 187.684 | 247.193 | 171.980–188.064 | 122176 | 150 |
| Mixed scheduled 4 | 120.272 | 217.529 | 336.238 | 206.952–227.894 | 130408 | 175 |

Grid p95 spans both sides of the goal. A single fork can be misleading.
The fixed protocol retains all runs, including slow tails.

## Reproduction

Use a clean worktree and the same JVM, heap and processor availability.
Run from the repository root without other benchmark or test jobs.

```sh
python3 -m unittest discover -s tools -p 'test_physics*.py'
python3 tools/physics_sustained.py docs/physics-perf/round2/base
python3 tools/physics_sustained.py /tmp/candidate --run
python3 tools/physics_sustained.py /tmp/candidate --gate
python3 tools/physics_perf.py docs/physics-perf/round2/short
python3 tools/physics_perf.py /tmp/control --run --base docs/physics-perf/round2/short
```

Python 3.10+ and Maven are required for capture. Use an unused output prefix.
Each sustained invocation with `--run` starts Maven three times with
`-pl voxel-physics -am test -Dtest=PhysicsSustainedBenchmark -Dsurefire.failIfNoSpecifiedTests=false -DargLine=-Xmx768m`.
The comparator rejects incompatible settings, host, evidence or incomplete
runs. Only `--gate` exits 1 for a timing or allocation miss. All limits are
inclusive and apply only to warmed rows. Improvement is a separate requirement
for water and sparse, shown by negative p95 deltas against the sustained base.

Each fresh seed-208 episode starts at tick 0, runs 120 lead ticks and measures
ticks 120–239. Save one early episode, discard 192 more for water, 12 for
sparse/grid or 48 for mixed, then pool 12 fresh windows (1,440 samples per
task per JVM). A pilot with 48 water episodes showed a late drop in per-channel
cost, so the longer water warmup was fixed before capture. Use nearest rank
within each JVM and take the median of the three values independently for
each column. The timer surrounds the step alone. The current-thread allocation
counter brackets that timer. Setup, teardown and replay checks are excluded.

* Water steps every coupled channel and checks matching final ledgers and
  conservation each episode. Sparse writes 1,024 alternating colors and checks
  every read and empty neighbor. Retained grid rebuilds and performs 1,024
  queries with shared scratch, checking self membership and 15,618 total visits.
  Sparse probes and grid membership checks are part of the timed batches.
* Mixed runs four districts with and without scheduling. A separate 240-tick
  paired replay checks particles, work bands, water and route agreement.
  Maximum displacement difference was 0.0043212 m (rounded up), below 1 cm,
  with 960 collider visits, zero exhaustions and peak water error below 0.000004 m³.

## Short controls

The [short report](short.report) compares the original roadmap base with
`9c6e255`. The three short JSON reports and matching log extracts retain
scaling, crossing, replay and island evidence. Five of seven checks passed.
Retained grid measured 676.523 µs against 650 and mixed full 325.352 µs
against 250. Scheduled measured 159.241 µs, sparse 350.409 µs and water
24.658/46.661/228.495 µs. These p95s belong to a separate warmup and sampling
protocol. Calculate sustained improvements only against the sustained baseline.

## PERF-07 · coupled water

Measured `97913666aa6e306a76df82a20fd72c0c7f9ebaec` with the unchanged protocol.
[Warm and early results](water.report) and raw [1](water-1.json),
[2](water-2.json), [3](water-3.json) include all forks. Reproduce with
`python3 tools/physics_sustained.py docs/physics-perf/round2/water`.

| Task | Base p95 µs | New p95 µs | New p95 min–max µs | Base → new median B |
|---|---:|---:|---:|---:|
| Water 1 | 6.380 | 3.416 | 3.405–4.697 | 1960 → 88 |
| Water 2 | 16.825 | 7.721 | 7.592–7.752 | 3920 → 176 |
| Water 4 | 36.355 | 13.170 | 13.090–13.290 | 7840 → 352 |
| Mixed full 4 | 187.684 | 153.262 | 117.628–170.468 | 122176 → 129512 |
| Mixed scheduled 4 | 217.529 | 179.281 | 171.610–199.381 | 130408 → 122856 |

All water p95s improved and met their limits. Early one-channel p95 increased
from 56.155 to 62.975 µs. Both mixed p95s fell but still exceed 150/175 µs.
Full mixed allocation increased in this sample. Sparse (369.689 µs p95,
247.434 µs p50) and retained grid (567.908 µs p95) also miss future budgets.
Neither workload uses water, and their shifts illustrate host variability.

### Cost and correctness

A separate OpenJDK Flight Recorder run of the sustained suite on `24513e6`
used `-XX:StartFlightRecording=filename=water.jfr,settings=profile` alongside
the heap option. Classifying execution samples by the first stack frame in
the three water classes gave 88 in FluidGrid.step, 55 in diffusion, 42 in
ShallowWater.flux, 41 in ShallowWater.step, five in WaterCoupler.exchange
and two in displacement. Estimated allocation sample weights for diffusion
and shallow steps were 661 and 268 MB respectively across the run. Those
weights include warmup and compilation effects. The table uses direct thread
counters in separate unprofiled runs.

Each basin keeps one diffusion buffer (4 bytes per cell) and each channel
keeps three flux buffers (12 bytes per cell), totaling 1,280 bytes per
benchmark pair excluding array headers. Copying or clearing at every pass
preserves read order and prevents residuals between CFL substeps. Face order
is unchanged. A fresh scan each substep skips idle thermal work only for
positive-zero heat and smoke with nonnegative water, and resets pressure.
Active thermal fields still diffuse, burn, cool and rise. Lateral flow reuses
its two heads. Even without a hull the coupler first resets faces and recovers
retained volume before using unobstructed transport.

[WaterReplayTest](../../../voxel-physics/src/test/java/dev/jayms/physics/WaterReplayTest.java)
records exact float bits for every tick in two sequences. The hashes recorded
before optimization match after it, including momentum, thermal transitions,
partial gate callbacks, blocked outlets, retained volume, moving and departing
hull forces, transfers and ledger totals. Existing flooding and chunk-boundary
tests cover longer and unloaded cases. The throughput numbers apply to the
standard unobstructed fixture. Active heat and moving hulls have correctness
coverage only.

### Separate short suite

All seven original checks passed. [Short controls](water-short.report) include
water p95s of 3.566/6.890/13.480 µs, full mixed 113.121 µs and scheduled
173.031 µs. Scheduled rose from 159.241 µs while remaining under its 300 µs
short limit. The crossing replay hashes and scaling checks matched. To compare
the archived JSON and corresponding filtered logs against `9c6e255`, run
`python3 tools/physics_perf.py docs/physics-perf/round2/water-short --base docs/physics-perf/round2/short`.

## PERF-08 · persistent sparse voxel edits

In a separate Flight Recorder profile of the sustained suite at `f8fcfc5`,
117 execution samples in the octree were in point writes and 61 in reads.
The estimated allocation weight for point writes was 3.36 GB across the run.
The [first implementation](immutable.report) (`d105bff`) selected X/Y/Z
octants from successive bits of the original coordinates. It deferred cloning
until a child changed and skipped collapse tests for nonuniform replacements.
This brought the 1,024-cell batch to 154.273 µs p50 and 289.547 µs p95
(range 222.917–357.120) at 614,400 B. The p95 miss motivated a second change.

Point edits now update branch arrays only while a unique token identifies
exclusive ownership. Leaves stay immutable. Copying, taking a region, freezing
or serializing revokes the current token. A subsequent edit clones affected
shared paths and assigns a fresh token to new branches. Tokens have no back
reference to the owning tree. Generation, decoding and fill construct unowned
branches. Writers and snapshot capture synchronize on the handle. For concurrent
readers use a safely published snapshot, since ordinary live reads do not
acquire that lock. Frequent snapshots still incur path cloning. The extra token
reference fits the 24-byte node estimate with compressed references and 8-byte
alignment, but the storage census excludes token objects and tree handles.

[Regression tests](../../../voxel-core/src/test/java/dev/jayms/net/model/SparseVoxelOctreeTest.java)
compare seeded edits, fills and clears with a map across sizes 1 through 256.
The pre-change SHA-256 of all serialized trees still matches. Additional checks
cover generated trees, terrain values, uniform collapse, nested regions,
sibling snapshots, stream callbacks, invalid inputs and frozen trees. Review identified that an
identical write must still collapse a uniform branch accepted from the wire.
The final revision checks for that case. Flat and nested all-air and all-blue
wire fixtures verify canonical output and unchanged snapshot bytes.

Measured `801ad451a515cd12cfc0e6e72a4ee5b09e05c58f` with three fresh JVMs.
[Final sustained report](sparse.report) and raw [1](sparse-1.json),
[2](sparse-2.json), [3](sparse-3.json) include the early windows.

| 1,024 writes + reads + neighbor probes | p50 µs | p95 µs | p99 µs | p95 min–max µs | median B |
|---|---:|---:|---:|---:|---:|
| Baseline | 253.934 | 407.296 | 707.129 | 394.566–417.701 | 614400 |
| Bit selection and deferred clones | 154.273 | 289.547 | 452.744 | 222.917–357.120 | 614400 |
| Exclusive branch reuse | 75.404 | 109.926 | 169.316 | 100.311–137.508 | 24576 |

Water p95s were 3.385/7.672/13.160 µs and four channels used 352 B.
One two-channel fork reached 17.386 µs. Mixed full missed at 151.569 µs
(range 130.377–163.026), while scheduled passed at 152.260 µs.
The retained grid passed at 540.336 µs (range 511.022–653.998).
The earlier run at `150144b` passed full mixed but missed grid, illustrating
variation near these thresholds. These are controls, since the change targets point
edits. Run the following from the repository root to reproduce both comparisons.

```sh
python3 tools/physics_sustained.py docs/physics-perf/round2/immutable
python3 tools/physics_sustained.py docs/physics-perf/round2/sparse
python3 tools/physics_perf.py docs/physics-perf/round2/sparse-short --base docs/physics-perf/round2/short
```

The separate [short controls](sparse-short.report) passed all seven original
checks. Sparse p95 changed from 13.901 to 5.017 µs at 64 cells, from 100.382
to 20.601 µs at 256, and from 350.409 to 107.282 µs at 1,024. Median bytes
fell from 38,400/153,600/614,400 to 1,536/6,144/24,576 respectively.

## PERF-09 final measurements

All seven sustained workloads passed at `7b3a3e8e1b3d77fb02037a4d51ac2180ea91abb7`.
Compare [baseline to final](final.report) or [PERF-08 to final](final-previous.report).
The three independent [first](final-1.json), [second](final-2.json) and
[third](final-3.json) runs include both windows and replay checks.
Times below are in µs per tick or batch. All columns use medians of the
warmed forks except the p95 range, which shows both extremes.

| Task | Base p95 | PERF-08 p95 | Final p50 | Final p95 | Final p99 | Final p95 range | Final median B |
|---|---:|---:|---:|---:|---:|---:|---:|
| Water 1 | 6.380 | 3.385 | 3.285 | 3.355 | 5.267 | 3.335–3.405 | 88 |
| Water 2 | 16.825 | 7.672 | 6.490 | 7.591 | 10.766 | 7.552–7.642 | 176 |
| Water 4 | 36.355 | 13.160 | 12.959 | 13.120 | 31.798 | 13.069–13.590 | 352 |
| Sparse 1024 | 407.296 | 109.926 | 75.034 | 92.109 | 117.697 | 89.936–126.030 | 24576 |
| Retained grid 1024 | 616.301 | 540.336 | 326.623 | 427.917 | 592.546 | 380.395–494.397 | 706640 |
| Mixed full 4 | 187.684 | 151.569 | 80.492 | 143.216 | 192.581 | 111.619–156.476 | 107432 |
| Mixed scheduled 4 | 217.529 | 152.260 | 92.059 | 138.599 | 212.230 | 114.403–159.731 | 116600 |

The full update has the smallest margin. One JVM exceeded 150 µs by 6.476 µs.
The p95 ranges overlap the previous trial, so the exact gain is uncertain.
Full-update median allocation fell from 113,832 B in PERF-08 to 107,432 B.
Early mixed p95s were still 272.983 and 397.441 µs. Water and sparse changes
between these last two revisions should be treated as control variation.

### Profile and implementation

A separate Flight Recorder profile at `44f5581` ran DistrictProfileBenchmark
and PhysicsSustainedBenchmark with the same heap. For four districts,
diagnostic totals over 120 samples were 8.59/5.74 ms in broadphase,
6.18/4.15 ms in contacts and 0.83/0.58 ms in CCD (full/scheduled).
Instrumentation overhead is included. Among sampled stacks classified by
the first matching physics method, SpatialGrid.visit accounted for 194,
RigidBody.bounds 91, SpatialGrid.refresh 41 and ContactCache.resolve 35.
Of the 194 visits, 94 samples were in putVal and 46 in afterNodeInsertion.

For each membership a bucket records whether the item also occupies the
preceding cell on each axis. A query visits a rectangular intersection in
X/Y/Z order. Only its first cell can have no shared predecessor on any axis.
Three 64-bit masks per bucket filter the repeated insertions while retaining
the original order. The caller's set still decides equality for separate
memberships. Buckets over 64 entries use ordinary insertion. This trades
24 bytes of mask fields per allocated bucket and some rebuild work for fewer
set operations. The retained grid's median allocation stayed at 706,640 B.

Identity rotations on single boxes bypass matrix construction. Pair filters
run before overlap tests. A body's search bounds are reused only until contact
correction, then recomputed before the next applicable pair. Counterpart bounds
remain live. CCD, trigger tracking, solver iteration counts and work bands
are unchanged. A single-pass regression moves a body into a later contact.
An independent ordered-cell oracle checks duplicate and equal items, negative
edges, reordering, shrinkage, and both mask and membership tracking limits.

All forks verified self membership and 15,618 visits, the water ledger,
960 collider visits and no exhaustion. Maximum route difference stayed below
0.004322 m versus a 0.01 m limit. Peak water error stayed under 0.000004 m³.

### Short controls and reproduction

Three additional short JVMs passed all seven first-round checks. Compare
[original 14966da](final-original.report) and [9c6e255](final-short.report)
against the same final runs. Crossing replay hashes, island work and scaling
checks matched. The fresh 1,024 grid control allocated 1,204,144 B versus
1,187,560 B on 9c6e255, while p95 fell from 1,051.278 to 667.418 µs.

| Short p95 µs | Original | 9c6e255 | Final |
|---|---:|---:|---:|
| Water 1 | 8.864 | 24.658 | 3.545 |
| Water 2 | 12.339 | 46.661 | 6.861 |
| Water 4 | 26.660 | 228.495 | 13.250 |
| Sparse 1024 | 395.808 | 350.409 | 108.834 |
| Retained grid 1024 | 884.217 | 676.523 | 397.731 |
| Mixed full 4 | 297.880 | 325.352 | 104.148 |
| Mixed scheduled 4 | 355.467 | 159.241 | 146.381 |

Run from the repository root. Each command uses only the archived data.

```sh
d=docs/physics-perf/round2
python3 tools/physics_sustained.py "$d/final" --gate
python3 tools/physics_sustained.py "$d/final" --base "$d/sparse" --gate
python3 tools/physics_perf.py "$d/final-short" --gate
python3 tools/physics_perf.py "$d/final-short" --base "$d/short" --gate
```
