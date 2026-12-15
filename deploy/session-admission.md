# NET-04 admission trial

## Configuration and compatibility

The server and gateway default to 32 sessions. To run an isolated 64-session
cohort, pass `--session-limit 64` to **both** MultiplayerServer and MobileGateway.
Each accepts only 32 or 64. The gateway cap applies across its targets, and
every mobile session also consumes one slot on its chosen server. Drain the
cohort and restart both processes without the option to return to 32. No save
migration or launcher change is required.

Clients start with protocol 30. The staging server rejects that header before
registration or authentication and replies with version 31 and an upgrade
message. Older clients see their update hint. Updated clients retry once with
the same TLS pin. After a successful v31 auth reply the server writes two
big-endian integers, capability mask 1 and total capacity 64, before the
player ID. Both fields must match. Protocol 30 receives no extra fields.
Remote players are bounded to capacity minus one. Mobile state reports
`serverProtocol`, `sessionLimit` and `gatewayLimit`.

Each server allows 32 pending connections, four password checks and four
snapshots in flight. Authenticated reservations include clients awaiting READY.
A full server takes precedence over duplicate-account checks. Snapshot
saturation returns a retry message. Registration still precedes admission,
so an account created during saturation can log in again. The 15-second
read timeout and 20 attempts per address per five minutes remain in force.
The gateway retains four concurrent logins and its own request limits.

## Repeat the isolated trial

Run from the repository root on Linux with IPv4 loopback, Java 21 and Maven.
Allow several hundred local threads for clients, server workers and relays.
The staging main runs separately from the test suite.

```sh
mvn -pl distribution -am -Dtest=AdmissionTest,ProtocolCompatibilityTest,ServerMetricsTest -Dsurefire.failIfNoSpecifiedTests=false test
java -Xmx1g -cp target/classes:target/test-classes dev.jayms.net.AdmissionStage
```

The runner creates a temporary certificate, in-memory accounts and an
unsaved Sandbox world. Four local TCP relays use distinct source addresses
127.0.0.2 through 127.0.0.5 for waves of 16, 16, 16 and 15 desktops.
They forward encrypted bytes. The game clients pin the actual server
certificate. Gateway and direct checks use 127.0.0.1. No rate limits are
changed. Desktops poll between admissions and send stationary movement
roughly every two seconds. Two gateway logins race for the remaining slot.
The runner validates both responses, polls mobile state, verifies rosters,
tries overflow with a valid account and again with a duplicate, logs out
the gateway participant and admits the rejected account from desktop.
An assertion or transport failure exits unsuccessfully.

## Local evidence

Linux loopback, OpenJDK 21, target 17. Timings are elapsed from runner start
and include certificate generation. This short trial covers admission only.
Sustained activity, impaired peers and production capacity remain separate
qualification work.

```
9983 ms  Desktop sessions 16
16395 ms  Desktop sessions 32
22240 ms  Desktop sessions 48
27324 ms  Desktop sessions 63
27731 ms  This account is already playing.
29272 ms  Concurrent gateway contenders for slot 64 returned 200 and 503 Server full
29347 ms  64 active, 63 remotes each including gateway state
29762 ms  Server full or stopping.
30189 ms  Server full or stopping.
31026 ms  Logout and replacement succeeded, 64 active with 63 remotes each
31199 ms  0 active, 0 reserved
```
