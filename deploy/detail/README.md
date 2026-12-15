# NET-09 · Sandbox at 128 players

**The two-hour paired traffic test passed.** On [725daae9](https://github.com/jaymsDooku/voxel-one/tree/725daae90f0a2e52371f8a23577e716a33a5f8ae) the largest per-client change in MOVE bytes/s among 64 existing clients was **−2.29458%**, below the strict +10% ceiling. All 128 sessions remained connected for 7,200 measured seconds. This qualifies the specified headless distant-group workload only. The live default stays at 32. No deployment or live capacity change was made.

[Full trace](full.jsonl) · [Clean pilot](pilot.jsonl) · [Verifier](verify.py)

The full invocation ran 13:13:04 to 15:33:29 UTC on the guest clock on 15 December 2026 and exited 0. SHA-256 of full.jsonl is `c3b8473b48e5c10484a8271471a76d87d341862c9a5057b39fc8241e4a603b6e`.

## What changed

The explicit server options `--session-limit 128 --subscriptions filter` select Sandbox wire 33. Admission requires both the extended roster and detail bits and a 128-entry limit. The mobile gateway still accepts only its existing limits. Standard 30, staging 31 with off/shadow/filter, and BRICKS retain their policies.

Symmetric 32-block entry and 40-block exit subscriptions still determine eligibility. Every 50 ms a directed view ranks eligible peers by squared 3D distance then ID. The nearest 24 and everyone within 16 blocks get full priority, including interaction overflow. The next 40 use four staggered slots. Excess avatars leave the view explicitly. The last dirty pose survives a missed slot. Ordered actions, removals and model dependencies fence movement. These choices affect replication only. The authority still considers all players.

The client estimates cadence from repeated arrival gaps and uses an 85 ms close or 240 ms distant interpolation delay, with hysteresis and a nondecreasing render target. Legacy playback stays at 100 ms. Unit checks exercise 127 candidates, ties, interaction overflow, cadence, capability mismatches and playback transitions. A network test covers leaving and rejoining before the observer's first MOVE.

## Paired experiment

One isolated Sandbox host, seed 42, pinned TLS and an opaque loopback relay holding each direction for 25 ms. Four concurrent logins per wave across eight loopback source addresses preserved admission and hashing limits. First came 600 s of warm-up with 64 clients and a separate 600 s baseline. Another 64 joined the same server. The original observers retained their sessions and IDs. Each group occupied four 16-player clusters on a 20-block square. The second square was translated by 100 blocks. Both were away from spawn. Admission, convergence and keepalive settling occurred outside the measurement windows.

All clients used the same absolute 20 Hz schedule in four cohorts. Each phase restarted the same periodic movement script. Four editors per group alternated breaking and replacing one cell each every second, waiting for receipts and inventory before reusing cells. The fixture deliberately isolates pickups. This is a dense movement and distant traffic test. It does not demonstrate a 128-person market, competing pickups, a distributed world, City or mobile performance.

| Observation | 64 baseline | 128 steady |
|---|---:|---:|
| Inputs received | 768,000 | 18,432,000 |
| Completed edits | 2,400 | 57,600 |
| Original observer MOVE bytes/s, min–max | 30,030–30,180 | 29,059–29,409 |
| Mean near / far deliveries per slot per second | 19.42 / 4.98 | 18.57 / 4.95 |
| MOVE bytes, all recipients | 1,155,862,180 | 26,864,203,388 |
| Other application traffic included, total Mbps | 44.83 | 88.33 |
| Final catch-up ms | 241.9 | 227.5 |

For each original observer, divide its flushed MOVE bytes by the scheduled seconds, including final deliveries in the numerator. Divide the 128 rate by the baseline rate and subtract one. The range was −3.56% to −2.29%, averaging −2.96%. The maximum was observer index 25. The reduction coincided with lower achieved cadence. A scheduled slot can miss an input or coalesce movement, so the result does **not** establish a sustained 20 delivered poses/s per close peer. The trial gates each receiver at 16 near and 4 far per slot per second as a minimum activity check. Actual 128 ranges were 18.33–18.86 and 4.90–4.98.

- **Visibility.** 18,432,512 steady observer samples including drain, each with 24 close and 39 far slots, zero interaction overflow. No JOIN or LEAVE during measurement and zero foreign movement. No silhouettes were sent. All final remote sequences, names, edit cells, inventories and empty drop maps converged. 121 checkpoints completed. Sessions, reservations and writers drained to zero.
- **Movement and corrections.** Successful writes accounted for 18,068,304,540 near, 7,827,240,256 far, 159,667,200 ordered remote and 808,991,392 self MOVE bytes. Self includes click echoes. The client decoded matching 44-byte MOVE totals for each recipient. Private edit receipts including authoritative cell state used 2,649,600 bytes. Zero rejected edits or RESPAWN frames occurred, hence zero measured respawn distance and bytes. This does not exercise correction under prediction failure. The 52,337,364,864 CITY_STATE bytes remain a major independent cost.
- **Trace format.** The host's delivered rows, keyed by server ID, contain the four MOVE byte categories above followed by EDIT_RESULT and RESPAWN bytes. Decoded rows in fixed client order contain ID, MOVE count, foreign count, respawn count, maximum respawn distance from the scripted position and remote roster size. Visibility records observer samples, near slots, far slots and overflow. Minute counters are cumulative and sampled asynchronously. Reconciliation uses the final drained phase records.

## Responsiveness and limits

Times are nearest-rank milliseconds rounded up. Login counts each wave's slowest interactive join for all four clients. Yaw carries sequence numbers. Each receiver samples a nearby partner and a diagonal partner through the normal interpolation path. Fractional sequence is mapped to actual dispatch times using 256 entries of history. The first second of each phase is excluded from both age series to separate keepalives. Each steady series contains 18,429,440 samples with no invalid history lookups.

| Observation | Baseline p50 / p95 / p99 | Steady p50 / p95 / p99 | Target outcome |
|---|---|---|---|
| Login for each added group | 650 / 1342 / 1342 | 600 / 704 / 704 | Pass p95 ≤5000, 128/128 valid |
| Scheduled edit to receipt | 56 / 69 / 101 | 62 / 87 / 127 | Pass p95 ≤150 and p99 ≤300 |
| Click to receipt | 56 / 65 / 80 | 61 / 84 / 120 | Same thresholds met |
| Nearby pose age | 165 / 181 / 207 | 166 / 190 / 217 | Pass p95 ≤200 |
| Far pose age | 321 / 337 / 368 | 322 / 350 / 381 | Report only |
| Movement dispatch lateness | 1 / 2 / 9 | 1 / 3 / 14 | Pass p99 <50 |
| Simulation work | 1 / 2 / 3 | 1 / 4 / 7 | Below 35 at current cadence only |
| Relay lag beyond hold | 1 / 3 / 8 | 1 / 7 / 17 | Report only |

There were 38,598 steady dispatches at least one period late, worst 930 ms. Each client still sent 144,000 moves. 24 edits were deferred and charged to their original deadlines. Worst scheduled receipt was 2,199 ms. 348,480 near samples exceeded 200 ms, worst 2,512 ms. No operation was rejected. The 70,662 simulation ticks use a 100 ms fixed delay plus work. The proposed 20 Hz simulation is unmeasured.

Linux guest, five visible vCPUs, four-core quota, 16 GiB memory, JDK 21.0.13 targeting Java 17, two 1 GiB maximum heaps. Server and generator including relay averaged 0.587 and 0.800 cores combined at 34.7% of quota, below 70%. Busiest guest CPU 2 averaged 24.71% busy. Aggregate steal was 5.50% with 68 throttled periods. Application bytes exclude TLS and packet overhead. Physical NIC headroom, frame times, impaired transport and rendered experience remain unmeasured.

Queue and retained heap stability are **inconclusive**. Median sampled minute peak pending ages by half-hour were 72.7, 78.9, 96.3 and 83.4 ms. The last window exceeded the first, with a worst sample of 794.9 ms, although no bytes remained after drain. Server used heap medians fell from 108.2 to 100.0 MB comparing the first and last 30 minutes. Reported post-collection pool usage medians rose from 469 to 477 kB on the server and 82.1 to 82.9 MB on the generator. Those pools do not establish full-GC retention. The server recorded 3,145 collections totalling 11.145 seconds.

## Reproduce

From a clean checkout of the measured revision on Linux with JDK 21, Maven and Python 3, use new output paths. The launcher reads the absolute Surefire test classpath. Only synthetic data and ephemeral loopback endpoints are used.

```sh
mvn -pl distribution -am -Dtest='DetailTrialTest,NetworkBridgeTest,AdmissionTest,BrickSessionTest,ServerMetricsTest,*MultiplayerTest,SustainedTrialTest,SubscriptionTest,*ProtocolCompatibilityTest,RemotePlayerTest,OutboxTest' -Dsurefire.failIfNoSpecifiedTests=false test
python3 deploy/detail_trial.py pilot target/detail-pilot.jsonl
python3 deploy/detail_trial.py full target/detail-full.jsonl
```

77 focused tests passed. Require zero process exit, then from the evidence checkout run `python3 deploy/detail/verify.py deploy/detail/full.jsonl` or substitute the new full trace. The clean pilot uses 10, 20 and 60 seconds and is rejected by the verifier. Earlier uncommitted pilots stopped at [first admission](failed-1.jsonl) when a prior pose was null and a LEAVE went missing, then [warm-up](failed-2.jsonl) with 52 invalid startup age samples. The fix checks roster key membership and allows one second before age sampling. A third development pilot passed before the clean pilot. None of these contributed samples to the full trace.

## Post-trial diagnostics

After the measured revision, shutdown reporting changed only for DETAIL. The earlier staging proposal counters omitted scheduled movement and some directed roster changes. Staging still prints its proposal summary. DETAIL now snapshots existing successfully flushed application message and byte counts before disconnecting writers. MOVE includes self echoes and ordered poses, JOIN includes READY roster messages and self joins, and LEAVE counts directed removals. EDIT_RESULT and RESPAWN are separate. The snapshot excludes initial snapshot contents, failed writes and transport overhead. Work still in flight may finish after sampling. Use the paired trial above for per-tier visibility and cadence. This reporting change did not alter scheduling, delivery, trial counters or the recorded run.
