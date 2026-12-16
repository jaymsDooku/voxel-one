# NET-16 boundary market

[Read the six hosted results and earlier saturation history](RESULTS.md). The short Sandbox trials miss responsiveness and headroom targets at 256. The 32-player default and wire formats are unchanged. On mixed profiles, both render paths sort the received roster by squared distance then by ID. Desktop samples each remote once and reuses full poses for labels. The nearest 24 retain full models. The next 40 use two boxes on desktop and one on iOS, without labels or equipment. Additional actors can still block placements and win pickups. Before a reliable pose from an actor missing from a receiver's roster can trigger a full re-sort, the server counts actors that would rank ahead. A sender beyond 16 blocks can be excluded once at least 64 others precede it and at least 40 of those are beyond 16. A randomized test checks ties, small views and near overflow against complete ranking. A single ordered encoder job per refresh retains the full sum of packet charges. Server delivery retains all actors within 16 blocks and at least the nearest 24 eligible actors at full cadence, plus up to 40 more on staggered one-in-four ticks. A simple avatar may therefore receive full-rate updates.

## Verify the bundled evidence

Run from this checkout's repository root. Each matrix must contain one clean revision, the same settings and all three populations.

```sh
(cd deploy/plaza/evidence && sha256sum -c SHA256SUMS)
python3 deploy/plaza/verify.py deploy/plaza/evidence/paced1-*.jsonl
python3 deploy/plaza/verify.py deploy/plaza/evidence/stress-*.jsonl
```

## Repeat locally

For the hosted procedure use [the workflow at the measured revision](https://github.com/jaymsDooku/voxel-one/blob/9ffb562f18fd5b1fbe3ff20d2a9e2e836f81ec88/.github/workflows/plaza-trials.yml) and its [container script](ci.sh) with `EXTENDED=false`. The following Bash commands reproduce the workload outside Docker using a fresh worktree and output directory. Use Linux with cgroup v2, Java 21 targeting 17, Maven, Python 3, Xvfb, Mesa GLX and xauth. The hosted container allows 4,096 tasks and 16,384 open files. The generator, gateway and server share a host, with independent 3 GiB heap ceilings.

```bash
set -euo pipefail
out=$(mktemp -d)
git worktree add --detach "$out/source" 9ffb562f18fd5b1fbe3ff20d2a9e2e836f81ec88
cd "$out/source"
mvn -pl distribution -am \
    -Dtest='DetailTrialTest,CrowdViewTest,PlazaFailureTest,TrialRelayTest,ChunkStreamTest,WorldOwnerTest,DurableStoreTest,SpatialIndexTest,Mixed*Test,MobileGatewayTest' \
    -Dsurefire.failIfNoSpecifiedTests=false clean test
export LIBGL_ALWAYS_SOFTWARE=1 LP_NUM_THREADS=2
for mode in paced1 stress; do
    flags=()
    if [[ $mode == stress ]]; then flags+=(--stress); fi
    for n in 256 128 64; do
        xvfb-run -a -s '-screen 0 1280x800x24 +extension GLX' \
            python3 deploy/plaza/run.py "$out/$mode-$n.jsonl" "$n" \
            --warm 20 --seconds 60 --desktop-hz 20 "${flags[@]}"
    done
    python3 deploy/plaza/verify.py "$out/$mode"-*.jsonl
done
```

The opt-in Plaza trials workflow runs the paced and stress matrices on a single isolated Ubuntu container, with 20 seconds of warm-up and 60 measured seconds per case. A manual extended run replaces the paced matrix with three 600-second warm-ups and 300-second measurements at each population. The stress comparison stays short. A feature branch push requires the designated workflow path and an explicit trial tag. Only synthetic traces and a short MP4 are retained.

The runner takes its classpath from the DetailTrialTest Surefire report. Rebuild after source changes. Substitute `--warm 600 --seconds 300` for a longer sample. Even measurement durations from 8 through 300 seconds and warm-ups of 4 through 600 seconds are supported. To record a separate five-second camera orbit with the F10 recorder, set `PLAZA_CAPTURE` to an empty absolute directory for one run. Capture starts after measurements.

## Scenario and accounting

* Seed 42, synthetic accounts, current terrain and one authority across the chunk seam at x and z 96. A 101 × 101 stone floor supports complete phone views around the 64 × 64 market. The paced workload starts builders across 20 ticks and places the floor at y=79, immediately below the edited chunks. Add `--stress` for the original eight-tick burst at y=84 with 256 floor cells in each interior edit chunk. Full chunk replacement can therefore be more expensive during bursts. This comparison changes both burst density and chunk payload. It cannot isolate their individual effects. Each group of four shares one stall, filling the central sixteen stalls before the outer rows. All populations use mixed256. Admission proceeds four at a time. Every desktop polls and sends at 20 Hz. About 20% use HTTP at 10 moves/s and one state read per 1.5 s, except a separate 2 Hz probe, through the existing gateway heartbeat of at most four changed poses/s. The loopback relay delays pinned TLS traffic by 25 ms in each direction. The phone-to-gateway leg has no extra delay.
* The two desktop contestants stand one block either side of a stone. The smaller server ID wins the ordinary deterministic pickup scan. That player breaks and replaces one block every two seconds, with an extra rejected placement into the other contestant between those actions. The generator requires completed decisions, matching cell and inventory, no second gain, no residual drops and final authoritative inventories and cells. Unconfirmed dependencies count as failures at 600 ms for a break, 400 ms for a collision rejection and 1 s for a placement. Each delayed action retains its original due time and waits for its predecessor. The window report separates scheduled but unsent actions, pending decisions and local cell and inventory discrepancies. The 15 s drain deadline produces a failure row when exceeded. A diagnostic settlement continues to a hard limit of 90 s and cannot erase that failure. The window includes all generators finishing, even if one overran. Late recovery is excluded from the timing window but counted in end-to-end receipts. A final untimed read drains each phone. Incomplete actions, wrong outcomes or unresolved inventories abort the run. Receipt timing includes inventory and cell confirmation. The observer has a separate thread so buffer swaps cannot hold up the remaining desktop generators. At 128 and 256 a separate untimed fixture overlaps 64 observers, confirms the blocker is in the builder's roster but outside both display tiers, then requires rejection with the item retained and verifies restoration. The 64-player roster cannot exceed the display cap.
* `busyNs` includes commands and all callbacks in an owner window of four scheduled stripes (nominally 50 ms). `skips` records missed stripes. `ranked` counts actual directed distance evaluations in refresh. `probed` and `probeNs` cover the separate reliable inclusion check. `queueAgeNs` is the maximum command age observed in each owner window. `rankNs` includes sorting and is part of `refreshNs`. The pickup and collision counters count exact candidates tested up to early exit. Timers cover transfer and edit occupancy respectively, excluding pickup index construction. Timings overlap. The measurement includes owner windows completed between the start and stop commands, so partial boundary windows and generator overruns can affect totals.
* One central desktop observer, one central HTTP probe and another central HTTP client retaining snapshots between 1.5 s polls measure presentation. The held client samples its last available response at each 10 Hz move before any scheduled refresh. Successful probe observations are scored immediately after decode. Both are synthetic, with no UIKit work, retries or application backoff. The gateway may refuse reads. HTTP 409 Terrain unavailable, 503 Snapshot busy and 429 Terrain busy count as misses and retain the previous view. Other unexpected responses fail the trial. Counts mean submitted actors before frustum or depth rejection, or returned HTTP actors. `absent` counts all other participants outside that presentation. `shortfall` measures unfilled slots up to the cap. `hiddenNear` counts received actors within 16 blocks beyond the display cap. `Changes` counts advances of the decoded sequence across observations including the first, divided by the tier's summed actor observations and multiplied by 20 (desktop), 10 (held HTTP) or the successful probe rate for approximate observed Hz. These are limited by sampling frequency. They are not packet rates.
* The x coordinate encodes the movement ordinal as a unique binary fraction with at most 17 fractional bits over the supported durations. Float interpolation can round by about one ordinal. Age uses actual pre-send timestamps on the generator clock, interpolated between adjacent scheduled ordinals, including the phone's odd ordinals. It ends at GL completion, successful HTTP decode or the held-view sample. Histograms round up to whole milliseconds. `over500ms` counts old observations across both tiers. `unmatched` tracks samples that cannot be timed. `stateMs` measures HTTP request through JSON decode and cached-state application for successful reads on all phones.
* Desktop draws the actual crowd path at 480 × 360 on llvmpipe, with no terrain, labels, UI, lighting or world uploads. `drawNs` includes interpolation, selection, model rendering, swap and glFinish. `intervalNs` is paced by the 20 Hz generator and includes its other work. Nonblank pixels are checked during warm-up, GL errors on every frame. Neither measurement establishes 60 FPS gameplay. HTTP does not measure iOS graphics. The optional Swift field and simplified SceneKit path were inspected in source only.

## Scope

This single-host pilot omits City, strict movement, multiple owners, 1,000 and 10,000 ground items, impaired networks, separate load hardware, reference-device frame times, and the full repeated roadmap protocol. The short motions do not represent traversal. The verifier checks fixture accounting and sample coverage. It does not approve latency, CPU, network or capacity targets.
