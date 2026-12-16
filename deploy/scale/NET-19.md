# NET-19 · 10,000 active Sandbox clients on 40 worlds

On 16 December 2026, **40 independent worlds each sustained 250 sessions for
five minutes**. At 8 Hz, the clients completed 24 million movement and poll
cycles and 96,000 verified edit receipts. After one JVM hosting three worlds
was killed, a preflighted runner restored all 750 displaced users. The fleet
returned to full play in **139.792 seconds** and continued together for
**160 seconds**. The concurrency, save and recovery checks passed.

**Edit convergence p95 was 251 ms on every world**, missing the proposed
150 ms target by 101 ms. P99 was 251 ms fleet-wide and at most 252 ms on
any world, within the proposed 300 ms p99 target. The workload polls every
125 ms and includes pickup time. It cannot isolate server acknowledgement
latency. This is a lower-rate, short-duration scale result. The preceding
[NET-18 soak](../fleet/NET-18.md) tested 1,000 clients for two hours at 20 Hz.

## Hosted progression

All times are UTC on 16 December 2026. Each row is GitHub Actions attempt 1.
The steady interval includes the start and excludes the end. The last time
is the scheduled end of play, including the recovery allowance and tail.
The replay commands below pin the full commit hashes and epoch values.

| Run | Revision | Mode | Active load | Steady interval | End | Outcome |
|---|---|---|---:|---|---|---|
| [49879267773](https://github.com/jaymsDooku/voxel-one/actions/runs/49879267773) | [e2ed5303](https://github.com/jaymsDooku/voxel-one/commit/e2ed530372e380bcb80e7830b03f44e984806f0c) | pilot | 2 × 250 | 19:09:39–19:10:39 | 19:15:49 | [Passed, 99.843 s](evidence/49879267773/result.json) |
| [49885795210](https://github.com/jaymsDooku/voxel-one/actions/runs/49885795210) | [e1692aec](https://github.com/jaymsDooku/voxel-one/commit/e1692aec6e86393067a191fedb3a8d9e18e6dc9d) | step | 12 × 250 | 19:43:41–19:48:41 | 19:53:51 | [Passed, 99.803 s](evidence/49885795210/result.json) |
| [49892243676](https://github.com/jaymsDooku/voxel-one/actions/runs/49892243676) | [a51f1111](https://github.com/jaymsDooku/voxel-one/commit/a51f1111b16d34f3a3c730b40662448beb195eaf) | trial | 40 × 250 | 20:37:28–20:42:28 | 20:51:38 | [Failed cold replacement](evidence/49892243676/) |
| [49904309448](https://github.com/jaymsDooku/voxel-one/actions/runs/49904309448) | [cf36ec32](https://github.com/jaymsDooku/voxel-one/commit/cf36ec32331878741936403abc008fcfd4769571) | warm-pilot | 3 × 250 | 21:14:04–21:15:04 | 21:20:14 | [Passed, 139.634 s](evidence/49904309448/result.json) |
| [49908014457](https://github.com/jaymsDooku/voxel-one/actions/runs/49908014457) | [ad9f9b72](https://github.com/jaymsDooku/voxel-one/commit/ad9f9b72a81dabe15a3757c1c296d6fe9c4114ac) | warm | 40 × 250 | 21:45:09–21:50:09 | 21:55:19 | [Passed, 139.792 s](evidence/49908014457/result.json) |

The cold run completed the initial workload on 20 active runners. It released
the capacity-test VM and requested a new machine after the kill. Its
replacement harness started 597.529 seconds after the kill. The two worlds
reported interactive clients after 669.492 and 669.516 seconds, past both
the 480-second limit and the end of survivor play. The verifier rejects the
incomplete standby trace. No result file or recovery credit is assigned.
The next two runs held a warm runner throughout and enforced a tighter
240-second recovery budget. Results below use **49908014457 alone**.

## Continuous activity

Fifteen standard Linux runners hosted the 40 active worlds. Ten ran three
worlds each and five ran two each. A sixteenth distinct VM completed a
three-world, 750-client preflight and entered standby at 21:26:47.972.
The last active worlds began moving at 21:26:49.001. The counted window
therefore followed over 18 minutes of common moving warmup.

Each world emitted 30 ten-second samples during the counted window. All
1,200 samples showed 250 sessions, zero relay errors, 80 moves and polls per
client and at least 79 observations of an advancing designated peer per
client. That gives 600,000 movement offers and 2,400 completed edits per
world, or 833⅓ active player-hours across the fleet. The verifier checks
UTC against each process's monotonic clock. It counts only operations
scheduled during the common interval, even when an edit converges later.

## Latency

Each cell in the last four columns shows the **highest world value** and a
world ID in parentheses. Ties show one representative. Pooled values use
the nearest rank over all observations. Per-world distributions are in
the [original result](evidence/49908014457/result.json).

| Operation and unit | Count | Pooled p50 / p95 / p99 / max | Worst p50 | Worst p95 | Worst p99 | Worst max |
|---|---:|---|---:|---:|---:|---:|
| Movement dispatch, ms | 24,000,000 | 1 / 1 / 2 / 43 | 1 (0) | 1 (0) | 2 (1) | 43 (16) |
| Edit convergence, ms | 96,000 | 126 / 251 / 251 / 273 | 126 (0) | 251 (0) | 252 (26) | 273 (2) |
| Initial login, ms | 10,000 | 607 / 1,234 / 1,481 / 2,154 | 1,217 (2) | 1,569 (2) | 1,907 (28) | 2,154 (29) |
| Initial home and route lookup, µs | 10,000 | 103 / 169 / 1,056 / 212,083 | 148 (35) | 2,078 (10) | 60,501 (16) | 212,083 (9) |
| Reconnect, ms | 750 | 994 / 1,303 / 1,502 / 1,765 | 1,014 (1) | 1,328 (0) | 1,515 (0) | 1,765 (0) |
| Restored home and route lookup, µs | 750 | 122 / 232 / 725 / 2,969 | 123 (2) | 272 (1) | 1,138 (1) | 2,969 (2) |

Dispatch measures lateness immediately before offering a move. Receipt
time runs from scheduled edit until the client sees acceptance and the
expected cell, inventory and pickup state. Both round up to whole
milliseconds. The 251 ms bucket covers durations above 250 through 251 ms.
Each login duration subtracts the recorded attempt time from the client's
interactive time, excluding the wait for a slot. It includes the separately
timed home and directory lookup, TLS, authentication and spawn checks.
Initial homes were absent. Reconnects read the saved home and its witness.

## Failure and recovery

| UTC | Event |
|---|---|
| 21:50:19.028–21:50:19.029 | Worlds 0, 1 and 2 reported completed live checkpoints with 250 sessions each, then armed the kill barrier. |
| 21:50:19.208 | The test supervisor confirmed exit −9 for its own JVM. The other 37 worlds kept 9,250 clients active. |
| 21:50:19.315 | The supervisor recorded the three save manifests. |
| 21:50:34.344 | The waiting VM received matching SHA-256 manifests, 15.136 s after the confirmed kill. |
| 21:51:19.112 | The replacement finished provisioning fresh credentials for all 750 clients. |
| 21:51:21.262 | All three replacement workers had launched with the restored files, new TLS identities and a different fallback seed. |
| 21:52:23.591–21:52:24.563 | All three worlds reported interactive clients, the last 125.355 s after the kill. |
| 21:52:39.000 | Scheduled aligned play resumed after priming. All three start events arrived at 21:52:39.002. |
| 21:55:19.000 | All 40 worlds reached the common finish. They then verified state, checkpointed and drained to zero sessions. |

The 139.792 s recovery measure ends at the latest scheduled play boundary.
The event timestamps give 139.794 s. Both include handoff, fresh credentials,
startup, reconnects and alignment. Four login threads per world scheduled
attempts in successive 180 ms slots with jitter. Actual first-to-last
attempt spans were 62.181, 62.737 and 61.089 seconds for worlds 0–2.

The verifier matched all 750 names, assigned worlds and seeds. Without
replaying the fixture, each worker and its clients checked all 36 inventory
slots per player, one stone for each of the 24 editors, the corresponding
24 broken cells, the remaining platform markers and zero outstanding drops.
The recovered worlds continued movement without new edits. Survivors kept
editing. During the 16 shared ten-second windows after recovery all 640
samples showed 250 clients, 80 movement and poll cycles per client, at
least 64 advancing peer observations per client and zero relay errors.

## Shared resources and limits

**Storage and admission.** Each runner shared a local account file, game
root and pinned directory among its two or three worlds. Four hash workers
provisioned each account file before launch. Each server loaded its own
read-only copy. Initial provisioning took 18.112–63.331 s per active JVM.
Replacement provisioning took 44.658 s. Initial per-world launch times
were 1.246–2.301 s including fixture creation. Reloads took 2.145 s each
to three decimal places. The 40 original live checkpoint calls had median
11.559 ms, p95 15.837 ms and maximum 20.397 ms on world 27. These calls
occurred at host loss or final verification, outside the counted window.
The three restored checkpoints took 14.939–15.167 ms. The original main
save files totaled 5,654,540 bytes. That excludes sidecars and assignments.

**Network.** Each relay counts successfully written encrypted bytes. Up
means towards the server, down towards clients. Admission totals include
early-client keepalives. Relay lag is excess over the configured 25 ms
delay per direction. Totals sum each world's own interval.

| Phase | Up bytes | Down bytes | Maximum excess, ms (world) |
|---|---:|---:|---:|
| Initial admission | 24,800,049 | 288,473,580 | 221.878 (25) |
| Five-minute steady window | 2,001,216,000 | 7,213,133,449 | 46.466 (15) |
| Standby admission | 2,466,505 | 28,264,411 | 148.952 (2) |

Dividing the steady totals by 300 seconds gives 53.37 Mbit/s upstream
and 192.35 Mbit/s downstream in aggregate across loopback interfaces.
These figures do not represent WAN throughput or provisioned bandwidth.

**CPU and memory.** Five-second Linux process samples covered about 295 s
per active JVM within the steady window. Mean occupied cores per JVM
ranged from 1.327 to 2.159 at three worlds and 0.862 to 1.445 at two.
The sum of the rounded means was 22.765 cores across 15 runners. Peak
observed RSS was 3,409,524 KiB and peak thread count was 3,050. The
replacement JVM peaked at 3,273,296 KiB and 3,047 threads. It averaged
2.211 cores over 155.035 sampled seconds of shared tail play. Process
figures include synthetic clients and relays alongside the servers.

**Scope.** This demonstrates a tested operating point with five-player
interest groups, non-strict movement, filtered subscriptions, headless
clients and simulated 50 ms loopback RTT. The test killed the packed JVM
after a successful persistence barrier. The underlying VM and recoverable
disk survived. The result does not cover disk loss, a mid-write crash,
fencing, one global account service, WAN conditions, rendering, a two-hour
10,000-client soak or a single 10,000-player world. No production limits
changed. The [workload notes](README.md) document failed local three-world
tests and the differences in scheduling and heap size across attempts.

## Other unsuccessful attempts

* [49878789189](https://github.com/jaymsDooku/voxel-one/actions/runs/49878789189)
  stopped on a missing root cgroup limit file. The preflight now checks
  the process limit and reads cgroup files only when present.
* [49882367310](https://github.com/jaymsDooku/voxel-one/actions/runs/49882367310)
  failed during a worker build. The original redirected log was unavailable,
  so the exact cause remains unknown. The suite moved to the mandatory
  planning gate with filtered build diagnostics.
* [49883294263](https://github.com/jaymsDooku/voxel-one/actions/runs/49883294263)
  failed a peer freshness check during alignment. Continuous movement and
  polling replaced the idle wait. The hosted cause remains unconfirmed.
* [49890602036](https://github.com/jaymsDooku/voxel-one/actions/runs/49890602036)
  failed on a Maven artifact transfer. The plan now seeds the dependency
  cache and only transfer failures qualify for bounded retries.

## Replay the archive

Run this Bash block from the checkout root with Python 3.11+, GNU gzip
and GNU coreutils. The archive contains only structured JSONL traces
compressed with `gzip -n -9`, the four original passing results and
checksum lists. It contains no handoff files, credentials or private logs.
The first checksum layer covers the compressed files, trace manifest and
any passing result. The second checks the original decompressed bytes.
The cold trace must fail specifically at the missing supervision events.

```bash
set -euo pipefail
work=$(mktemp -d)
while read -r run mode epoch sha; do
  src="$PWD/deploy/scale/evidence/$run"
  dest="$work/$run"
  mkdir "$dest"
  (cd "$src" && sha256sum -c --quiet SHA256SUMS)
  for archive in "$src"/*.jsonl.gz; do
    gzip -dc "$archive" > "$dest/$(basename "$archive" .gz)"
  done
  (cd "$dest" && sha256sum -c --quiet "$src/TRACES.sha256")
  if python3 deploy/scale/verify.py "$dest" "$mode" "$epoch" "$run" 1 "$sha" \
      > "$dest/result.json" 2> "$dest/verify.err"; then
    test "$mode" != trial
    cmp "$dest/result.json" "$src/result.json"
    echo "$run reproduced"
  else
    test "$mode" = trial
    test ! -e "$src/result.json"
    grep -Fxq 'ValueError: supervision' "$dest/verify.err"
    echo "$run correctly rejected"
  fi
done <<'RUNS'
49879267773 pilot 1797448179000 e2ed530372e380bcb80e7830b03f44e984806f0c
49885795210 step 1797450221000 e1692aec6e86393067a191fedb3a8d9e18e6dc9d
49892243676 trial 1797453448000 a51f1111b16d34f3a3c730b40662448beb195eaf
49904309448 warm-pilot 1797455644000 cf36ec32331878741936403abc008fcfd4769571
49908014457 warm 1797457509000 ad9f9b72a81dabe15a3757c1c296d6fe9c4114ac
RUNS
```
