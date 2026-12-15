# NET-05 delivery measurements

On the same isolated Linux host, eight healthy TLS readers needed **90.8% fewer writer flushes** at the median. Median per-run p99 queue age increased from **1.44 to 2.25 ms**. The batcher waits up to a nominal 1 ms from the oldest enqueue. Scheduling, contention and earlier writes can add delay. Median p99 edit round trip changed from 7.50 to 5.19 ms, with marked run-to-run variation. These short loopback runs do not establish a general latency improvement or a session capacity limit.

## Reproduction

Use separate clean worktrees for `8a13f2b` (measurement hook and trial on top of `13bce0a`) and `3bdb2ad` (bounded writer). Run the following once in each tree. The test runs three repetitions. Maven 3.9.11, OpenJDK 21.0.13 targeting Java 17, four CPU quota and 16 GiB memory limit. The local Maven wrapper supplied settings, a dependency cache and a 2 GiB Maven heap.

```sh
mvn -pl distribution -am -Dtest='DeliveryTrial#trial' -Dsurefire.failIfNoSpecifiedTests=false test
```

Each repetition starts a fresh local world with pinned TLS, registers eight readers at spawn, allows 150 ms to settle and sends 100 rounds spaced by a 40 ms sleep. Each reader sends a burst of three ordinary moves every round and one edit every fifth round. All six runs verified 2,400 inbound moves, 160 inbound edits and 160 outbound receipts. Each reader decoded IDs 1 through 20 in order, checking acceptance, edit and authoritative cell. One dig succeeded and 159 distant edits were denied per run. No staging or live service was used.

| Revision | ms | Events | Flushes | Flushes/s | Queue p99 µs | Through flush p99 µs | Edit p99 µs | Replacements | Peak peer bytes |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Before 1 | 4088 | 19562 | 19562 | 4785 | 3260 | 3370 | 28750 | 0 | — |
| Before 2 | 4062 | 19562 | 19562 | 4816 | 1200 | 1250 | 7500 | 0 | — |
| Before 3 | 4063 | 19562 | 19562 | 4815 | 1440 | 1470 | 4480 | 0 | — |
| After 1 | 4054 | 7917 | 1942 | 479 | 2730 | 2890 | 6620 | 11645 | 12072 |
| After 2 | 4045 | 7861 | 1809 | 447 | 2250 | 2460 | 5190 | 11693 | 12072 |
| After 3 | 4042 | 7770 | 1762 | 436 | 2070 | 2140 | 4470 | 11800 | 12072 |

Events are individual delivered frames across all peers, including periodic city traffic. Flushes are successful writer flush calls for the measurement window. Handshake, snapshot and READY are outside the window. Queue age runs from enqueue to batch start. Replacement retains the first outstanding timestamp for the entity. Through-flush age ends at successful flush. Both histograms count one sample per delivered frame, rounded up to 10 µs with a 1 s overflow bin. Edit latency uses 160 client-side samples timed through receipt decoding. Percentiles use nearest rank. Queue populations differ because replaced poses never reach the wire. The probe observes successful delivery only. Peak peer bytes and coalesces are server lifetime counters including join work. The old object FIFO had no byte counter.

## Slow peer isolation

```sh
mvn -pl distribution -am -Dtest='ServerMetricsTest#pausedReaderExpiresWithoutBlockingHealthyReceipts' -Dsurefire.failIfNoSpecifiedTests=false test
```

On revision `f4c3cd6` one pinned TLS reader stopped consuming after READY with 2 KiB requested socket buffers. Two healthy peers continued the same burst pattern for 125 rounds. In the measured run, the oldest pending age sampled every round reached **2057 ms**. The 2 s watchdog with a 100 ms scan interval closed the stalled TCP transport with OUTPUT_QUEUE. Peak outstanding application bytes for any peer were 127429. The server recorded 1313 pose replacements. Both healthy readers decoded all 25 receipts each in order, including 49 denials across the pair. Their combined p99 edit round trip was 17.14 ms. Each decoded exactly one LEAVE for the departing entity. The test can fill a larger OS window by injecting inventory frames on the paused connection only. This run used ordinary traffic alone (extraFrames=false). The paused account could log back in. All session reservations and writer registrations cleared at teardown.

The watchdog uses elapsed time independent of delivery samples and of the world monitor. The 4 MiB byte limit and 512-frame limit include in-flight work until flush. These limits cover encoded application payloads, excluding TLS and kernel buffers. READY flushes independently. Ordinary batches target at most 64 frames or 32 KiB, with a larger legal frame sent alone. At most 64 admitted entities can have a queued replacement each. Ordered events take priority, with a pending pose selected after eight ordered events when its dependencies have been served.

## Regression checks

All 49 selected tests passed on `3bdb2ad`. The subsequent test-only refinement verified each LEAVE ID individually and passed the targeted slow-peer rerun above. The broader suite includes a temporary flush gate that releases in time for the delayed observer to receive the newest of 60 movements. NET-03 baseline checks remain unchanged.

```sh
mvn -pl distribution -am -Dtest='OutboxTest,ServerMetricsTest,AdmissionTest,*MultiplayerTest,*ProtocolCompatibilityTest,BaselineTest,CityHistoryNetworkTest' -Dsurefire.failIfNoSpecifiedTests=false test
```
