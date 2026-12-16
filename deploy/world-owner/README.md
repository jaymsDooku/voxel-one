# NET-14 world owner verification

The server transfers the initialized world to one mutation thread. TLS readers wait
for one receipt at a time. The bounded command queue has the profile capacity plus
32 login slots. A separate control queue reserves room for disconnect, shutdown
and storage completion. A deferred request retains its original command slot.
The owner alternates nonempty queues and checks deadlines after each turn. After
an overrun it runs one callback per due timer and skips missed periods. Even a
permanently overdue timer yields to queued commands.

The publisher consumes immutable cuts in FIFO order. The owner keeps chunk
credits and visibility decisions. The encoder owns City cursors, compression and
wire caches. The output stage limits outstanding work to 32,768 jobs, 128 MiB of
estimated retained data and two seconds of queue age. Accounting includes the
in-flight job, charges shared City cuts once and estimates memory by payload
type. Actual JVM heap usage depends on object layout and sharing. Overflow
or a bad encode closes the affected consumers. Existing per-peer Outbox limits,
save and protocol formats, and the default 32-player profile are unchanged.

## Reproduce

Use Linux, JDK 21 targeting Java 17 and Maven 3.9.11. Run from the repository
root with no other CPU-intensive jobs. All data, TLS identities and accounts
are temporary local fixtures. The dedicated acceptance run **requires**
`-Dnet14.enforceBudget=true`.

```sh
mvn -pl distribution -am -Dtest=WorldReplayTest \
    -Dsurefire.failIfNoSpecifiedTests=false -Dnet14.enforceBudget=true test

mvn -pl distribution -am \
    -Dtest=WorldOwnerTest,WorldReplayTest,ServerMetricsTest,NetworkBridgeTest,AdmissionTest,ChunkStreamTest,CityStreamTest,BrickSessionTest,DurableStoreTest,SubscriptionTest \
    -Dsurefire.failIfNoSpecifiedTests=false test

LIBGL_ALWAYS_SOFTWARE=1 xvfb-run -a -s '-screen 0 1280x800x24 +extension GLX' \
    mvn -pl distribution -am \
    -Dtest="$(find distribution/src/test/java -name '*Test.java' -printf '%f\n' | sed 's/.java$//' | sort | paste -sd,)" \
    -Dsurefire.failIfNoSpecifiedTests=false test
```

The [recording and harness](../../distribution/src/test/java/dev/jayms/net/WorldReplayTest.java)
run six fresh MIXED128 City servers with seed 748291 and one real TLS desktop
client each. Each replay covers 192 windows of four 12.5 ms detail groups,
96 item and City ticks, a checkpoint, ordered client swaps and moves, plus
24,576 trusted edits in 128-cell alternating batches. Input sequence, window
numbers and batching are in the fixture. Chunk ACK arrival varies with transport
and can change the amount of coalescing.

Odd-numbered runs hold the storage worker inside `Streams.checkpoint` from
window 32 through the measured interval. They also stop the encoder inside
the first post-capture City delivery hook after real compression. While both
workers are stopped the fixture requires another MOVE on the authoritative
peer, trusted edits and a City step. It resumes encoding at window 40, requires
nonzero new City overview and chunk page bytes before releasing storage, waits
for two successful checkpoints before close and reopens the world. A separate
[bridge fixture](../../distribution/src/test/java/dev/jayms/net/NetworkBridgeTest.java)
pauses settlement, verifies an unrelated movement and disconnects a deferred
entrant before retry.

The live digest includes generator, seed, models, edits sorted by key, named
inventories and health, drops and poses by ID, City frame and bridge journal.
Timing samples, random history identities and transport caches are excluded.
The persistence digest omits transient peers and the empty City-mode bridge
journal. Recovery checks the reconstructed world and the full saved City frame
through its reader. It also checks reconstructed City time, roads, buildings
and citizen count. City restore initializes travel state again, so a bytewise
comparison of the reconstructed simulation with its pre-save frame differs.

## Budget and scope

Each run discards 32 warm-up windows and measures 160 windows. Nearest-rank
p99 must be **at most 35 ms in each run**, using the
[existing tick budget](../mixed/evidence/README.md). The measure sums real
monotonic elapsed time on command and control turns, capture, simulation and
publication planning across four groups. It includes preemption during work
and excludes idle waits, TLS, encoding and storage. Simulation deadlines use
the recorded clock. Zero logical lateness is expected and cannot establish
real-time pacing. This short replay exercises contention and determinism.
It does not certify sustained throughput, full population, or network latency.

Normal CI runs the functional assertions and reports timings. The dedicated
acceptance command also enforces p99. During development, parallel JVM builds
and a stress-grid suite coincided with p99 values of 49.464 ms and 48.308 ms
in separate attempts. Both exceed the target. Run the acceptance check alone
and retain its complete six-run results.

## Recorded acceptance result

Runtime and fixture commit `50669d71b1a2ba35862631987221744cc84bfaa3`
with distribution source tree `4b4b5e79fea86209a3d7d6392479ef38ae3e5bca`.
The report-only commit preserves that tree. Linux amd64 KVM, Xeon Platinum
8573C, five visible logical CPUs with a four-core cgroup quota, Debian
OpenJDK 21.0.13, Maven 3.9.11. The local Maven executable was
`/workspace/toolchain/mvn`.

All six runs of the dedicated command passed. Across 960 measured windows the
highest per-run p99 was 27.772 ms. The worst single window took 56.182 ms.
Every run produced SHA-256
`f71173b2ae7d4a4591cde2a315907f76b7059b358f24d51c5b103352f9e56995`.
All persistence comparisons passed. Each row had zero skipped deadlines, zero
logical lateness and zero deferred requests at window boundaries. The separate
paused bridge fixture required a nonzero deferred count.

| Run | Gates | p50 ms | p95 ms | p99 ms | Max ms | Peak queue | Max age ms | Overview bytes | Page bytes |
|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 0 | none | 1.917 | 14.427 | 27.772 | 40.465 | 3 | 27.205 | 106863 | 321282 |
| 1 | both | 1.841 | 12.490 | 24.248 | 56.182 | 2 | 46.648 | 106863 | 323562 |
| 2 | none | 1.318 | 5.545 | 20.827 | 30.160 | 2 | 29.825 | 106863 | 329822 |
| 3 | both | 0.876 | 4.839 | 13.386 | 13.876 | 2 | 13.620 | 106863 | 323156 |
| 4 | none | 0.861 | 4.488 | 10.648 | 14.338 | 2 | 14.080 | 106863 | 311537 |
| 5 | both | 1.328 | 8.662 | 19.567 | 20.134 | 2 | 19.061 | 106863 | 299382 |

The focused command passed 55 tests on a separate build copy of this source
tree. Its functional replay, concurrent with other tests, reported a first-run
p99 of 35.282 ms. That run also exceeded the timing target. These observations
make the results sensitive to the host's other workloads.

An earlier broader distribution run under Xvfb executed 181 tests. The optional
asset browser test was skipped and one City timeout assertion failed because
its fixture still locked the old monitor. The corrected MobileGatewayTest
class passed all 13 tests on rerun. The broad run predates the final writer
startup fence and the additional settlement test. The full 43-class command
above is provided for regression testing.
