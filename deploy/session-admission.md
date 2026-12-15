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

An independent 120-second deadline runs from accepting the TCP connection
through READY handoff. This gives a large snapshot two minutes including
login, even when the client keeps reading slowly. At expiry the server closes
the underlying TCP socket to interrupt stalled TLS writes. The deadline
thread needs neither the world lock nor the save executor. A successful
handoff removes the connection from deadline tracking and cancels its timer.
Shutdown also closes connections that have yet to reach READY. The existing
15-second read timeout still applies to individual reads, including READY.

The ServerMetricsTest regressions fill four TLS send buffers during snapshot
flush while the clients stop reading. They use a shortened deadline to check
that blocked writes exit while the world lock is held, reservations return to
zero and a replacement survives its original deadline. A separate shutdown
case checks the same writers terminate before the normal deadline.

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
6837 ms  Desktop sessions 16
11070 ms  Desktop sessions 32
15931 ms  Desktop sessions 48
19751 ms  Desktop sessions 63
19993 ms  This account is already playing.
20882 ms  Concurrent gateway contenders for slot 64 returned 200 and 503 Server full
20964 ms  64 active, 63 remotes each including gateway state
21190 ms  Server full or stopping.
21414 ms  Server full or stopping.
21761 ms  Logout and replacement succeeded, 64 active with 63 remotes each
21883 ms  0 active, 0 reserved
```
