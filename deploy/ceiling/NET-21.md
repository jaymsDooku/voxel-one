# NET-21 · Region handoff trial

[NET-20](NET-20.md) found spare CPU time on the world owner. Keep that
owner authoritative for movement, pickup, bridge physics, voxel edits
across boundaries and city balances. Keep NET-20's profiling requirement
before introducing a second writer. This experiment has no runtime flag,
wire change, production checkpoint change or capacity increase.

## Reproduce

From the repository root with JDK 21 and Maven, run

```sh
mvn -pl distribution -am test "-Dsurefire.failIfNoSpecifiedTests=false" "-Dnet.handoff=true" "-Dtest=HandoffTrialTest,NetworkBridgeTest,CeilingTest,DurableStoreTest,SpatialIndexTest,BridgeJournalTest,WorldReplayTest,MovementAuthorityTest,SubscriptionTest"
```

Omitting `-Dnet.handoff=true` runs six crossings as a CI smoke test.
The extended run should print `Confirmed TLS seam crossings: 1000`.
Use loopback and temporary saves. The trial's two images are private
test data and must never share paths with a world or city.

## What the checks cover

* `HandoffTrial` models one transferable group in a single test driver.
  Regions follow SpatialIndex's floor division into 8 × 8 chunk columns.
  An immutable lease identifies the writer, epoch and current simulation
  tick. Only commands for that exact tick can apply an effect. At a later
  tick, freeze effects, stage a snapshot with the same entity keys, switch
  the entire group and receipt together, refresh read-only copies for
  adjacent regions, then acknowledge. Old copies grant no write rights.
  Identical retries return the original lease even after a return crossing.
  Reusing a transfer ID with different contents fails.
* `HandoffTrialTest` interrupts all five stages, including a lost reply.
  It also abandons the instance at PREPARED, RENAMED, COMMITTED, WORLD,
  CITY, PUBLISHED and COMPACTED in DurableStore. HISTORY does not apply
  because the two images hold the group and its receipts. Reopen twice
  before advancing. PREPARED retains the old group. After the local rename
  the visible redo recovers the new one. Each check compares the full
  fixture payloads of a player, item and moving deck sharing numeric ID 7
  and counts accepted effects from both candidate regions for every key.
* `CeilingTest` moves two pinned TLS TRIAL512 clients in opposite directions
  across x = 128. Each counted crossing follows initial placement and waits
  for both remote poses. The server confirms peers, spatial membership and
  absence of drops. The first player's confirmed pose drives an in-memory
  handoff outside the owner. Both players are in pickup range when the
  stone breaks. One gets it, an overlapping placement fails, and successful
  replacement consumes it.
* `NetworkBridgeTest` races two loads on one deck between x = 125 and 131.
  The first source column initially owns the trial body. A subscribed
  observer leaves at tick 30 and rejoins the same account after the trial
  owner switches to the far column at tick 60. Both chunk references resolve
  to one journal body. Clients agree on the deck, tick and displacement.
  Reopen the game and trial independently. Only the new lease may advance
  the test clock to settlement. Verify the winning receipt, one five-cell
  removal and one five-cell landing.

The fixtures compare immutable record text as opaque payloads within a
single build. They do not implement a production serializer. All trial I/O
runs outside the server owner. A thrown failure models process interruption
at a named boundary. It cannot establish power-loss guarantees before a
directory sync, atomicity between the trial and game saves, partition
safety, multi-process fencing or distributed failover.

## Local evidence

On Linux x86-64 with JDK 21 and Maven 3.9.11, the extended command
above passed 41 tests with zero failures, errors or skips in 1 min 59 s.
CeilingTest reported 1,000 confirmed TLS crossings and took 51.98 s
for both cases. These times describe this run, not a throughput budget.
