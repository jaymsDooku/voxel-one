# NET-10 chunk streaming trial

Start the sandbox server with `--chunk-stream` for the opt-in 32-session profile. Use the matching desktop client or mobile gateway. They negotiate the profile during login. Leave entity subscriptions off and omit `--brick-edits`. The default protocol, save format selection and BRICKS global cursor are unchanged.

## Reproduce locally

Run from the repository root with Maven 3.9.11 and OpenJDK 21 (tested with 21.0.13 targeting Java 17). The tests create temporary TLS identities and synthetic accounts on loopback. They require no live server or stored login.

```sh
mvn -pl distribution -am -Dtest=ChunkStreamTest -Dsurefire.failIfNoSpecifiedTests=false test
```

The two runs of `spawnDoesNotScaleWithRemoteOverrides` use fresh servers with the same seed, generator 3, model library and two local overrides at (-1, 80, 24). Each adds a distinct stone override at every X from 1000 through 999 + N with Y 80 and Z 24. Both clients verify the exact local overrides, then receive and acknowledge one local LED change after admission. This fences ordered READY catch-up. The test requires exactly one page through that acknowledgement.

| Remote overrides | Snapshot bytes | Snapshot + READY + probe page bytes |
| ---: | ---: | ---: |
| 100 | 11,806 | 11,887 |
| 10,000 | 11,806 | 11,887 |

The 100× increase added **0%** in both measurements, below the 10% threshold. Counts are successful server application bytes from `ServerMetrics` for the named families. They exclude authentication, TLS framing and periodic simulation traffic. The trial holds global prerequisites fixed. New global models, entities and city state can still grow the login payload.

## Recovery and limits

* The TLS fault test suppresses one valid, whole delta before delivery numbering. An unchanged parent overwrites an RGB child in that delta. Subsequent live edits place an LED and a newly defined model. The client requests exactly one replacement, discards the stale child, accepts a further colored fractional edit and verifies both colors and the model after regenerating the resident chunk. Malformed frames still terminate the session.
* The READY test overwrites a child during snapshot flush. It then moves to X 512, edits the original spawn area and returns. Evictions clear old overrides, and reentry installs the latest baseline.
* Spawn covers edited chunks nearest first in full-height columns up to four columns away. Login includes at most 8,192 overrides. Overflow follows READY. The same radius tracks movement. No remote manifest is sent. Generators provide untouched cells.
* Each delivery carries up to 8,192 overrides. Eight ordered deliveries can await game-thread consumption per peer, under 1.6 MB of page bytes. With polling paused for 100 repeated color changes, the trial saw eight pages, then one fresh replacement after polling resumed. Repair requests must identify an outstanding delta in receipt order. The server accepts only ordered acknowledgements against issued credits and limits repair requests separately. Three full-height transfers between two 1,458-chunk regions require 8,748 acknowledgements without spending the command budget.
* Only one fragmented cut is active per peer. The server retains references to its fixed overrides and the reader stages at most the world limit of 2,000,000 edits. The 8,193-edit test exposes no partial replacement. Further changes during a cut mark the chunk for another replacement. The ordered stream cancels unfinished work on exit before reusing the staging slot. A very dense chunk can still use significant memory and game-thread time for the final installation.
* Client prediction is disabled for this profile. Edit results settle pending requests. The player test verifies that an accepted dig changes the world exactly once and a rejected repeat changes nothing. Persistent consumers must use the ordered two-argument poll method so replacement boundaries survive.

## Regression selection

```sh
mvn -pl distribution -am -Dtest='ChunkStreamTest,BrickEditsTest,BrickSessionTest,ProtocolCompatibilityTest,NetworkBridgeTest,SubscriptionTest,OutboxTest,ServerMetricsTest,WorldStreamingTest,MobileGatewayTest' -Dsurefire.failIfNoSpecifiedTests=false test
```

After review, all 29 focused tests passed across ChunkStreamTest (9), ServerMetricsTest (8), WorldStreamingTest (5) and DistantStreamingTest (7). The full-height TLS travel test checked three complete transfers and a further live LED edit. A separate test cleared 256 columns with two edited chunks apiece. Each first removal preserved the other chunk and each final removal reclaimed the column's sky marker.
