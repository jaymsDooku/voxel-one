# NET-12 scoped City trial

Start the server with `--game city --city-stream` and use the matching desktop client. The client negotiates CITY (0x425203) on login. The existing gateway uses the same client and ordered world consumer. The opt-in server supports 32 sessions with subscriptions off and includes the chunk stream. Omit `--brick-edits` and `--chunk-stream`. The default wire version, legacy City traffic, save codecs and other profile capacities are unchanged.

## Reproduction

Use OpenJDK 21 (tested with 21.0.13 targeting 17), Maven 3.9.11 and the repository root. Tests create temporary loopback TLS identities and synthetic accounts. The City trial uses seed 748291 and generator 3. No service or saved world is required.

```sh
mvn -pl distribution -am -Dtest=CityStreamTest -Dsurefire.failIfNoSpecifiedTests=false test
mvn -pl distribution -am -DforkCount=2 -Dtest='CityStreamTest,ChunkStreamTest,CityMultiplayerTest,CityHistoryNetworkTest,ProtocolCompatibilityTest,HistoryProtocolCompatibilityTest,ServerMetricsTest,MobileGatewayTest,OutboxTest,*Capital*Test,*BuildingInfo*Test,NetworkBridgeTest' -Dsurefire.failIfNoSpecifiedTests=false test
```

## Wire contract and limits

* Login binds the TLS session to its history UUID and supplies a versioned overview and local baseline. READY takes a fresh cut under the world lock after chunk catch-up starts. Each connection starts with an empty cursor at login. No cursor crosses a reconnect.
* The server publishes every second 100 ms fixed-delay tick, at most five times per second. Accepted and rejected commands return ordered private receipts. Neither triggers an extra city publication. History retains its private query/reply protocol and separate revision, with the newest request and the session city checked before installing success.
* Each ordered pair carries schema 1, base and target revisions. Base zero installs a baseline. Targets are increasing and need not be consecutive because admissions also take cuts. The receiver stages both pieces, checks the previous revision, and swaps only a complete pair. A gap freezes the last good view and sends one CITY_REQUEST. Requests collapse until a tick, with repairs limited to one per peer per second. Invalid lengths, schema, numeric data or stale targets fail closed.
* The shared overview retains roads, infrastructure, economy, ownership, groups and individual non-motion records for dashboard totals and cross-reference validation. It carries server-computed station waiting counts and exchange availability. Citizens, regional agents, horses and cattle have stable placeholder poses in the shared image. Rendering, picking and occupancy use the visible collections. The scene sends only changed poses and removals within 64 horizontal blocks of the player plus the player's mount. A cell index is built once per cut. The camera does not move the subscription.
* The overview uses the validated format-17 registry layout plus spatial dashboard indicators. The transport XORs the current bytes against the zero-extended previous image and compresses the result once per distinct base per publication. The receiver bounds decompression to 3 MiB and parses the complete reconstructed registry. A size-changing edit can increase patch cost. Citywide metadata, trains, flights, player rosters and item drops still scale globally. This does not increase simulation limits or eliminate client parse costs.
* At most 128 resident, 64 regional, 64 horse and 256 cattle poses can be live. The delta decoder bounds removals plus additions to twice that total. The reader allows eight completed City installs in the game queue before applying backpressure, plus the currently decoded cut. The server uses the ordered outbox limits of 512 frames, 4 MiB including in-flight bytes and a two-second deadline. Paving uses [the chunk stream](../chunks/README.md) with independent revisions, credits and repairs. A road can appear in the overview before all relevant chunks arrive.

## Initial observations at 056f4493

A focused run of `CityStreamTest,ProtocolCompatibilityTest,NetworkBridgeTest` passed all 16 tests. The following counts come from that run. Timings and the number of simulation ticks between socket events vary by host.

The TLS trial used two simultaneous City clients, then reconnected one user. A command burst sent 24 private receipts, including 23 rate refusals. Two overview messages reached the writers during the burst, across both clients. The test checks a ceiling derived from elapsed time and peer count. For 25 successfully flushed **delta pairs**, the overview and local frames used **90,096 bytes** combined. Writing the full format-17 reference with its type byte for those same 25 cuts would take **1,048,134 bytes**. The comparison excludes login, baselines, world pages, receipts, history and TLS overhead. It does not count the legacy profile's additional command broadcasts.

| Server output family | Messages | Application bytes |
| --- | ---: | ---: |
| SNAPSHOT including login scene | 3 | 159,967 |
| CITY_BASELINE at READY or repair | 4 | 32,245 |
| CITY_OVERVIEW | 25 | 87,490 |
| CITY_LOCAL including baselines | 29 | 5,382 |
| CHUNK_PAGE | 100 | 164,091 |
| CITY_RESULT | 24 | 1,046 |
| HISTORY_REPLY | 2 | 249,664 |
| CITY_STATE and CITY_WORLD | 0 | 0 |

The peak charged peer outbox was 135,486 bytes. The test injected an edit during login flush, paved a road and checked the road-line voxel at X 55, Z 24 in the client's World. It compared the decoded clock, roads, buildings, population indicators and visible actors to full simulation frames at matching revisions. It suppressed one complete update, observed exactly one repair request, checked stale history suppression and private responses, moved to X 512 and back, and reconnected with a new cursor. Codec tests also omit just the local half, reject stale, oversized and non-finite data, retain a distant player mount and check that an unconsumed outbox reaches its count and age limits without coalescing dependent frames.

### Synthetic fanout

These measurements use independent cursors with no sockets, TLS, simulation loop, outboxes or user commands. Each view sees one resident. The cut advances the clock and moves only distant residents from X 500 to X 512. The local delta stays at 22 bytes. The test also checks that the views share the encoded overview object. Global non-motion records are static in this experiment. Changing them costs additional bandwidth, as reflected in the live loopback trial.

| Views | Residents | Paired delta bytes | Full reference bytes |
| ---: | ---: | ---: | ---: |
| 100 | 4 | 8,800 | 704,700 |
| 1,000 | 4 | 88,000 | 7,047,000 |
| 100 | 128 | 10,000 | 2,033,900 |
| 1,000 | 128 | 100,000 | 20,339,000 |

No connected-player capacity beyond the two-client City trial is inferred from this experiment.

The broader regression command above passed all 90 selected tests (29 City module and 61 distribution, zero skipped). Its repeat of the TLS trial measured 107,439 bytes against 1,044,495 full-reference bytes for 25 pairs, with one repair and a peak peer outbox of 134,477 bytes.

## Review follow-up

```sh
mvn -pl distribution -am -DforkCount=2 -Dtest='CityStreamTest,ScopedDashboardTest,MayorDashboardTest,RegionalPopulationTest,CityMultiplayerTest,ProtocolCompatibilityTest,HistoryProtocolCompatibilityTest,CityHistoryNetworkTest,ChunkStreamTest' -Dsurefire.failIfNoSpecifiedTests=false test
```

* A rider mounts a horse over TLS and sends a legal pose with yaw `Float.MAX_VALUE` and walk phase `-Float.MAX_VALUE`. Both the rider and a nearby observer must receive the exact horse values while connected. Publication and decoding reject NaN and both infinities. The decoder also rejects double phases outside the float range before narrowing. Coordinate bounds are unchanged.
* The scoped citizen table retains all registry rows and marks distant residents with `[Far]`. Inspection checks the current scene at click time. The regional button selects the first agent in range, or indicates that none are nearby. The dashboard test exercises clicks across scene changes, checks unchanged population totals and verifies unscoped selection. These are logic checks without a rendered window.

The amended build passed all 38 selected tests (14 City module and 24 distribution, zero skipped). Its paving and repair trial delivered 25 pairs using 109,625 bytes against 1,041,553 bytes for the matching full frames. One repair request was received and the peak charged peer outbox was 125,196 bytes. The 24-command burst recorded 23 rate refusals and three overview messages across both clients.

| Output family | Messages | Application bytes |
| --- | ---: | ---: |
| SNAPSHOT | 3 | 158,990 |
| CITY_BASELINE | 4 | 31,998 |
| CITY_OVERVIEW | 25 | 106,795 |
| CITY_LOCAL | 29 | 5,606 |
| CHUNK_PAGE | 82 | 154,823 |
| CITY_RESULT | 24 | 1,046 |
| HISTORY_REPLY | 2 | 249,664 |
