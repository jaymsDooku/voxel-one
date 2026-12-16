# NET-20 · One Sandbox world on four shared CPUs

**Keep one owner and continue with [NET-22](https://github.com/jaymsDooku/voxel-one/issues/242).**
At the normal 20 Hz offer rate, 256 was the largest tested tier within
every diagnostic budget in both repetitions. **512 was the first breach.**
Both repetitions missed the process CPU, playback age and edit p95 limits
in scored second zero. Both completed the minute. At 1,000 both stopped
on the three-second edit deadline, so the full workflow failed.

The owner used only 0.27 and 0.35 of a core during the two failed warmups,
while all four CPUs were nearly occupied. A separate simulation worker
would leave much of the measured transport and client work in place.
Before [NET-21](https://github.com/jaymsDooku/voxel-one/issues/241), repeat
with clients and relay on separate resources, vary fan-out at a fixed 20 Hz
and profile the server alone. Require reproducible owner CPU exhaustion,
memory pressure or an isolation need before distributing ownership.
No live capacity change follows from these measurements.

## Measurements

GitHub Actions on 16 December 2026, attempt 1, public ubuntu-latest,
JDK 21, 6 GiB maximum Java heap. Each job ran one new persistent Sandbox
world in a single JVM with the desktop network clients and ciphertext
relay, four logical CPUs total. Groups of four stood 96 blocks apart on
the same map. Clients offered movement and polled at the indicated rate
over pinned TLS with 25 ms added each way. See the [method](README.md)
for workload, budgets and measurement definitions.

* [Pilot 49920757135](https://github.com/jaymsDooku/voxel-one/actions/runs/49920757135)
  at [37fe6120](https://github.com/jaymsDooku/voxel-one/commit/37fe61203c2ccdce906f798b7ce331b88d72db4b)
  received 76,800 moves at 256 × 20 Hz over 15 seconds, verified 88 edits
  and skipped zero stripes. [Pilot data](evidence/49920757135/)
* [Trial 49921341306](https://github.com/jaymsDooku/voxel-one/actions/runs/49921341306)
  at [45514f04](https://github.com/jaymsDooku/voxel-one/commit/45514f04e4a5b4851a13303e6b470e6f054b4f67)
  attempted 12 independent jobs. Each used a 12-second warmup and 60
  scheduled scoring seconds. Ten completed, each with all 440 edits,
  inventory and cell checks, checkpoint and drain. [Trial data](evidence/49921341306/)

Each pair below is repetition 1 / 2. Owner busy p99 measures elapsed
work over four executed stripes. The core counts measure CPU time per
elapsed second. The playback column is the median of per-second p95s.
Latency units are milliseconds. MOVE counts are actual server receipts
over the scored interval, including traffic around interval boundaries.

| Sessions | Hz | MOVE received | JVM cores | Owner cores | Busy p99 | Playback | Edit p95 | Skipped stripes |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 256 | 20 | 307200 / 307200 | 1.18 / 0.83 | .10 / .07 | 7.23 / 5.11 | 186 / 187 | 100 / 100 | 0 / 0 |
| 512 | 20 | 614381 / 614400 | 1.99 / 1.92 | .16 / .15 | 17.29 / 20.06 | 189 / 189 | 100 / 100 | 0 / 1 |
| 1000 | 20 | Both stopped | — | — | — | — | — | — |
| 256 | 8 | 122880 / 122880 | .50 / .42 | .03 / .03 | 3.36 / 2.13 | 334 / 332 | 125 / 125 | 0 / 0 |
| 512 | 8 | 245760 / 245760 | 1.66 / 1.26 | .13 / .09 | 13.12 / 7.73 | 336 / 335 | 125 / 125 | 0 / 0 |
| 1000 | 8 | 479993 / 479769 | 2.65 / 2.65 | .23 / .23 | 34.34 / 35.41 | 405 / 405 | 250 / 250 | 9 / 7 |

### First breach and attribution

**512 at 20 Hz.** In the first scored second the JVM used 3.10 / 3.14
cores against a 2.8-core budget. Playback p95 was 260 / 272 ms against
200 ms. The first eight edit acknowledgements gave a nearest-rank p95
of 200 / 198 ms against 150 ms. All three are tied at one-second
resolution. The maximum extra relay delay that second was 51 / 59 ms.
There was no checkpoint completion that second. CPU breached only that
second. Playback exceeded its budget in 4 / 7 seconds. Cumulative edit
p95 exceeded its limit at 7 / 14 checks before falling to 100 ms overall.
Full-run owner CPU p99 was 10.40 / 11.21 ms per window. The process
averaged 1.95 / 1.88 cores in the last 30 seconds. This looks like
transient host and delivery pressure. It does not establish a sustained
512-player simulation limit.

**1,000 at 20 Hz.** Both jobs admitted all clients. Both failed while
checking a pending receipt against its scheduled deadline. That deadline
includes dispatch and polling delay as well as waiting for server and
inventory convergence. No final integrity claim is possible.

* The first warmup second already showed 3.61 / 3.55 cores, owner busy
  p99 of 53.55 / 59.20 ms and 15,416 / 17,962 MOVE receipts against
  the 18,000 floor. Warmup includes pipeline fill. During warmup the JVM
  averaged 3.85 / 3.78 cores, owner CPU p99 was 24.53 / 26.05 ms,
  and owner busy p99 was 98.82 / 63.37 ms. The owner skipped 27 / 9
  stripes. Command age p99 reached 226.83 / 130.87 ms. GC accounted
  for 417 / 182 ms over the warmup.
* Repetition 1 reached 1,654 ms generator lateness p95 and 219 ms extra
  relay delay in the last warmup second. It stopped before completing
  any scored second. Repetition 2 completed eight scored seconds. In
  second zero CPU, owner busy, playback age, both edit percentiles and
  MOVE receipt rate all missed together. Playback p95 was 748 ms,
  13,223 moves arrived, and the relay added up to 169 ms. Over the
  eight seconds the JVM used 3.88 cores, the owner 0.33. Busy p99
  was 61.37 ms versus 28.12 ms of owner CPU p99.
* Both terminal snapshots showed 1,000 active sessions, no rejection
  counter increments and 233,332 / 433,537 MOVE receipts since startup,
  including admission and warmup. Peak sampled tasks were 4,033 and
  file descriptors 4,168 in each run. Neither resource guard fired.
  These are invalid trials with diagnostic evidence of host saturation.
  Generator lag, relay delays and real command queuing coexist. The
  shared JVM cannot assign an independent network or server limit.

**8 Hz control.** Every repetition first exceeded playback age in second
zero, including 256. At 512 the first repeat also exceeded owner busy.
At 1,000 both also exceeded process CPU, owner busy and both edit
percentiles. The 1,000-client control delivered a minimum of 332 / 348
advancing neighbor observations per receiver and verified all edits.
The lower offer rate also changes observation cadence. A client polls
only every 125 ms instead of every 50 ms. Even on schedule an edit
reply may wait almost another poll interval. Repeated arrival gaps of
at least 125 ms can switch adaptive playback from 85 to 240 ms behind.
At 256, median per-second wire-age p95 was 149 ms at 8 Hz while playback
exceeded 330 ms. The control exposes a client-side delay even under low
load. The desktop clients sampled poses without graphics, so FPS remains untested.

**Profiles and storage.** The 512 × 20 Hz JFR summaries include 26 / 31
samples in Outbox.offer. At 1,000 × 20 Hz the first partial profile
contains only 28 samples, 18 on client threads. The second includes
Outbox.offer (7), SpatialIndex grid lookup (6) and the relay loop (6).
At 1,000 × 8 Hz the relay loop appears 36 / 47 times. Execution sampling
misses blocked and native work. Counts highlight candidate sites without measuring CPU
shares. The 512 × 20 Hz explicit checkpoints took 15.3 ms each. Owner
busy p99 in seconds containing save work was 12.43 / 13.15 ms versus
17.81 / 20.94 ms otherwise. At 1,000 × 8 Hz the equivalent pairs were
30.63 / 24.90 versus 34.34 / 35.41 ms. The failed runs had writer
completions in warmup second −4 and scored second 5 respectively, after
the initial pressure. The traces do not implicate storage as the first
bottleneck. Whole-second overlap is a coarse comparison.

## Boundary and replay

The opt-in spatial index groups 8 × 8 chunk columns with floor division.
A single owner updates membership and queries adjacent cells across the
seam. Exhaustive comparisons cover negative coordinates, movement,
pickup candidates and occupancy. A separate two-client TLS test crosses
the seam both ways repeatedly, contests one pickup, rejects an overlapping
placement and checks both clients and server after rebuilding. The spread
trial does not measure a dense crowd, disconnected transfers or recovery.
These short diagnostics do not certify a launch limit.

From the repository root run the following commands.

```sh
python3 -B -m unittest discover -s deploy/ceiling
python3 -B deploy/ceiling/replay.py
```

Replay checks the compressed trace digests, run matrices and measured
revisions. It reruns normal verification on all completed traces. For the
two stopped jobs it requires the normal verifier to reject them and
separately checks the receipt assertion, activity, failure snapshot and
partial profiles. Their status remains invalid. No raw recording, runtime
logs, account data, private keys or saves are included.
