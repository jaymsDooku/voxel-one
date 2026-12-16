# NET-15 · Server movement validation

## Running a local trial

From a disposable working directory with the packaged server, use

```sh
java -jar voxel-one-1.0-SNAPSHOT-server.jar --bind 127.0.0.1 --game sandbox --strict-movement
```

Use a separate City world with `--game city` for riding. Run matching desktop or gateway
code. Strict mobile actions require the updated phone code with a captured pose and
sequence. Restart without `--strict-movement` to restore the legacy path. This is
an opt-in trial. Servers started without the flag continue trusting client positions.

The default capacity is still 32. Protocol 30, session profile numbers, pose fields,
world saves and bridge journals are unchanged. Strict servers refuse unflagged login
before attempting registration or authentication. Updated clients reconnect once
on that specific refusal and set the high bit of the login action. The normal bridge
or road-repair welcome gains ` [movement-v1]` and a separate long generation follows.
A client cannot select legacy movement on a strict server.

## Wire and simulation

* Tag 38 precedes each MOVE, edit, craft, drop, swap, model, city command or bridge
  load. It carries generation, command and sample as longs, the predicted horse ID,
  and an optional interaction pose for city and bridge requests. Ordinary payloads
  and action results follow their existing formats. Stream acknowledgements,
  subscriptions, repairs and history queries retain their own ordering.
* The world owner checks monotonically increasing commands after deferrals. A fresh
  sample uses its command ID. An interaction can reference an exact accepted pose
  from the last 64 samples within two seconds. It uses that origin for reach or
  drops. Occupancy, interest, health and current movement stay in the present.
  A new embedded pose goes through movement and fall damage before the action.
* Tag 39 is a reliable private reply with generation, command, pose, horse ID and
  reason. Flight is encoded in the pose. Mount and dismount use server horse state.
  Both the click pose and current player must be within five blocks to mount.
  A dismount removes the seat offset from the fall origin and preserves damage.
  A fatal landing rotates the generation, releases the horse, keeps inventory and
  cancels the action. Reconnect creates another generation. The long bridge body
  ID and persistent account receipt sequence have their own lifetimes.
* The server charges elapsed time up to 500 ms, starting with 150 ms of credit.
  Sprint limits are 8 m/s on foot, 12 mounted and 14 in flight. The flight limit
  applies to the full three-dimensional path. The accepted jump and fall envelope
  includes desktop physics (8 m/s jump, 24 m/s² gravity, 30 m/s terminal speed)
  and phone physics (7.2 m/s, 20 m/s², 20 m/s). A corrected player must make
  downward progress to resume falling from rest. This preserves the original
  fall distance and grants no new jump. Sweeps use enclosing boxes over segments
  no longer than 1/16 block per axis and query authoritative solid geometry.
  Steps require headroom. Leaving a ledge can follow the clients' horizontal
  movement followed by descent, with the full body swept on both legs.
* Hold a client capture token with a delayed edit. A pose supplied to
  `captureNow` is a fresh prediction. A saved capture referencing a past sample
  stays bound to its generation and sample after eviction. On mobile, an action
  sequence is consumed independently of intervening state or move requests.
  The gateway never retries an uncertain action.

## Verification

Test revision `76d4e592f182ecf51c85115764e142eb2221947b` includes the review
fixes on the branch based on `2c32bab7`. Run from the repository root on Linux
with JDK 21 targeting Java 17, Maven 3.9.11 and software GL.

```sh
LIBGL_ALWAYS_SOFTWARE=1 xvfb-run -a -s '-screen 0 1280x800x24 +extension GLX' \
  mvn -pl distribution -am -Dtest='MovementAuthorityTest,NetworkMovementTest,PlayerTest,MultiplayerTest,RecipeMultiplayerTest,NetworkBridgeTest,BridgeJournalTest,BridgePresentationTest,BridgeWireBenchmark,BridgeJournalBenchmark,ChunkStreamTest,CityStreamTest,MixedGatewayTest,SubscriptionTest,WorldOwnerTest,OutboxTest,MobileGatewayTest#loginWorldEditsReachAndLogoutUseExistingAuthoritativeServer' \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

All 99 tests passed with zero failures, errors or skips. Maven reported 9 player
tests and 90 distribution tests, including 7 movement authority and 8 strict
network tests. The complete reactor took 2 minutes 37 seconds.

Review regressions cover walking down a one-block ledge at 5 m/s with 50 ms
samples, with separate wall and headroom checks. The 4 Hz fall fixture integrates
ten 25 ms phone frames per sample through an 80-block drop, both continuously
and after a correction and rejected hover. Two City TLS cases check a delayed
ride after flying six blocks above the original click and a ten-block fall
interrupted by dismount. The latter lands with 13 health out of 20.

A prior run found that the thin-wall fixture specified a full stone ID with a
sixteenth-block depth. The client correctly refused the malformed edit. The test
revision uses the encoded piece ID. The focused test then passed with a valid
leaf, a custom octree voxel and a bare unsequenced SWAP. The earlier development
run also passed the full 13-test MobileGatewayTest suite, including slow receipts
and stalled readers. The command above selects its login and edit case.

The TLS relay delays ciphertext by 75 ms in each direction in the walk, flight,
fatal landing, riding and gateway scenarios. The walk test sends at 20 Hz then
4 Hz. It checks the two edited cells directly and observes current position on
a second connection. Other checks cover a stale drop carrying a new inventory
request ID, a duplicate HTTP action, an old-life queued swap, corresponding
corrections, reconnect, thin and custom voxels, water, mount identity, delayed
and evicted samples, gravity, bursts, headroom and high-bit bridge sequences.

### Windows CI relay regression

Windows run `49787275923` ended the riding login early because the test relay
aborted on a short nonblocking write. Test-only revision
`c13d2d995711bb14da816c59f130e96858714ccf` retains each unfinished buffer at
the head of its direction's queue. The 75 ms deadline on each leg is unchanged.
Each direction permits 128 buffers of 16 KiB and fails if a buffer remains
overdue for two seconds. EOF follows the last byte in that direction, leaving
the reverse direction open to drain. The 25 ms load trials retain their
original fail-fast behaviour. No game request is retried.

Run the targeted checks with the same Linux environment as above.

```sh
LIBGL_ALWAYS_SOFTWARE=1 xvfb-run -a -s '-screen 0 1280x800x24 +extension GLX' \
  mvn -pl distribution -am -Dtest='TrialRelayTest,NetworkMovementTest,MovementAuthorityTest,DetailTrialTest,SustainedTrialTest' \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

All 25 checks passed on Linux, including the City riding login. The three relay
checks force short and zero writes at equal deadlines, verify queue overflow and
stall failures, and transfer 100,003 bytes in each direction across a half-close.
A second run of the riding login and three relay checks also passed on Linux.
Windows verification requires a CI rerun.

## Limits

The tests use synthetic accounts, loopback TLS and HTTP, and scripted poses.
They do not measure production capacity, a real WAN, rendered input latency,
or iPhone behaviour. No Swift build, simulator, device or deployment was used.
The geometric sweep is conservative at corners. The server verifies plausible
sampled motion within a timing allowance. It does not reconstruct exact key
presses, distinguish walking from sprinting, or simulate an idle disconnected
client. Flight remains available online. The strict network fixtures use the
standard profile. The existing stream, mixed and multi-profile bridge suites
exercise compatibility with the flag off.
