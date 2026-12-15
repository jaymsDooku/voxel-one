# Headless multiplayer clients

From the repository root, run the loopback scenarios with Java 17 or later and Maven.

```sh
mvn -pl distribution -am -Dtest=HeadlessBuilderTest -Dsurefire.failIfNoSpecifiedTests=false test
```

The tests create temporary accounts, saves and TLS identities, pin the server fingerprint
and connect only to 127.0.0.1 on an ephemeral port. No renderer or external service is needed.

## Driving a scenario

Use [HeadlessBuilder](src/test/java/dev/jayms/net/HeadlessBuilder.java) from the distribution
test classpath. [HeadlessBuilderTest](src/test/java/dev/jayms/net/HeadlessBuilderTest.java)
shows the connection factory, barriers and assertions. The driver itself requires no JUnit.

* Supply a factory that opens a real MultiplayerClient using the supplied account and
  registration flag, fresh password characters and the expected TLS fingerprint. Use
  distinct synthetic accounts on an isolated server. Pass false for pre-registered users.
  Keep credentials out of schedules, traces and reports.
* Own each builder on one thread and close it with try-with-resources. For each builder,
  call `race(masterSeed, index, target)` with a stable zero-based index and the same
  full-cell air edit targeting a solid floor with solid ground below it. Record the
  master seed, index, target, world seed and generator version for replay.
* Dispatch `builder.executeTick(schedule, tick)` once per peer in ascending tick order.
  Ticks 0, 2 and 4 move away, break and approach the drop. Submit both peers' actions
  before waiting. At ticks 1, 3 and 5 poll all connected peers to a bounded deadline
  for movement, edit results and pickup respectively. Polling never advances a schedule.
  Server timing determines the winner. Compare the combined inventory and shared world.
* Tick `6 + 2 * index` disconnects that builder. Poll the remaining peers until the old
  session leaves before advancing to the next tick, which signs back in with registration
  disabled. Wait for the new session to join before disconnecting the next builder.
* Compose other scripts from Step records, including City commands in city worlds.
  The caller controls pacing and must respect the server's command limits.
  `poll()` returns newly applied edits in receive order. Use `observe()` for slot,
  drop, player and city snapshots, `pending(edit)` for outstanding requests and
  `type(x,y,z)` for the replicated cell. Read these only while connected.
