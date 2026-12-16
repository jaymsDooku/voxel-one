# NET-18 Sandbox fleet drill

[Hosted NET-18 report, original traces and verification commands](NET-18.md)

This opt-in workload uses eight independent headless Sandbox worlds and one standby.
The production directory, world owner, save path, account hashing, pinned TLS and
filtered mixed128 transport run on each worker with a directory limit of 125.
Movement uses the existing mixed workload's non-strict profile. Each JVM hosts the
worker, clients and a 25 ms per direction loopback relay. The eight disjoint
account namespaces and storage roots need no shared filesystem. This measures
planned replacement of a stopped host. It does not exercise unplanned failure,
cross-host fencing, a shared account service, public Internet latency, physical
host isolation, rendering or a production cap change.

## Reproduce

Use Linux with four CPUs, Java 21, Python 3.11+ and Maven from the checkout root.

```sh
ulimit -n 16384
python3 -m unittest discover -s deploy/fleet
mvn -B -ntp -pl distribution -am -Dtest=WorldDirectoryTest,MixedReceiptTest,TrialRelayTest -Dsurefire.failIfNoSpecifiedTests=false test
python3 deploy/fleet/local.py
```

The local check runs 125 clients for ten seconds on each side of a transfer between
temporary directories. It cannot establish fleet overlap or independent runner capacity.
Leave the compiled classes in place during both worker lifetimes.

Run **Sandbox fleet trials** on a public repository with standard GitHub-hosted
Linux runners. Dispatch `smoke` for one active plus standby with 30 steady seconds,
or `trial` for eight plus standby with two hours steady. Before the workflow is on
the default branch, push a change to the workflow file on `net/18-fleet` with
`[fleet-smoke]` or `[fleet-trial]` in the head commit. Other file changes alone
cannot start a trial. Rerun all jobs together. The verifier requires the complete
set from the same attempt and revision.

## Timeline and evidence

The planner sets UTC T five minutes ahead for smoke and twenty minutes ahead for
trial. All active worlds must have begun measured movement by T minus 15 seconds
for smoke or T minus 605 seconds for trial. The verifier checks both UTC and
monotonic duration, requires clock differences to stay within 1.5 seconds of
their initial offset, and retains five seconds of padding at both ends. This assumes
synchronized hosted UTC clocks. A late runner invalidates the result.

* Each client polls and offers a pose at 20 Hz. Every ten seconds each client must
  complete 200 cycles and see at least 100 advancing samples of its assigned
  neighbor. The worker checks maximum remote staleness of 60 ticks after startup,
  server counts every second, relay errors, and generator lag up to one second.
  No client is replaced during play.
* Eight groups of up to 16 have one editor each. The owner publishes the fixture and
  persists it before the first login. Each editor alternates break and place once
  per second with a three-second convergence deadline. The final odd count leaves
  eight air cells, one stone per editor, no other inventory and no drops. The last
  seconds allow receipts to settle. Receipt latency includes pickup. Histogram
  percentiles are cumulative upper bucket edges in milliseconds.
* The standby demonstrates capacity on throwaway world 8 before T and stays
  allocated while the active workers play. After the padded interval, worlds
  drain 180 seconds apart at complete ten-second boundaries. World 0 closes and
  exports only the stopped save, city sidecar, optional history, checkpoint,
  identity pair and 125 assignment pairs. The standby receives a same-run,
  attempt-specific artifact and reconstructs credentials and TLS locally.
  The verifier compares SHA-256 digests of sorted file hashes. The remaining
  worlds restart from their own roots. Each restart uses a different fallback
  seed, fresh TLS identity and new synthetic credentials. The fixture is never
  reapplied. Each client checks its restored seed, name, cell and inventory.
  The server checks the same cells and all 36 slots per player.
* Recovery runs from the pre-disconnect drain marker until all 125 clients are
  interactive and verified, including save, transfer, boot, hashing and reconnects.
  One randomized attempt per 175 ms slot is scheduled through a four-thread pool.
  Actual attempts must span at least 20 seconds and 19 distinct one-second buckets
  with at most 12 starts in any second. All worlds play through a common end
  after the last slot. Observed outages must fit 180 seconds each and remain
  disjoint with at least three seconds of separation.

Worker artifacts retain only structured measurements for seven days. The synthetic
handoff expires after one day. The result expires after fourteen days. Download
the `fleet-ATTEMPT-*` artifacts to one tree and rerun the verifier using the
planner's UTC milliseconds, Actions run ID, attempt and tested SHA.

```sh
python3 deploy/fleet/verify.py traces trial "$EPOCH_MS" "$RUN_ID" "$ATTEMPT" "$SHA"
```

Only a successful verification of a complete trial supports 1,000 concurrent
players and 2,000 steady active player-hours. The compute price uses
[standard public GitHub-hosted runner pricing](https://docs.github.com/en/billing/concepts/product-billing/github-actions).
At USD 0 per standard public runner minute the compute charge per steady player-hour
is USD 0. The result also gives elapsed runner minutes rounded to two
decimal places for display, from the first worker step through its final trace event,
including setup, warmup, standby and recovery. This excludes orchestration,
post-job cleanup and final trace upload. For a uniform hypothetical hourly price R,
multiply the sum of measured minutes by R and divide by 60 and the steady
player-hours. Costs for persistent storage, external bandwidth and production
hosting require separate measurements.
