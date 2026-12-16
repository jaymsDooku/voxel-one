# NET-13 mixed gateway results

[Hosted run 49711380049](https://github.com/jaymsDooku/voxel-one/actions/runs/49711380049) passed Sandbox 256, City 128 and City 256 in that order. Independent local repeats passed Sandbox 256 and City 128. **Both local City 256 attempts failed** the three-second desktop receipt deadline. The hosted City 256 result has no successful local replication on this revision.

All five complete traces measured clean commit `231445fe4fb07622a2be2ab64858a4cc4ed35688`. The later `59c4b29e` change only guards an asynchronous peer lookup in NetworkBridgeTest. The earlier [hosted run 49639623534](https://github.com/jaymsDooku/voxel-one/actions/runs/49639623534) passed all three scenarios on `6cf09799`, before bounded waiting for state reads. The [trial notes](../README.md) cover the initial pickup failures and the two local City 256 HTTP 503 failures on earlier revisions.

## Verify and reproduce

From the repository root on Linux, use a temporary directory. [SHA256SUMS](SHA256SUMS) covers the original **uncompressed** JSONL bytes. The files contain synthetic fixture observations, timing, counters and environment metadata. They exclude private logs, account credentials, bearer values and raw responses.

```sh
set -eu
out=$(mktemp -d)
for trace in deploy/mixed/evidence/*.jsonl.gz; do
  gzip -dc "$trace" > "$out/$(basename "$trace" .gz)"
done
(cd "$out" && sha256sum -c -) < deploy/mixed/evidence/SHA256SUMS
python3 deploy/mixed/verify.py "$out"/*.jsonl
```

To repeat the workload, use the [full commands](../README.md#reproduce) in a clean checkout of the measured commit. Each scenario uses 600 seconds of warm-up and 7,200 seconds of measurement. Each confines three JVMs to a shared four-CPU quota and 16 GiB memory with 3 GiB heap per JVM. Hosted runners used JDK 21.0.9 on AMD EPYC 9V74 (Sandbox) or 7763 (City). Local run 5 used JDK 21.0.13 on Intel Xeon Platinum 8573C. Each trace starts with the hardware and run parameters.

## Steady windows

Times are milliseconds. Triples give p95 / p99 / maximum, with maxima rounded to one decimal. The desktop edit clock runs from scheduled input through the client's accepted reply. The phone clock includes gateway HTTP, snapshot handling and convergence of the cell, inventory and drops. The separate phone acceptance column ends at the accepted response. Desktop inventory convergence is still required before another edit. Near pose age includes interpolation at the receiving desktop. Periodic state time measures the HTTP call and Java client processing from dispatch, excluding scheduling delay and extra pickup reads.

| Run | Desktop edit | Phone edit | Phone acceptance p95 | Near pose | State p95 |
|---|---:|---:|---:|---:|---:|
| Hosted Sandbox 256 | 64 / 76 / 113.4 | 231 / 284 / 323.5 | 148 | 180 / 190 / 229.2 | 47 |
| Hosted City 128 | 63 / 67 / 87.6 | 241 / 285 / 329.3 | 150 | 183 / 184 / 864.0 | 48 |
| Hosted City 256 | 76 / 89 / 128.6 | 248 / 287 / 343.8 | 151 | 192 / 197 / 964.4 | 52 |
| Local Sandbox 256 | 89 / 176 / 1616.4 | 245 / 300 / 920.3 | 160 | 192 / 238 / 1200.1 | 56 |
| Local City 128 | 76 / 127 / 762.7 | 252 / 300 / 676.6 | 164 | 187 / 207 / 1238.1 | 60 |

The gates allow desktop edit p95/p99 up to 150/300 ms, phone edit p95 up to 500 ms and near pose p95 up to 200 ms. Rare delays remain visible even in passing runs. Hosted City 256 had 8 ms of margin on near pose p95. Local Sandbox desktop dispatch lag reached 716 ms despite a 13 ms p99.

| Run | CPU cores server / gateway / generator | Tick work p99 ms | Desktop dispatch lag p99 ms | Observed HTTP queue peak | Peak sampled server backlog age ms | Terrain arrays omitted | HTTP body bytes |
|---|---:|---:|---:|---:|---:|---:|---:|
| Hosted Sandbox 256 | 0.482 / 0.215 / 0.714 | 1 | 3 | 13 | 14.3 | 147,668 | 4,168,831,820 |
| Hosted City 128 | 0.273 / 0.134 / 0.461 | 6 | 2 | 7 | 10.1 | 74,596 | 3,867,368,053 |
| Hosted City 256 | 0.496 / 0.244 / 0.900 | 8 | 8 | 17 | 22.6 | 148,186 | 7,774,017,088 |
| Local Sandbox 256 | 0.597 / 0.260 / 0.713 | 3 | 13 | 52 | 243.7 | 147,086 | 4,167,551,005 |
| Local City 128 | 0.368 / 0.190 / 0.476 | 13 | 11 | 26 | 182.4 | 74,343 | 3,863,431,935 |

CPU is the window average. The service gate is below 2.8 combined server and gateway cores. Desktop dispatch lag p99 must stay below 50 ms and tick work p99 at or below 35 ms. Local Sandbox missed individual timings for six completed ticks. SustainedHost counts these as 10,001 ms overflow penalties, so the recorded tick maximum there is a sentinel. Tick work measures execution, excluding the fixed 100 ms delay between ticks.

Omissions and HTTP response bytes subtract the steady start counters. The HTTP executor queue peak spans startup through steady end. Across all five complete runs, state lease counters `queuedReads`, `queueFull` and `queueTimeout` all remained zero. The saturated lease path has focused test coverage only in this evidence. Maximum backend heartbeat gap through steady end stayed below 1.27 seconds. No HTTP failure or server rejection was recorded in the measured windows. After measurement, each revoked bearer deliberately elicited one 401.

Every passing run retained 204 desktop and 52 HTTP sessions at 256, or 102 and 26 at 128. Phones account for 20.3125%. At 256 each client class completed 28,800 edits and phones completed 249,600 periodic reads. Counts halve at 128. All five runs recorded 120 steady checkpoints. Each City steady window confirmed one road extension of 48 new cells and 1,440 history replies through request 2440, following 45 new cells and 120 replies in warm-up. Every run passed the stalled reader, phone rejoin, 36-slot inventory and world checks, checkpoint restart, observer comparison and both zero-session drains.

Minute samples peaked at 406 / 307 / 471 MiB of used heap across server / gateway / generator respectively (rounded up). These samples can miss transient peaks. The post-GC field sums each pool's last available collection usage. Pool samples can have different ages, and Sandbox server readings stayed below 1 MiB despite substantially larger used heap. Hosted City 256 gateway post-GC readings rose from 164 to 175 MiB between the first and last steady minute. These values cannot establish a retained live set or exclude slow leaks.

## Local City 256 failures

Both repeats used the same measured revision and completed warm-up. Neither recorded a 503. No partial run contributes to the passing tables.

- **Run 5** stopped about 184 seconds into steady load. A desktop break dispatched 853 ms late was still pending after 3,002 ms from its due time. The authority showed air, one stone with the correct editor and no nearby drop. Its latest edit flush was about 1,916 ms old. Relay lateness peaked at 970 ms. Nearby diagnostic samples showed GC durations of 587 ms on the server, 975 ms in the generator and 961 ms in the gateway.
- **Run 6** stopped about 89 seconds into steady load. A placement was pending after 3,098 ms, with the server showing the placed stone and a recent flush. Relay lateness reached 2,435 ms, server tick age 2,639 ms and heartbeat gap 3,190 ms. A separate process sampling the monotonic clock every 50 ms observed a 2,363 ms interval at 08:29:58 UTC on 2026-12-16.

Shared scheduling delays are plausible. Diagnostics are sequential, flush timestamps do not prove delivery and a separate process's timing gap cannot identify the cause. Both deadline failures stand.

These are isolated loopback measurements of the server and gateway with groups of 16. The relay adds 25 ms each way on pinned TLS game connections, including the gateway backend. Phone clients are Java HTTP drivers on loopback. The measurements exclude physical phones, Swift decoding and rendering, internet HTTP latency, a public reverse proxy, and dense all-player gatherings. They do not establish production capacity or change the default player limit.
