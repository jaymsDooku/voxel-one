# Boundary market results for NET-16

**Keep the default at 32.** The 256-person Sandbox plaza preserved the tested interactions and bounded the displayed crowd. It missed 247 of 5,760 action deadlines (4.3%) in the paced run and 586 (10.2%) under stress. The gateway refused 71 and 365 of 2,160 measured reads respectively. At **every** population the mixed full-detail desktop pose age exceeded the 200 ms p95 goal. These results do not qualify a higher capacity.

[Hosted run 49812989641](https://github.com/jaymsDooku/voxel-one/actions/runs/49812989641) measured clean revision `9ffb562f18fd5b1fbe3ff20d2a9e2e836f81ec88`. The [six original synthetic traces](evidence/) include [checksums](evidence/SHA256SUMS). See [reproduction and metric definitions](README.md). Each row is a single 20 s warm-up and 60 s sample. P denotes paced starts with the floor in a separate chunk. S denotes the eight-tick burst with the floor in the edit chunks. Both use 20 Hz desktop drivers, seed 42 and nominal 50 ms relay RTT. Changing two fixture variables together precludes isolating their effects.

The Linux container shared four CPU equivalents and 16 GiB across the authority, gateway and clients on an AMD EPYC 9V45 host. It used Temurin 21.0.9+10-LTS, 3 GiB heap limits per JVM, overlayfs, loopback, kernel 7.0.0-1020-azure, Xvfb and two llvmpipe threads (LLVM 20.1.2). No external NIC was exercised. Timings below are in milliseconds unless specified.

## Interaction outcomes

All six cases admitted and retained their full populations. At 64, 128 and 256 participants respectively, the desktop/gateway counts were 51/13, 102/26 and 204/52. Every scheduled action completed with its expected result after settlement. No duplicate gains, residual drops or incorrect final stall cells or inventories were observed. Both 128 and 256 runs in each workload also rejected the extra untimed placement against a known blocker excluded from rendering, then passed restoration checks.

The action total includes successful edits and deliberate collision rejections. One contested pickup accompanies each break. Late counts are measured from the original scheduled time with budgets of 600 ms for a break, 400 ms for a rejection and 1,000 ms for replacement. The receipt distribution covers accepted edits through client confirmation of state, including delays before dispatch. This stricter end-to-end measure exceeds the roadmap p95 target of 150 ms in all cases and the p99 target of 300 ms at 256. There are no mobile edit timings.

| Run | Actions | Edits | Pickups | Rejections | Late | Late break/rejection/replace | Receipt p50/95/99 |
|---|---|---|---|---|---|---|---|
| P64 | 1440 | 960 | 480 | 480 | 0 | 0/0/0 | 102/152/153 |
| P128 | 2880 | 1920 | 960 | 960 | 0 | 0/0/0 | 125/206/210 |
| P256 | 5760 | 3840 | 1920 | 1920 | 247 | 96/100/51 | 173/484/1288 |
| S64 | 1440 | 960 | 480 | 480 | 0 | 0/0/0 | 102/153/153 |
| S128 | 2880 | 1920 | 960 | 960 | 0 | 0/0/0 | 106/204/222 |
| S256 | 5760 | 3840 | 1920 | 1920 | 586 | 219/200/167 | 223/1824/2760 |

The desktop driver completes its last tick near 59,950 ms. While waiting for GL and HTTP generators, builders continue checking pending confirmations without dispatching new actions. The cutoff follows one final poll. Only P128 had an outstanding placement at cutoff. No action remained unsent. All drains met 15 s, and every phone completed its additional untimed state check. Drain time excludes final verification.

| Run | Driver end | Confirmed by then | Further confirmations | Cutoff | Outstanding | Drain |
|---|---|---|---|---|---|---|
| P64 | 59951.64 | 1440 | 0 | 60000.32 | 0 | 0.28 |
| P128 | 59953.44 | 2878 | 1 | 60003.62 | 1 | 16.49 |
| P256 | 59969.08 | 5754 | 6 | 60066.85 | 0 | 0.20 |
| S64 | 59952.15 | 1440 | 0 | 60000.50 | 0 | 0.36 |
| S128 | 59954.17 | 2880 | 0 | 60000.70 | 0 | 0.43 |
| S256 | 59956.40 | 5760 | 0 | 60010.40 | 0 | 0.45 |

## What each observer saw

For all three observers and both workloads the minimum and maximum counts agreed on every scored view. Counts exclude self and precede frustum and depth rejection. Hidden near counts cover known actors within 16 blocks beyond the presentation cap. They do not prove complete delivery from the authority. No scored sample had an unmatched timestamp or a vacant presentation slot.

| Population | Full | Simple | Absent | Hidden near |
|---|---|---|---|---|
| 64 | 24 | 39 | 0 | 0 |
| 128 | 24 | 40 | 63 | 0 |
| 256 | 24 | 40 | 191 | 0 |

Each age triple is **mixed / desktop sender / gateway sender** p95, per actor observation. Full is the nearest 24 available poses. Simple describes render cost and can include actors receiving full-rate updates. Gateway senders publish changed poses at up to 4 Hz. Desktop ages end at draw completion. Probe ages cover successful 2 Hz HTTP decodes only. Held ages sample the previous snapshot at 10 Hz on a different phone polling every 1.5 s, including periods of refusal. The two HTTP observers have different positions. Changes/s estimates mean observed sequence advances per actor slot over 60 s, limited by sample cadence. The last column counts actor observations older than 500 ms across both tiers.

| Run | Observer | Views | Full age | Simple age | Changes/s full/simple | Over 500 ms |
|---|---|---|---|---|---|---|
| P64 | Desktop | 1200 | 391/162/408 | 447/317/518 | 17.43/17.56 | 771 |
| P64 | Probe | 120 | 342/155/402 | 389/159/407 | 2.00/2.00 | 0 |
| P64 | Held | 600 | 1609/1609/1673 | 1609/1609/1733 | 0.68/0.68 | 30581 |
| P128 | Desktop | 1200 | 408/196/430 | 407/343/490 | 17.38/17.73 | 362 |
| P128 | Probe | 120 | 427/153/436 | 430/237/440 | 2.00/2.00 | 0 |
| P128 | Held | 600 | 1602/1601/1704 | 1602/1601/1770 | 0.68/0.68 | 30919 |
| P256 | Desktop | 1200 | 454/307/511 | 470/386/541 | 15.24/15.55 | 2765 |
| P256 | Probe | 118 | 364/271/469 | 382/308/466 | 1.97/1.97 | 77 |
| P256 | Held | 600 | 1685/1641/1798 | 1693/1643/1791 | 0.67/0.67 | 30308 |
| S64 | Desktop | 1200 | 384/155/401 | 450/306/489 | 17.90/17.92 | 256 |
| S64 | Probe | 120 | 335/156/341 | 312/157/561 | 2.00/2.00 | 60 |
| S64 | Held | 600 | 1609/1609/1673 | 1609/1609/1661 | 0.68/0.68 | 30381 |
| S128 | Desktop | 1200 | 385/163/401 | 391/304/451 | 17.48/17.74 | 128 |
| S128 | Probe | 120 | 343/153/347 | 330/244/339 | 2.00/2.00 | 0 |
| S128 | Held | 600 | 1602/1602/1687 | 1602/1602/1673 | 0.68/0.68 | 30781 |
| S256 | Desktop | 1200 | 605/664/576 | 627/661/603 | 15.67/15.98 | 6336 |
| S256 | Probe | 93 | 437/320/544 | 446/375/531 | 1.55/1.55 | 265 |
| S256 | Held | 600 | 2794/2791/2895 | 2793/2793/2792 | 0.62/0.62 | 28782 |

## Client and generator timings

Each desktop sample contains 1,200 frames at 480 × 360. Interval includes pacing toward 50 ms. Draw measures completed avatar work through swap and glFinish, without terrain, UI or uploads. The 256 draw p95 alone exceeds 16.7 ms. This software renderer cannot establish reference desktop performance. **Phone frame time and FPS are unavailable**. No device or simulator ran. The HTTP time covers successful requests through state application across all gateway clients. It excludes refusals. No refused read was retried. Probe misses are included in the status totals, and no warm-up read was refused.

| Run | Interval p95 | Draw p95 | HTTP p50/95/99 | Reads attempted | 409/429/503 | Probe misses |
|---|---|---|---|---|---|---|
| P64 | 51.70 | 6.42 | 45/50/54 | 600 | 0/0/0 | 0 |
| P128 | 52.87 | 6.63 | 46/54/66 | 1120 | 0/0/0 | 0 |
| P256 | 61.55 | 19.79 | 57/205/402 | 2160 | 0/0/71 | 2 |
| S64 | 52.13 | 8.09 | 45/49/54 | 600 | 0/0/0 | 0 |
| S128 | 53.30 | 12.13 | 46/59/103 | 1120 | 0/0/0 | 0 |
| S256 | 66.43 | 34.83 | 59/476/740 | 2160 | 5/0/360 | 27 |

The following p95 values measure fixture admission and generator lateness. Relay lag is additional scheduling delay. Admission is staggered and does not time a full interactive spawn.

| Run | Admission desktop/HTTP | Desktop lag | GL driver lag | Phone lag | Relay lag |
|---|---|---|---|---|---|
| P64 | 1289/1796 | 3 | 1 | 1 | 3 |
| P128 | 948/1204 | 9 | 1 | 1 | 4 |
| P256 | 930/1099 | 38 | 2 | 16 | 22 |
| S64 | 1271/1742 | 3 | 1 | 1 | 3 |
| S128 | 856/999 | 8 | 1 | 1 | 4 |
| S256 | 804/1000 | 38 | 3 | 153 | 24 |

## Owner work

The first table shows p95/max actual directed evaluations or candidates tested per owner window and p95 time for each operation. Rank includes recomputing squared distances and ordering when needed. Probe checks reliable sender inclusion separately. Pickup and collision use the spatial index and can stop early. Repeated comparisons count each time. Independent percentiles and overlapping timings must not be added.

| Run | Rank count | Rank ms | Probe count | Probe ms | Pickup count | Pickup µs | Collision count | Collision µs |
|---|---|---|---|---|---|---|---|---|
| P64 | 4032/4032 | 0.29 | 0/0 | 0.00 | 32/46 | 23.56 | 27/32 | 24.47 |
| P128 | 13286/13411 | 1.23 | 7462/8687 | 0.56 | 41/52 | 28.47 | 35/40 | 43.46 |
| P256 | 33139/33269 | 9.37 | 48717/88334 | 4.94 | 83/131 | 30.55 | 98/260 | 52.77 |
| S64 | 4032/4032 | 0.31 | 0/0 | 0.00 | 39/64 | 22.37 | 32/32 | 33.76 |
| S128 | 13286/13411 | 1.31 | 9067/14310 | 0.87 | 59/125 | 21.22 | 48/84 | 55.26 |
| S256 | 33174/33483 | 10.88 | 57493/85781 | 6.32 | 126/304 | 44.85 | 160/288 | 83.02 |

Each owner window spans four scheduled stripes, nominally 50 ms. Rank is part of refresh. Queue age is the maximum within each window. Both 256 runs exceeded the 35 ms p99 owner work target and even the 50 ms budget. Skips count missed stripes.

| Run | Windows | Plan p95 | Refresh p95 | Queue age p95 | Owner busy p95/99/max | Skips |
|---|---|---|---|---|---|---|
| P64 | 1200 | 0.24 | 0.60 | 0.71 | 2.50/4.22/7.24 | 0 |
| P128 | 1200 | 1.37 | 2.93 | 3.08 | 9.97/18.06/42.73 | 0 |
| P256 | 1200 | 7.15 | 16.08 | 39.51 | 50.09/55.70/63.90 | 5 |
| S64 | 1200 | 0.25 | 0.64 | 0.73 | 2.63/4.99/12.47 | 0 |
| S128 | 1200 | 1.39 | 2.74 | 3.47 | 10.09/22.80/52.66 | 0 |
| S256 | 1199 | 7.77 | 17.87 | 56.13 | 52.21/58.70/72.71 | 7 |

## Earlier saturation and changes

These are separate observations on different hosts. Each hosted column pairs **paced / stress** at 256 with 5,760 actions and 2,160 measured reads per case. Drain values over 15,000 ms are failures even when later settlement succeeded. A disconnect leaves the deadline total and drain unknown. The earlier runs used older trace formats. Only the final six traces are bundled here.

| Revision and workflow | CPU | Late | Refused | Outstanding | Drain ms | Owner busy p95 |
|---|---|---|---|---|---|---|
| [47858951 · 49799003099](https://github.com/jaymsDooku/voxel-one/actions/runs/49799003099) | EPYC 9V74 | 5755 / 5756 | 799 / 567 | 1888 / 3164 | 7418 / 21458 | 57.50 / 59.37 |
| [0b945687 · 49803168132](https://github.com/jaymsDooku/voxel-one/actions/runs/49803168132) | EPYC 7763 | 5759 / unknown | 619 / 640 | 3060 / 3660 | 15315 / disconnected | 58.23 / 61.89 |
| [dfd27738 · 49808069901](https://github.com/jaymsDooku/voxel-one/actions/runs/49808069901) | Xeon 8370C | 5757 / 5755 | 320 / 758 | 3046 / 2212 | 13531 / 8893 | 58.54 / 57.58 |
| [9ffb562f · 49812989641](https://github.com/jaymsDooku/voxel-one/actions/runs/49812989641) | EPYC 9V45 | 247 / 586 | 71 / 365 | 0 / 0 | 0.20 / 0.45 | 50.09 / 52.21 |

Two local 256 paced pilots on a Xeon 8573C with four CPU equivalents, 16 GiB, Java 21 and software GL used 10 s warm-up, 30 s measurement and the same 20 Hz target. Both missed 2,878 of 2,880 deadlines. At `47858951` and `0b945687` respectively, 271 and 187 of 1,080 reads were refused. Settlement took 25.40 and 18.37 seconds. Both exceeded the drain deadline.

* The first hosted version batched ordered detail publication and avoided full ranking for provably excluded reliable senders.
* `0b945687` reused per-receiver order after recomputing distances, checked unchanged dense subscriptions and split pose age by sender. Desktop disconnects interrupted both 128 and 256 stress runs before full settlement. Those traces cannot establish a cause.
* `dfd27738` grouped consecutive chunk acknowledgements already buffered, retained bounded recent deltas for small gaps with snapshot fallback, and added terminal diagnostics. All six cases completed. The earlier driver could apply incoming state without checking pending receipts while waiting for other generators. This could inflate outstanding counts and lateness.
* The final revision includes the receipt observation fix and a required delayed-decision regression. It makes **no further production change** from `dfd27738`. The lower latest counts cannot be attributed to the fix or any particular optimization. Single runs, host differences and competition with the generator limit comparisons.

## Remaining qualification work

The short trials already miss responsiveness and headroom targets. They leave the repeated ten-minute warm-ups and three measurements per case, two-hour steady run, independent load hardware, CPU and NIC headroom, retained heap trends and per-family traffic budgets unverified. The fixture exercises paired drops instead of sustained 1,000 and 10,000 item populations. It omits City and its mobile queries, long-distance convergence, old-world churn, strict movement validation, multiple owners, stalled readers and reconnects, impaired 150 ms networks with jitter and loss, storage pauses, restarts and handoffs. Real reference-client rendering and mobile edit confirmation still need separate tests.
