# Sandbox subscriptions (NET-08)

All server profiles default to `--subscriptions off`. The two opt-in modes
require Sandbox and `--session-limit 64` (STAGING). For a local trial, run the
packaged server from a disposable working directory with the following options.

```sh
java -jar voxel-one-1.0-SNAPSHOT-server.jar --bind 127.0.0.1 --game sandbox --session-limit 64 --subscriptions shadow
```

Shadow computes the links while sending the global stream. Inspect the aggregate
traffic counters at shutdown. For local filtering, restart with
`--subscriptions filter`. To restore global delivery, restart without that flag.
No client flags or protocol changes are required. No production rollout was tested.

Players and ground items enter at 32 blocks and remain through 40, measured
in 3D from the player's feet. A 16-block player minimum covers two actors
editing the same block, including their reach and the block diagonal. Pickup
partners within two blocks of the center 0.7 above the feet are also required.
These minimums fit inside the trial radius. The small-radius test exercises
both overrides and their release. Sandbox bridge bodies retain their own
subscription path. The span limit of 15 blocks and six-block aim reach fit
inside the trial radius. City riders and BRICKS are outside this experiment.

Only player JOIN, MOVE, LEAVE and item DROP delivery and their snapshot
equivalents are filtered. Removal uses LEAVE or a zero-count DROP. Model
definitions, world edits and city state retain global delivery. Private
inventory, command replies and self corrections retain their existing routes.
The server commits links under the world lock. Each connection has one ordered
writer. A queued LEAVE evicts a pending pose for that ID, and any already
drained pose finishes before LEAVE. Reentry always sends a fresh JOIN.

## Reproduction

From the repository root, using JDK 21 targeting Java 17, first run the
seeded shadow check. Verify zero missing and extra recipients before running
the loopback filter fixtures.

```sh
mvn -pl distribution -am -Dtest='SubscriptionTest#shadow' -Dsurefire.failIfNoSpecifiedTests=false test
mvn -pl distribution -am -Dtest='SpatialIndexTest,OutboxTest,AdmissionTest,BrickSessionTest,MultiplayerTest,RecipeMultiplayerTest,NetworkBridgeTest,SubscriptionTest,ServerMetricsTest,SustainedTrialTest' -Dsurefire.failIfNoSpecifiedTests=false test
```

Each synthetic trace uses seed 228, 64 player and 64 drop IDs, and 2,000
random player teleports each followed by a drop update. An exhaustive check
maintains independent previous memberships for both directions. Horizontal
coordinates range from minus the spread inclusive to plus the spread exclusive.
Vertical coordinates range from -8 through 7.

| Spread | Enter / exit | Global | Proposed | Churn | Missing | Extra |
|---|---|---:|---:|---:|---:|---:|
| 512 | 32 / 40 | 249968 | 6886 | 6868 | 0 | 0 |
| 24 | 32 / 40 | 249968 | 283068 | 99295 | 0 | 0 |
| 4 | 1 / 2 | 249968 | 142736 | 21200 | 0 | 0 |

Counts are logical deliveries before coalescing. Global counts every remote
pose recipient and every drop recipient. Proposed includes both directions
of player transitions and changed item visibility. Churn counts individual
entries and exits included in proposed. Counters exclude self pose echoes,
login, disconnect and unrelated message families. Clustered teleports cost
more than broadcasting because one move can trigger two lifecycle messages.
These traces measure recipient correctness. They do not estimate bandwidth
or establish a higher supported session count.

The loopback TLS fixture moves one client past a stationary peer through
offsets 33, 40, 41 and 32 for 100 cycles. The run recorded 400 global and
600 proposed deliveries including 400 transitions. Both clients check roster,
names and interpolation state. Additional fixtures cover delayed polling,
a paused writer, same-numbered player and drop, held model changes,
rejected edit and craft poses, pickup, reconnect and READY catch-up.

## Dense item transitions

The initial implementation disconnected a polling client when a two-block
step brought 10,000 stationary drops into view. Reproduce that scenario with
the following tests, including the READY race.

```sh
mvn -pl distribution -am -Dtest='SubscriptionTest#denseStepAndExit+readyReconcilesFrozenSnapshot,OutboxTest#denseDropsStayBoundedOrderedAndChargedUntilFlush' -Dsurefire.failIfNoSpecifiedTests=false test
```

In FILTER mode the server packs consecutive DROP messages into ordered
segments of at most 32 KiB. Each segment retains the first message's age and
occupies one of the 512 outbox slots. The 4 MiB cap includes queued and
in-flight bytes. The same packing applies during READY and during gravity
updates. Each DROP keeps its original wire encoding and counts separately
in the message and byte totals. The STAGING client waits up to 500 ms for
space in its existing 4,096-event queue before disconnecting. This gives
the game thread time to poll without discarding or reordering events.

The loopback test polls every 16 ms through two entries and exits, checking
40,000 messages and 760,000 bytes. The frozen snapshot fixture changes
2,000 item positions and removes one item before READY. An outbox unit
test enqueues 100,000 drops, checks the following model boundary and
verifies byte accounting through cancellation. The maximum-size exercise
covers the queue only. Slow readers and sustained traffic beyond the byte
or age budget can still disconnect.

Local Surefire run after the dense-item fix passed all 62 tests in the ten
classes above, with zero errors, failures or skips.
