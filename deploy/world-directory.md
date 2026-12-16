# NET-17 independent Sandbox and City workers

Use one trusted fleet root on a filesystem with reliable process locks, atomic rename
and durable directory sync. The reference environment is Linux on a single host.
Every cooperating worker must see the same root and directory contents. Keep paths
canonical, private to the operator and free of aliases, bind mounts, hard links and
symlinks. Never replace files beneath a running worker. Do not use replicated copies,
unverified network filesystems or a second deployment with the same world IDs.
This design provides no consensus or partition fencing. Other game modes keep
their own servers. Direct connections retain the existing protocol.

## Configure a fresh isolated fleet

1. Prepare a private root and one TLS directory per worker. To obtain a new pin,
   run the ordinary server once with a throwaway world in a separate scratch
   directory on loopback and the desired absolute `--tls-dir`. Record the
   certificate SHA-256, then stop the scratch server. Keep private keys on the host.
2. With all workers stopped, use the existing account tool serially.
   For example, run `java -jar server.jar --accounts /srv/fleet/sandbox/accounts.db --create-account tester`.
   Deliver its generated password privately. Repeat separately for City under
   `/srv/fleet/city/accounts.db`. Restart all workers after account changes.
   Workers cache credentials and reject registration. Restrict access to all
   account, assignment and lock files. Back up the entire root together.
3. Distribute the trusted directory out of band to workers, desktop and gateway.
   Each non-comment row contains game, permanent world ID, host, port, lowercase
   64-hex TLS pin and local admission ceiling. Replace the pin placeholders.

```text
sandbox north 127.0.0.1 26101 NORTH_PIN 125
sandbox south 127.0.0.1 26102 SOUTH_PIN 125
city north 127.0.0.1 26103 CITY_PIN 32
```

4. Start a new worker once with explicit provisioning. Use the packaged server JAR
   in place of server.jar. Repeat per row with the matching game, TLS path and ID.

```sh
java -jar server.jar --game sandbox --bind 127.0.0.1 --tls-dir /srv/tls/north \
  --directory /srv/worlds.txt --fleet-root /srv/fleet --world-id north \
  --session-limit mixed128 --subscriptions filter --provision-world
```

   Mixed profiles require `--subscriptions filter` on every launch.
   Remove `--provision-world` for all subsequent launches. Directory mode derives
   the port, credentials and save path and rejects overrides. IDs match
   `[a-z][a-z0-9-]{0,31}`. Capacity must be 1 through the chosen profile limit.
   A limit of 125 under mixed128 still advertises the protocol roster bound 128.
   The numbers above illustrate configuration only.
5. Add `-Dvoxel.worldDirectory=/trusted/worlds.txt` before the desktop or gateway
   JVM's `-jar` or main class. Select an exact configured host and port per game.
   Explicit pins and gateway entry pins must match. Use a compatible gateway
   profile. The desktop and gateway read the file at login. Protect it as a
   credential trust anchor. A server may return only an ID after authentication.
   The client resolves that ID within the selected game and tries that home once.
   Protocol and strict movement negotiation remain per endpoint.

## Admission and recovery

The operator or player selects the initial worker. A first login on a full world
fails without assignment. A successful reservation, including one awaiting READY,
counts toward the ceiling. Under an exclusive normalized account lock the worker
publishes a durable game-specific home before sending success. Disconnect after
reservation can leave a valid home. Accounts with an existing home must use it.
If it is full, offline, absent or stale, restore service there. Do not delete an
assignment or route to spare capacity. An unavailable entry worker requires the
player or gateway to select another trusted entry for discovery.

Within each game directory, preserve `accounts.db`, `NAME.home`,
`NAME.assigned`, all lock files,
`world-ID.identity` and the complete `world-ID/` directory together. Never recycle
IDs. A missing or inconsistent member of the assignment pair blocks admission,
including after a crash between writes. Stop workers and recover the pair from a
consistent backup. If first admission was interrupted after writing a verified
complete `NAME.assigned` only, restore that same ID to `NAME.home` offline. Never
erase both files, as the account would appear new.

Option validation and socket binding precede ID reservation. A storage failure
during first provisioning may reserve an ID before its checkpoint exists. Quarantine that ID
and use a fresh ID for a new empty world. Never bypass integrity checks.

For a move, stop ingress and close the old worker, waiting for save drain and exit.
Restart against the same root, ID and game with updated endpoint and verified pin.
Refresh trusted directories before reopening traffic. A competing owner must fail
before recovery. After a process crash the OS releases locks automatically.
Leave sidecars in place and allow journal recovery on restart. If recovery fails,
keep the worker offline, preserve all files and restore a consistent game backup.
Rollback by stopping the fleet and restoring previous binaries, configurations
and matching backups together. Never open fleet data via a legacy server.

## Reproduce locally

Run from the repository root with JDK 21 and Maven. Fixtures use temporary storage,
loopback TLS and an isolated child JVM. They require no production data.

```sh
mvn -pl distribution -am \
  -Dtest=WorldDirectoryTest,FileClaimTest,AdmissionTest,ProtocolCompatibilityTest,ServerMetricsTest,DurableStoreTest,MobileGatewayTest,MixedGatewayTest,AccountStoreTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```
