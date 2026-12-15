# NET-06 · 64 active Sandbox sessions

**The two-hour loopback trial passed on [efa747d](https://github.com/jaymsDooku/voxel-one/tree/efa747d16cad154ec0902eeef2c7b03d62c83adb).** The generator and server used that clean source tree. There were 64 desktop protocol clients throughout the 7,200 measured seconds, no unexpected disconnects and no rejected operations. The shipped default remains 32. This single headless test does not establish a live capacity, rendered frame rate, physical network headroom, or performance in City.

The [full JSON Lines trace](full.jsonl) contains 10 warm-up and 120 measured minute checkpoints, final counters after catch-up, the separate fault, gateway and recovery observations, and the successful exit marker. Its SHA-256 is `9b65c4b190b6c63b97677e7e06669ece7c99bdb481eb8e6bbe48edb9156814c0`. The [short pilot](pilot.jsonl) used the same build and a separate dataset. The guest clock recorded the full invocation from 09:31:06 to 11:42:53 UTC on 15 December 2026.

## Measurements

All percentiles are in milliseconds. Desktop histograms use nearest rank and round up to whole milliseconds. The HTTP probe uses elapsed nanoseconds converted to milliseconds.

| Observation | Samples | p50 | p95 | p99 |
|---|---:|---:|---:|---:|
| Login through interactive roster | 64 | 623 | 1,601 | 1,601 |
| Scheduled edit to receipt | 115,200 | 56 | 69 | 94 |
| Click to receipt | 115,200 | 56 | 65 | 87 |
| Nearby interpolated pose age | 9,215,616 | 154 | 162 | 186 |
| Server tick work | 71,426 | 1 | 1 | 3 |
| Movement dispatch lateness | 9,216,000 | 1 | 1 | 5 |
| Relay lateness beyond each 25 ms hold | 62,274,271 | 1 | 3 | 9 |
| Healthy scheduled edit during fault | 976 | 57 | 79 | 107 |
| Healthy nearby pose during fault | 75,268 | 154 | 169 | 196 |
| Gateway confirmed edit | 10 | 109.4 | 173.7 | 173.7 |

- **Activity.** Sixteen waves of four simultaneous pinned TLS logins used four loopback source addresses, preserving the hash and login limits. All valid initial joins succeeded. Each wave includes the version 30 to 31 retry, READY, all roster names and a movement seen by every other participant. Each member receives the slowest completion time of that wave. The 64 desktop clients used four staggered cohorts at 20 Hz, 144,000 movements each. The server counted all 9,216,000. Absolute deadlines preserve the schedule across delays. 8,252 dispatches were at least 50 ms late, worst 257.1 ms. Late actions catch up and remain in the statistics.
- **Mutations.** In each of 16 nearby groups one player alternately broke and replaced a stone once per second. The generator waited for each authoritative receipt, drop pickup and matching inventory before reusing the cell. No actions required deferral, no requests were left pending and 57,600 complete cycles finished. The worst scheduled receipt took 594.9 ms. One explicit checkpoint during movement plus periodic saves yielded 121 checkpoints. All final cells, inventory counts, empty drop maps and every remote's final sequence converged within 50.1 ms of stopping the schedule.
- **Pose age.** Each receiver sampled its partner through the normal 100 ms interpolation path. Yaw carried a monotonically increasing sequence. Interpolated sequence values map to interpolated actual dispatch times in a bounded history. Sampling starts six moves into each phase. There were zero invalid samples and 44,816 over 200 ms, with a maximum of 714.2 ms. The gate is p95 ≤200 ms. This measures the headless render input. No GPU or display was attached.
- **Tick coverage.** The server's actual simulation uses a 100 ms fixed delay plus work. The proposed 20 Hz simulation remains untested. Snapshots at about 20 ms recovered 71,422 individual work durations. Four ticks fell in gaps and were conservatively assigned overflow. The 10,001 ms tick maximum in the trace is that sentinel. No actual duration is inferred for those four.
- **Separate impairment.** After steady catch-up a fresh login negotiated a small 8 KiB receive buffer for the fault only. The relay then stopped reading that peer's downstream traffic for the 61-second scenario. Exactly one output queue rejection occurred. All 63 healthy clients continued moving (1,220 moves each) and all 16 editors continued. Pose sampling excludes the affected pair. The evicted account rejoined, then a deliberate disconnect and replacement restored 64 sessions with 63 remotes each.
- **Gateway and rollback.** After all desktop clients drained, one real HTTP gateway session independently sent 40 moves, 10 confirmed edits and 10 state reads through a pinned backend. Gateway edit p95 met the 500 ms target. This is a short API probe. The server and gateway then stopped. A fresh default process reopened the same world, account store and TLS identity. The gateway state reported protocol 30 and both capacities 32. All 32 desktop accounts joined, the next valid account received “Server full or stopping.” and a replacement filled a released slot. Both processes drained to zero active sessions, reservations and writers. The saved 408 cells and all 65 then 66 inventory records matched expected contents, with zero remaining drops.

## Resource observations

OpenJDK 21.0.13 ran Java 17 bytecode on a Linux guest reporting Xeon Platinum 8573C, five visible CPUs, cgroup v2 quota 400,000/100,000 µs (four cores), 16 GiB RAM and overlay-backed temporary storage. Each JVM used `-Xmx1g`. No CPU affinity overrides were applied. Both game and HTTP listeners used ephemeral loopback ports. The relay holds ordered TLS ciphertext 25 ms in each direction. Its 50 ms nominal RTT excludes scheduling, TLS and server work.

| Steady indicator | Observation |
|---|---|
| CPU | Server 0.343 cores, generator including relay 0.518, combined 0.861 (21.5% of four, below the 2.8-core threshold) |
| Guest CPU counters | Busiest virtual CPU 0 averaged 16.55% busy. Aggregate steal 3.06%. The cgroup reported 14 throttled periods out of 72,000 |
| Server delivery | 55,162,709 flushes, 1,182,333 superseded poses. Application egress 58.66 Mbps including 25.93 GB MOVE and 26.45 GB CITY_STATE. Per-family totals exclude transport overhead |
| Backlog | Median sampled minute peak pending age fell from 82.9 to 54.0 ms comparing first and last 30 minutes. Worst observed 252.1 ms. Zero queued bytes after drain |
| Server memory | 1,024 collections totalling 2.44 s. Sampled used heap median fell from 106.1 MB to 93.1 MB across the same windows |

The heap pool collection counters are partial JVM observations. Server post-collection medians were 52.8/49.6 kB. The generator's reported post-collection pool usage stepped up around minute 85, with first/last-window medians 15.5/52.0 MB. The trace cannot establish retained heap across full collections. Check this on an isolated generator before broader capacity claims. The guest has no assigned physical NIC budget.

## Earlier attempts and changes

These [first](failed-1.jsonl), [second](failed-2.jsonl) and [third](failed-3.jsonl) excerpts are separate failed runs. None contributed samples to the passing trace.

1. At minute 32 an outstanding edit tripped a one-second fixture assertion. The harness now queues at most four dependent actions and charges each latency to its original deadline. Any incomplete action still fails.
2. A full duration ended with a drop still visible after one second and 27 pose samples outside the old 64-entry history. The cause was not established. The harness now uses 256 slots, records age tails by receiver, leaves all steady receive windows at defaults and allows up to ten seconds for final catch-up with explicit checks of every remote's last movement.
3. All phases completed but steady pose p95 was 203 ms. During impairment healthy pose p95 was 228 ms and scheduled edit p95/p99 was 164/306 ms. The app now wakes writers for initial work or early flush thresholds and uses one server timer for idle writers' first movement, retaining the original 1 ms deadline. READY, full batches and shutdown wake immediately.

Sequential exploratory pilots found no consistent benefit from CPU affinity. One unpinned control observed about 58,958 guest context switches/s and two unpinned timer pilots observed about 32,798 and 33,034/s. Guest steal varied (8.1%, 9.2%, 4.7%). The first timer pilot failed the extra generator dispatch gate. These short comparisons cannot isolate causality. Reliability under different host contention still needs testing.

## Reproduce

Use a clean checkout of the tested revision, Linux with loopback aliases, JDK 21, Maven and Python 3. The runner uses the absolute test classpath from the Maven Surefire report. Output files must be new. Run scenarios sequentially. On the measured guest the Maven executable was `/workspace/toolchain/mvn`.

```sh
mvn -pl distribution -am -Dtest='SustainedTrialTest,AdmissionTest,ServerMetricsTest,OutboxTest,BaselineTest,HeadlessBuilderTest,*ProtocolCompatibilityTest,*MultiplayerTest' -Dsurefire.failIfNoSpecifiedTests=false test
python3 deploy/sustained_trial.py pilot target/pilot.jsonl
python3 deploy/sustained_trial.py full target/full.jsonl
```

The deterministic fixture uses Sandbox seed 42 and 408 initial stone cells. Synthetic credentials, saves and keys live in a temporary directory. No production service is used. A nonzero exit, missing final marker or partial run fails. From the evidence checkout, run `python3 deploy/sustained/verify.py deploy/sustained/full.jsonl` for an independent count and gate check. This verifier also rejects the pilot and each failure excerpt.

## Integration after the measured revision

The full trial revision passed 59 focused tests. After merging upstream `da09816a`, [71be794](https://github.com/jaymsDooku/voxel-one/tree/71be794c4c52ff46ea12c7af9343fb74e4100997) passed 80 focused tests and a separate [integration pilot](integration-pilot.jsonl). The expanded Maven test selection added `BrickSessionTest,NetworkBridgeTest,BridgeJournalTest,BridgeFallTest` to the command above. The upstream bridge logic touches movement, Sandbox ticks and edits. Standard 30 and staging 31 still use 32 and 64 positions respectively. This fixture still writes the -8 save because it does not select the brick profile or create a bridge journal.

That pilot measured **60 seconds** after a ten-second warm-up. Its 76,800 movements and 960 edits completed with pose p95 160 ms and scheduled edit p95/p99 64/89 ms. Catch-up took 47.1 ms. The impaired scenario reported healthy pose p95 158 ms and scheduled edit p95/p99 62/71 ms. Gateway confirmed edit p95 was 118.5 ms. The default process refused the extra login, reused a slot and verified all 408 saved cells, 66 inventories and zero drops. The two-hour result above remains specific to the earlier measured revision.
