# NET-20 single-world diagnostic

On a disposable four-core Linux host with JDK 21, Maven, Python 3, 16 GiB RAM and
at least 4,400 available tasks, run from the repository root.

```sh
ulimit -n 16384
python3 -B -m unittest discover -s deploy/ceiling
mvn -pl distribution -am -Dtest=CeilingTest,SpatialIndexTest,MixedReceiptTest,TrialRelayTest -Dsurefire.failIfNoSpecifiedTests=false test
python3 -B deploy/ceiling/run.py 256 20 /tmp/ceiling.json 15
```

The public workflow runs that pilot or, in trial mode, two fresh JVMs per
combination of 256, 512 and 1,000 players at 8 and 20 Hz for 60 scored
seconds each. Each job uses one persistent Sandbox world, seed 42, four
players per group 96 blocks apart, in-memory account registration with real
hashes, pinned TLS and 25 ms delay each way. Four concurrent admissions
cycle across 128 loopback source addresses. The 512/1,000 wire profiles need
explicit matching opt-ins, a literal loopback bind and filtered subscriptions.
All jobs use the optional eight-chunk column index with one world owner.
Neither CLI limits nor default profile negotiation enable the trials.

The generator, actual desktop network clients, relay, storage and server share
the JVM, CPU and GC. The comparison isolates cadence, not machines. There is
no GPU rendering or WAN. CPU saturation therefore cannot alone establish a
simulation ceiling. This short diagnostic cannot certify capacity.

## Reading the artifact

* The ready event reports interactive join times from each worker's start
  through local chunk availability, plus an empty-server fixture checkpoint.
  Warmup seconds −12 to −1 precede scored seconds starting at zero.
* Each second records monotonic elapsed and process CPU nanoseconds, GC ms,
  heap bytes, threads, MOVE input and output counts, encrypted relay bytes
  and maximum additional relay delay in microseconds. Histograms in ms
  use upper edges. Dispatch measures generator lateness. Age measures time
  from a neighboring client's actual offer to observation of its latest
  wire sequence at poll. Render maps the actual interpolated yaw cursor
  back to source offer timestamps. Both include sampling at the input rate.
  Updates counts advancing observations per receiver, at most one per poll.
* Window columns are elapsed ns, owner CPU ns, busy wall ns, max stripe
  lateness ns, skipped stripes, command depth, oldest serviced request ns,
  refresh ns, probes, ranks, pickup ns, collision ns and planning ns.
  Four executed 12.5 ms stripes can exceed 50 ms. Windows are grouped by
  completion. Nested timings overlap. Queue/write ns are maxima across frames.
  The explicit checkpoint starts halfway through play, in addition to any
  automatic saves. Capture and writer work are reported separately on completion.
* Eight builders each alternate break/place once per second, ending after
  11 or 55 actions. ackNs measures actual dispatch to first poll of the
  accepted reply. The final edits histogram measures scheduled due time
  through visible cell, inventory and pickup convergence. The oracle checks
  every client's observed cell and inventory against server truth.
* Profile counts group JFR execution samples by thread role and first
  application frame. Sampling starts at 10 ms intervals, filtered to scored
  play on completion. Failures retain samples from the current phase.
  Counts are qualitative, not CPU shares. Only numeric traces and aggregated
  application symbols leave the private directory.
* The first breach is grouped by admission or scored second, retaining ties.
  Limits are 5 s join p95, 70% process CPU, 35 ms owner busy p99, 200 ms
  playback age p95, cumulative edit p95/p99 of 150/300 ms, 90% of scheduled
  MOVE input per second and no three consecutive seconds of neighbor silence.
  Early percentiles are noisy. Compare full-run totals and repeated windows.
  A complete run can be **breached** with intact state. Incomplete or
  inconsistent evidence fails verification. Guard stops and invalid runs
  never qualify. Terminal reason codes 1–10 mean receipt deadline,
  convergence deadline, missing wire neighbor, missing playback, offer failure,
  disconnect, session count, relay error, unfinished edit and storage failure.
  Zero means no classified assertion.

After downloading a run, use
`python3 -B deploy/ceiling/summarize.py RUN_DIRECTORY FULL_GIT_SHA` to recheck
the individual artifacts and print one summary per completed job. It accepts
nested `ceiling.json` or flat `ceiling-*.json` files. Window and join arrays
show p50, p95 and p99 milliseconds. Save overlap groups entire seconds with
capture or writer completions and cannot by itself establish causality.
