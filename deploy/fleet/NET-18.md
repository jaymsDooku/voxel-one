# NET-18 · 1,000 active Sandbox clients across eight worlds

On 16 December 2026, **eight headless worlds each sustained 125 clients from
15:47:16.000 to 17:47:16.000 UTC**. That gives 2,000 active player-hours
before any drain. The slowest recovery was the host replacement at **45.262 seconds**.
The concurrency, recovery and save checks passed. **Edit convergence p95 was
151 ms on every world, missing the proposed 150 ms target.**

| GitHub Actions run, attempt 1 | Revision | Workload | Verified result |
| --- | --- | --- | --- |
| [Pilot 49830552528](https://github.com/jaymsDooku/voxel-one/actions/runs/49830552528) | [9debe832](https://github.com/jaymsDooku/voxel-one/commit/9debe832e0b51440dc183bba3191f3acc353248e) | 125 clients for 30 steady seconds, plus standby | [60.835 s replacement](evidence/49830552528/result.json) |
| [Fleet 49832805981](https://github.com/jaymsDooku/voxel-one/actions/runs/49832805981) | [8dd4cfb0](https://github.com/jaymsDooku/voxel-one/commit/8dd4cfb044ada7d46e3cc8ecb3f6cef4dda051b1) | 1,000 clients for 7,200 steady seconds, plus standby | [Eight recoveries and runner times](evidence/49832805981/result.json) |

All figures below refer to the fleet run alone. Times are UTC.

## Concurrent play

Nine standard GitHub-hosted Linux jobs had distinct boot identifiers. The standby
tested 125 clients in a separate disposable world, stopped it and entered its wait
at 15:29:04.206. The latest active world began movement at 15:29:49.008.
All eight therefore had at least 17 min 26.992 s of moving warmup before the
counted window, exceeding the required ten minutes plus five seconds of padding.
The first world's last pre-drain sample ended at 17:47:28.875. The common
observed interval lasted 2 h 17 min 39.867 s. The verifier checked UTC against
each process's monotonic clock and credited only the scheduled two hours.

Every ten-second sample reported 125 active clients, zero relay errors and 200
movement and poll cycles per client. The minimum observed advancing peer count
was 180 per client per sample. No clients were replaced during steady play.
Across the eight original worker lifetimes the clients dispatched 178,625,000
moves. The worst per-world dispatch lag p99 was 2 ms.

The eight editors per world completed **571,408 edits** across those same
lifetimes, including warmup and the staggered wait before each drain. The
ten-second records contain cumulative counters. The total sums the last
pre-drain counter on each world once. It excludes the standby preflight and
does not isolate the two-hour window.

Each world's final cumulative receipt histogram reported p50/p95/p99 of
101/151/151 ms, with a fleet maximum of 201.297 ms. The timer runs from the
scheduled edit until the client observes the accepted cell, inventory and
pickup state. Clients check convergence on their 50 ms movement cycle.
Histogram percentiles round individual durations up to whole milliseconds.
The 151 ms bucket covers durations above 150 and through 151 ms. The p95
miss remains visible at this resolution, even though p99 met the proposed
300 ms target. The verifier enforces a three-second convergence deadline.
These measurements include pickup and polling delay and cannot isolate
server acknowledgement time.

## Rolling recovery

The first row moves a stopped world to the preflighted runner. The other
seven rows restart the worker on its existing storage. Recovery ends when
the restored worker starts play after all 125 clients are interactive and
verified. The ranges below never overlap.

| World | Drain began | Play resumed | Recovery (s) | Rejoin p95 (ms) | Pre-drain edits |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 0 | 17:47:28.876 | 17:48:14.138 | 45.262 | 380 | 66,536 |
| 1 | 17:50:26.052 | 17:51:05.831 | 39.779 | 379 | 67,896 |
| 2 | 17:53:23.352 | 17:54:00.379 | 37.027 | 365 | 69,416 |
| 3 | 17:56:29.009 | 17:57:10.125 | 41.116 | 402 | 70,376 |
| 4 | 17:59:28.947 | 18:00:08.899 | 39.952 | 378 | 72,056 |
| 5 | 18:02:31.894 | 18:03:12.200 | 40.306 | 379 | 73,656 |
| 6 | 18:05:27.440 | 18:06:07.239 | 39.799 | 387 | 75,016 |
| 7 | 18:08:26.594 | 18:09:10.294 | 43.700 | 458 | 76,456 |

Mean recovery was 40.868 s. World 0 took 60 ms to drain and close. Its
saved-to-received interval was 5.485 s, including artifact handoff. The full
45.262 s also includes packaging, worker startup, fresh credentials, TLS,
jitter and verification. All restored worlds continued through 18:11:26.000.

Reconnect attempts spanned 21.547–21.699 s per world, covering 22 one-second
buckets with at most seven starts in any rolling second per world. Pooling the
1,000 per-client differences between ready and attempt times gives nearest-rank
p50/p95/p99 of 362/407/525 ms, maximum 705 ms. Those differences exclude time
waiting for an attempt to start.

All eight stopped snapshots matched their restored SHA-256 manifests. A
different fallback seed and no fixture replay on restart tested persistence.
The 1,000 named clients rejoined their assigned worlds. The worker and clients
verified all 36 inventory slots per player, 64 broken cells across the fleet,
one stone per editor, and zero outstanding drops. All workers drained to zero
sessions. Only the [structured evidence](evidence/49832805981/) is archived here.

## Compute cost and limits

The nine measured job intervals totaled **1,453.05 runner minutes**, including
164.18 standby minutes. This equals **0.726525 runner minutes per active
player-hour** (1,453.05 ÷ 2,000). The numerator includes setup, warmup, waiting,
steady play and recovery through each worker's final trace event. It excludes
the planning and verification jobs, final trace upload and cleanup.

[Standard GitHub-hosted runners for public repositories](https://docs.github.com/en/billing/concepts/product-billing/github-actions)
carry no compute charge. At that rate the measured test cost **USD 0 per
active player-hour**. For illustration, a hypothetical rate of USD 1 per
runner-hour would yield USD 0.01211 per active player-hour for the same
measured intervals. This is a test cost, with no production hosting, storage
or external bandwidth estimate.

The [workload](README.md) uses distinct account namespaces, isolated roots,
non-strict movement and 50 ms simulated loopback RTT. Each JVM hosts both
clients and server. The standby runner remained allocated after preflight and
started a fresh worker for recovery. The drill tested planned replacement
after shutdown. It provides no evidence for crash fencing, a shared account
service, WAN conditions, rendered clients, or 1,000 players in a single world.
Production capacity and session limits remain unchanged.

## Reproduce the results

From the checkout root on Linux with Python 3.11+, GNU gzip and coreutils,
run the following in Bash. Each archive was generated from its original
JSONL file with `gzip -n -9 -c`, omitting the filename and timestamp.
The first checksum file covers the archives, the original result and the
trace manifest. The second covers the decompressed bytes. The last comparison
checks the verifier output byte for byte against the hosted result.

```bash
set -euo pipefail
work=$(mktemp -d)
for run in 49830552528 49832805981; do
  src="$PWD/deploy/fleet/evidence/$run"
  dest="$work/$run"
  mkdir "$dest"
  (cd "$src" && sha256sum -c SHA256SUMS)
  for archive in "$src"/*.jsonl.gz; do
    gzip -dc "$archive" > "$dest/$(basename "$archive" .gz)"
  done
  (cd "$dest" && sha256sum -c "$src/TRACES.sha256")
  if [[ "$run" == 49830552528 ]]; then
    mode=smoke
    epoch=1797434530000
    head=9debe832e0b51440dc183bba3191f3acc353248e
  else
    mode=trial
    epoch=1797436036000
    head=8dd4cfb044ada7d46e3cc8ecb3f6cef4dda051b1
  fi
  python3 deploy/fleet/verify.py "$dest" "$mode" "$epoch" "$run" 1 "$head" > "$dest/result.json"
  cmp "$src/result.json" "$dest/result.json"
done
```
