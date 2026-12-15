# Sandbox multiplayer baseline · NET-03

Data from 15 December 2026, engine and desktop client at [eea4e45](https://github.com/jaymsDooku/voxel-one/tree/eea4e45a36e2fafa80127ee831b44bce172fe26b), protocol 30. [Trial data](sandbox.jsonl) includes three independent runs for every row. All test code lives outside the shipped runtime.

## Results

**The first hard limit was admission.** The 20-attempt login window forced staging and the 32-session cap bounds this result. All six 32-player samples completed with 6,400 accepted moves apiece. Market clients also confirmed all 240 breaks and collected 240 items across three runs. Edit p95 ranged from 36.22 to 48.81 ms. No steady throughput ceiling was observed at the cap. The busiest server process averaged 0.75 of four available cores and sampled heap peaked at 161 MiB of 512 MiB across those six trials. Short averages cannot establish sustained headroom.

**The first scaling concern is outbound work.** Spread movement traffic quadrupled from 16 to 32 players despite the separation. At 32 it matched 44 bytes × 20 Hz × 32², or 9,011,200 bytes per ten-second schedule. Other traffic was larger still, contributing 14.48–14.77 Mbps (about 67% of all bytes). The [server](../../distribution/src/main/java/dev/jayms/net/MultiplayerServer.java) broadcasts city state every second tick even in Sandbox. This could explain much of the residual. The trial isolated only MOVE. Next, capture the CITY_STATE and remaining per-family flush deltas separately, then profile frame serialization and writer CPU before choosing what to filter or batch. Also trace contention on the server monitor. Mean command lock wait was 5.2–5.7 ms at 32 under synchronized movement bursts.

### Measured load and timing

All 393 scheduled admissions succeeded. Across 33 trials the generators dispatched all 78,120 scheduled moves (78,000 desktop, 120 HTTP) and 480 edits. Server counters recorded the same totals, with zero rejections or session losses. Clients confirmed 480 edits and desktop inventories gained 450 items from 450 breaks.

| Fixture | Moves | Edits | Pose ms | Edit ms | Lag p95 | Tick p99 | CPU | Generator | Mbps | Move Mbps | Heap MiB | Save ms |
|---|---:|---:|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| spread 1 | 600 | 0 | — | — | 1.07 | 1.71 | 0.10 | 0.10 | 0.460 | 0.007 | 46.30 | 15.66 |
| spread 8 | 4800 | 0 | 2.37/5.98/9.39 | — | 2.44 | 3.29 | 0.21 | 0.38 | 4.137 | 0.450 | 79.80 | 11.85 |
| spread 16 | 9600 | 0 | 3.55/7.76/12.84 | — | 1.74 | 3.74 | 0.28 | 0.62 | 9.115 | 1.799 | 156.72 | 11.15 |
| spread 32 | 19200 | 0 | 7.73/18.19/26.20 | — | 2.49 | 4.50 | 0.70 | 0.46 | 21.951 | 7.188 | 160.50 | 8.96 |
| market 1 | 600 | 30 | — | 3.53/15.64/15.64 | 1.07 | 2.35 | 0.11 | 0.11 | 0.472 | 0.007 | 46.17 | 11.12 |
| market 8 | 4800 | 60 | 2.37/5.67/11.28 | 3.39/10.80/15.94 | 1.30 | 7.09 | 0.23 | 0.34 | 4.090 | 0.455 | 84.96 | 8.25 |
| market 16 | 9600 | 120 | 3.78/9.74/22.73 | 7.60/140.33/149.01 | 3.16 | 12.80 | 0.32 | 0.52 | 9.107 | 1.820 | 157.78 | 11.61 |
| market 32 | 19200 | 240 | 7.73/18.19/26.45 | 16.85/37.88/46.67 | 2.67 | 9.23 | 0.73 | 0.57 | 21.934 | 7.278 | 157.97 | 6.13 |
| old 8 | 4800 | 0 | 2.45/5.80/15.89 | — | 1.38 | 5.86 | 0.27 | 0.33 | 4.070 | 0.449 | 82.13 | 140.59 |
| render 8 | 4800 | 0 | 2.55/10.35/25.59 | — | 5.98 | 2.55 | 0.23 | 0.66 | 4.143 | 0.449 | 84.70 | 9.07 |
| gateway 1 | 120 | 30 | 6.26/17.44/51.90 | 59.96/77.53/77.53 | 1.08 | 3.85 | 0.26 | 0.07 | 0.466 | 0.002 | 58.92 | 9.43 |

Moves and edits are server totals over all three repeats. Remaining entries are medians of the three per-trial statistics, without pooling. Pose and edit give p50/p95/p99 in ms. Gateway pose is HTTP move response latency. Lag and tick are in ms, both CPU columns in cores. Mbps is total server application egress including movement. Save is work per checkpoint.

### Other constraints and variability

- Every old-save checkpoint held the monitor for over 100 ms (109.2–169.6 ms). Comparable eight-player spread saves took 8.6–38.4 ms. Trace serialization and file writes separately before scaling world history.

- Two render clients each produced nonblank frames every run. Frame interval p95 across the six views was 19.8–24.8 ms, above the 16.7 ms reference. Pacing and shared-thread scheduling are part of those intervals. Interpolated pose age p95 was 150.1–151.9 ms.
- Gateway edit p95 was 67.7–111.4 ms. Each run returned 51,768–51,854 response body bytes during the measurement. The HTTP path and its extra process work belong only to this fixture.
- Short runs have noisy tails. For example, the first 16-player market trial recorded 139.9 ms tick p99 and 145.4 ms edit p95. The first wave of 16 at 32 players also gives those JVMs over five minutes of extra uptime. Differences between populations cannot isolate player count from JVM warm-up and background load.

## How to repeat it

Use a Linux host with Python 3, JDK 21, Maven, Xvfb, xauth and Mesa software OpenGL. From the repository root run

```sh
mvn -pl distribution -am package -Dtest=BaselineTest,HeadlessBuilderTest -Dsurefire.failIfNoSpecifiedTests=false
python3 deploy/multiplayer_baseline.py --run target/baseline.jsonl
python3 deploy/multiplayer_baseline.py --check deploy/baseline/sandbox.jsonl
```

Allow roughly 12 minutes. The runner creates private temporary worlds, in-memory synthetic accounts and fresh pinned TLS identities. Both HTTP and game listeners use ephemeral loopback ports. Each trial starts a new generator JVM and server JVM with 512 MiB maximum heap each. The gateway shares its server JVM. No external service, production save or account directory is involved.

The measured host was a KVM Linux guest reporting Intel Xeon Platinum 8573C, 5 virtual CPUs, quota of 4 CPU cores and 16 GiB cgroup RAM. It ran OpenJDK 21.0.13 with Java 17 bytecode for the game. Saves used the overlay filesystem in `/tmp`. Loopback has no physical NIC budget. TLS, TCP and HTTP headers are excluded from byte counts. There was no simulated WAN delay or packet loss.

The server admits 20 login attempts per source address per five minutes. Registrations run serially. For 32 sessions the first 16 poll and send keepalives for at least 301 seconds before the second wave. Six isolated servers start staging eight seconds apart. An exclusive file lock serializes final admission, warm-up and measurement across all trials. Other JVMs can be starting, polling, sending keepalives, ticking and saving in the background. Those costs share the machine quota and can affect outliers. The original run used separate shell launches with the same lock and JVM options. The Python wrapper automates them. `completedUnix` is the modification time of each one-line result, just after measurement. The validator checks the inferred windows as a second check on serialization.

### Workloads

- Desktop trials use HeadlessBuilder and the production client. After 40 warm-up steps spaced by 50 ms, every player sends 200 movements on absolute deadlines over ten seconds. The generator polls between deadlines and catches up when late. World seed 42, terrain version 3, fixed scripted paths with no randomness. Every save starts with 192 stone cells arranged as eight two-layer work surfaces at y=83–84.
- **Spread** has groups of up to 16. Only the 32-player case needs a second group, offset by 2,048 blocks in x. **Market** stays inside a 64×64 area. One editor per four peers (one for solo) breaks one distinct block per second. Two peers per group approach together 200 ms later for automatic pickup, except solo. The generator checks receipt completion, cleared cells and total inventory gain. These scripted positions exercise replication and pickups without simulating walking physics.
- **Old** uses eight moving peers and a format −7 save containing another 10,000 remote edits starting at (5000,84,5000). The runner re-reads the migrated −8 header and verifies the full set of original cells in the forced checkpoint.
- **Render** has eight moving sessions. Two clients each draw all seven other players using their own GLFW context, production RemotePlayer interpolation, PlayerModel, voxel shader and model renderer. A framebuffer read checks for nonblack pixels. Both views run serially on the generator thread at 480×360 with a 60 Hz pacing limit, Xvfb and llvmpipe (LLVM 19.1.7). The scene excludes terrain and lighting. This measures the networked avatar path and frame pacing on software GL, not full-game GPU capacity.
- **Gateway** uses one HTTP client against MobileGateway with a pinned Sandbox backend. Login and an initial state request precede measurement. The client posts 4 moves, 1 break and 1 state request per second for ten seconds, then logs out. Movement HTTP success means the gateway accepted a pose. Its heartbeat independently coalesces and forwards poses, so `MOVE` can differ from HTTP requests. Breaks require confirmed action responses and zero backend denials.

### Reading the evidence

- All latency fields use milliseconds. Suffixes 50, 95 and 99 give nearest-rank percentiles, N gives sample count. Small samples often make p99 the maximum. `join` includes registration, TLS, snapshot and client initialization, or HTTP login for the gateway. Staging waits are excluded. `lag` starts at the scheduled deadline. `edit` and `pose` start at actual dispatch. `pose` ends when the paired peer polls a new yaw sequence. Self echoes are ignored. Superseded poses are omitted, so compare `poseN` with dispatches. `age` at draw time uses the earlier endpoint of interpolated yaw and includes the 100 ms interpolation buffer. `frame` measures completed swap-to-swap intervals including polling, pacing and glFinish.
- `scheduled` and `dispatched` count offered and locally submitted moves. Desktop queue overflow disconnects the client and fails the trial. `MOVE` and `BLOCK` count decoded commands. Subtract invalid moves and denied edits to get accepted load. Nonzero rejection counters appear by enum name. `COMMANDCount` independently counts completed commands. `edits`, `editN` and `pickedUp` show attempts, receipts and items in aggregate. `bytes` counts successfully flushed server application bytes, `moveBytes` includes poses from edits, and `httpResponseBytes` counts HTTP response bodies separately.
- `cpuCores` and `generatorCores` are process CPU seconds divided by wall seconds. `heapPeakMiB` and `pendingMaxMs` are sampled server used heap and oldest pending writer/queue age. GC counts and elapsed collection time are JVM counter deltas. Server snapshots are taken about every 10 ms except during the forced save. Peaks may be missed. `tick` uses successive cumulative work deltas only when exactly one 100 ms fixed-delay server tick completed. Compare `tickN` with `TICKCount` for coverage.
- Work and wait columns are cumulative across operations. Wait sums can exceed elapsed time with concurrent blocked handlers. The runner calls persist five seconds into each sample. `CHECKPOINTWorkMs` measures time under the server monitor, including any overlapping periodic save in the sample. It does not isolate disk latency or measure a client pause directly.

This is a short baseline. Longer warm-up, endurance, impaired networks, city simulation, large drop piles, churn and recovery remain separate certification work.
