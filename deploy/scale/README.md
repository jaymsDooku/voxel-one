# NET-19 · Packed Sandbox fleet trial

The [NET-18 soak](../fleet/NET-18.md) verified two hours of concurrent
movement at 8 × 125. Its edit p95 missed 150 ms by one histogram bucket.
The scale experiment uses shorter windows and reports latency separately.
Neither trial changes production capacity.

Run the **Sandbox scale trials** workflow manually on a reviewed revision.
A push on `net/19-fleet-scale` also requires a workflow file change and one
explicit commit tag. Verify each stage before starting the next.

| Stage | Tag | Worlds | Active VMs + reserve | Lead | Steady |
|---|---|---:|---:|---:|---:|
| pilot | `[scale-pilot]` | 2 | 1 + 1 | 420 s | 60 s |
| step | `[scale-step]` | 12 | 6 + 1 | 540 s | 300 s |
| trial | `[scale-trial]` | 40 | 20 + 1 cold | 1920 s | 300 s |

## What runs on each VM

One JVM runs two real Sandbox WorldWorkers with MIXED256,
250 logins each, filtered subscriptions and non-strict movement. It also
runs all clients and TLS relays. Each runner gets fresh synthetic storage.
Four hash workers provision a single account database before server launch.
Each server reads the shared file once. An immutable per-host client
directory lists every local relay, with the same ID, pin and limit as its
corresponding server entry. No cross-VM traffic carries game messages.
Each relay multiplexes one endpoint over 32 loopback source addresses
with 25 ms of scheduled delay in each direction.

Groups of five occupy separate platforms 96 blocks apart. Every client
moves and polls at 8 Hz, staggered across 25 stripes. Each samples a
specific peer's advancing pose. A missing peer after two seconds or a pose
over three seconds old fails the worker. Every ten seconds the gate requires
the full scheduled move/poll count and at least 40% advancing peer samples
for even the least active client. Sessions and relay errors are checked
every second. Eight separate editors break or replace one stone per second
each. Each receipt requires an accepted response and convergence of local
cell, inventory and pickup state within three seconds. Edits stop with an
odd count before the final checkpoint. Every client and server inventory
slot, platform marker and outstanding drop is checked.

The first scheduled steady tick follows at least 30 seconds of moving
warmup. Only dispatches and edit receipts scheduled in the common half-open
steady window enter their histograms, including receipts observed later.
Dispatch delay runs from the scheduled stripe until immediately before the
movement offer. Receipt time runs from the scheduled edit to the first
poll observing the accepted converged state. Ten clients share each stripe, with 5 ms
between stripes. Editors are in stripes 0, 5, 10, 15 and 20.
Their schedules start at 500, 525, 550, 575, 600, 625, 650 and 675 ms
within each second. Each scheduled edit coincides with its client's
movement and poll cycle. Polls are 125 ms apart, so a successful receipt
ordinarily takes at least one such interval, including pickup. This
measures player-visible delay at the synthetic client's cadence.
It does not isolate server ACKs. Whole
millisecond bins round up. The replay pools counts before taking nearest
ranks and identifies the highest per-world quantile separately.

## Local rate selection

A local OpenJDK 21 development run on a four-core quota admitted all 750
clients across three worlds. At 20 Hz per player, it exceeded the
three-second receipt deadline in its first ten-second sample. The run
had four seconds of pose warmup before simultaneous play. Linux process
samples near failure were as follows. CPU time is cumulative and rounded
to seconds. No complete steady interval was recorded.

| Elapsed seconds | CPU seconds | RSS KiB | Threads |
|---:|---:|---:|---:|
| 123 | 471 | 1,583,180 | 3,047 |
| 126 | 479 | 1,598,344 | 3,047 |
| 128 | 488 | 1,605,712 | 3,047 |

At 8 Hz with five stripes of 50, all three packed worlds admitted 250
clients but failed the peer freshness bound in the first sample. The
last process sample showed 512 CPU seconds at 135 elapsed seconds,
2,441,716 KiB RSS and 3,044 threads. A single 8 Hz world completed 30
seconds with 64, 80 and 80 minimum peer advances per ten seconds and
a 28,878 µs live checkpoint. CPU time rose from 181 to 205 seconds
between elapsed seconds 62 and 82 in that isolated run.

The next local test reduced movement and polling to 4 Hz and spread
each tick over more stripes to leave CPU headroom and reduce bursts.
High utilization alone cannot identify the cause of the misses.

At 4 Hz the three-world configuration still failed on peer freshness.
On one repeat client 0 still saw yaw zero on tick 13 despite a peak relay
delay excess below 115 ms. The two-world smoke test then passed with at
least 32 peer advances per client in every 40-cycle sample, 216 receipts
per world and 25,283 and 26,734 µs live persistence calls. A final two-world
test at 8 Hz with 25 stripes passed all three samples. Minimum peer
advances were 64 and 63 per 80 cycles on the two worlds. The live
checkpoints took 113,006 and 30,415 µs. The JVM used 15 CPU seconds in
the eight elapsed seconds from 110 to 118, with 2,038 threads.
We chose this two-world layout at 8 Hz for all hosted stages. The trial
does not establish 20 Hz capacity.

## Loss and recovery

The pilot and step each prove two disposable worlds on an allocated
standby VM for 30 seconds before entering standby. The full trial uses a
cold spare to fit a potential 20-job limit. A separate capacity job proves
the same 500-session load before any active VM starts and then releases
its VM. After all 20 active jobs launch, the workflow requests a
fresh VM after the victim exits. Its queue, checkout and build time all
count against the outage budget. The full trial tests acquisition of new
capacity, without a guarantee of preallocated infrastructure.

Ten seconds after steady play, the two worlds on VM 0 finish a
live persistence barrier, recheck 250 active sessions each and flush their
armed events. Their Python parent sends SIGKILL to just its own child JVM
and checks exit status −9. The VM and disk survive. This models simultaneous
process loss on one host with recoverable storage. It cannot establish
recovery from disk loss, arbitrary mid-write failure or split brain.

Only allowlisted synthetic saves, identity records and player assignments
cross to the standby VM in a one-day same-run artifact. The verifier checks
the per-world SHA-256 manifests. The standby generates new TLS identities
and credentials, opens the recovered saves with a different fallback seed,
skips fixture creation and rejoins the original names. Each world has a
four-thread admission pool, with reconnect starts scheduled in successive
180 ms slots with deterministic jitter. The trace contains actual attempts
and interactive times relative to the world's admission start. Clients
must see the correct seed, inventory and cell before play. Recovered worlds
continue movement without new edits. The last must start within 240 seconds
of the kill for a warm standby or 480 seconds for a cold spare.
Survivors keep moving and editing through the same end time,
310 seconds after steady play for warm standby or 550 seconds for cold.
At least 60 seconds of restored play must
overlap across the whole fleet.

## Measurements and limits

* Login times include the explicit home read and local directory lookup,
  TLS, authentication and spawn verification. The separate microsecond
  timer covers just the home read and lookup. Initial homes are absent.
  Rejoins read both durable assignment records. No global account service
  or 40-way directory is exercised.
* Launch times include TLS identity creation, loading storage and binding.
  Fresh launch also includes fixture provisioning. Checkpoint times cover
  a live synchronous persistence call. Credential provisioning is timed
  once per JVM. These timings include contention on each runner's disk.
* Up and down count encrypted bytes actually written by the relay towards
  server and client respectively. Network samples span real interval
  boundaries, including any scheduling drift. Lag is the maximum excess
  over scheduled relay delay. Admission traffic includes early-client
  keepalives. Neither WAN capacity nor rendered performance is measured.
* Linux process counters sampled every five seconds give peak observed
  RSS and threads, cumulative CPU and average occupied cores between the
  first and last in-window readings. They include clients and relays.
  A successful load establishes a tested operating point, not saturation.

## Replay

Use Python 3.11+ on Linux. Extract only the structured `scale-ATTEMPT-ROLE`
artifacts under a clean directory. The verifier binds each run to the plan
epoch in milliseconds, run ID, attempt and exact Git revision. A partial
rerun with mixed attempts cannot pass. The workflow also requires every
matrix job to succeed. Never export private worker logs or runtime trees.

```sh
python3 -m unittest discover -s deploy/scale
python3 deploy/scale/verify.py "$traces" "$mode" "$epoch" "$run" "$attempt" "$sha"
```

A local reserve smoke test requires a Linux machine with room for over
2,300 native threads, JDK 21, Maven and roughly 16 GiB RAM. From the
repository root, run the following without concurrent builds. It uses
a fresh temporary directory and cannot produce a hosted passing result.

```sh
ulimit -n 16384
mvn -B -ntp -pl distribution -am -Dtest=WorldDirectoryTest,MixedReceiptTest,TrialRelayTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
python3 deploy/scale/local.py
```
