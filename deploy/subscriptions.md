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

Local Surefire results across the ten classes were 60 tests passed and
zero skipped after correcting the outbox fixture to use the wire's entity
zero for MODEL_DEFINE. The first run passed 59 of 60. The focused rerun of
OutboxTest and SubscriptionTest passed all 15 tests.
