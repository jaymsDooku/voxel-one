# voxel-sandbox code health

Production Java at `aa3a30c34c21b6c17c38cf0e449d878fe1f393c6`.

| Subsystem | Files | Lines | Classes | Methods | Mean cyclomatic | P95 | Peak | Cognitive sum | High | Duplicate lines |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| arena | 3 | 378 | 10 | 34 | 5.38 | 28 | 37 | 191 | 4 | 0 |
| combat | 17 | 3319 | 79 | 251 | 4.63 | 16 | 28 | 1122 | 8 | 0 |
| duels | 7 | 983 | 22 | 98 | 5.61 | 27 | 45 | 698 | 12 | 29 |
| factions | 11 | 1885 | 38 | 190 | 5.03 | 18 | 78 | 910 | 8 | 22 |
| player | 11 | 1284 | 15 | 107 | 3.2 | 12 | 29 | 350 | 2 | 0 |
| practice | 5 | 924 | 17 | 61 | 5.16 | 19 | 28 | 270 | 3 | 5 |
| survival | 5 | 851 | 7 | 62 | 4.35 | 17 | 28 | 232 | 3 | 0 |
| ui | 2 | 1053 | 3 | 55 | 4.58 | 21 | 29 | 257 | 3 | 0 |
| world | 1 | 219 | 3 | 13 | 8.69 | 35 | 35 | 172 | 3 | 0 |

## Frequently changed files with complex methods

| Method | Subsystem | Cyclomatic | Cognitive | File changes in 90 days |
|---|---|---:|---:|---:|
| [`SurvivalWorld.SurvivalWorld`](../../voxel-sandbox/src/main/java/dev/jayms/net/SurvivalWorld.java#L29) | survival | 28 | 45 | 6 |
| [`SurvivalWorld.relocate`](../../voxel-sandbox/src/main/java/dev/jayms/net/SurvivalWorld.java#L93) | survival | 27 | 23 | 6 |
| [`InventoryHud.key`](../../voxel-sandbox/src/main/java/dev/jayms/ui/InventoryHud.java#L156) | ui | 29 | 31 | 4 |
| [`InventoryHud.renderBook`](../../voxel-sandbox/src/main/java/dev/jayms/ui/InventoryHud.java#L500) | ui | 21 | 29 | 4 |
| [`InventoryHud.renderScaled`](../../voxel-sandbox/src/main/java/dev/jayms/ui/InventoryHud.java#L330) | ui | 13 | 25 | 4 |
| [`HcfSession.submit`](../../voxel-sandbox/src/main/java/dev/jayms/combat/hcf/HcfSession.java#L186) | factions | 78 | 92 | 1 |
| [`PracticeApp.run`](../../voxel-sandbox/src/main/java/dev/jayms/combat/duel/PracticeApp.java#L60) | duels | 45 | 89 | 1 |
| [`InventoryHud.renderDetails`](../../voxel-sandbox/src/main/java/dev/jayms/ui/InventoryHud.java#L697) | ui | 16 | 22 | 4 |
| [`SurvivalWorld.tick`](../../voxel-sandbox/src/main/java/dev/jayms/net/SurvivalWorld.java#L185) | survival | 8 | 13 | 6 |
| [`Crafting.validateCatalog`](../../voxel-sandbox/src/main/java/dev/jayms/net/Crafting.java#L101) | survival | 21 | 24 | 3 |
| [`SurvivalWorld.edit`](../../voxel-sandbox/src/main/java/dev/jayms/net/SurvivalWorld.java#L127) | survival | 11 | 12 | 6 |
| [`PracticeView.renderHcf`](../../voxel-sandbox/src/main/java/dev/jayms/combat/duel/PracticeView.java#L86) | duels | 44 | 70 | 1 |
| [`DenseDistrict.building`](../../voxel-sandbox/src/main/java/dev/jayms/DenseDistrict.java#L60) | world | 35 | 62 | 1 |
| [`InventoryHud.activate`](../../voxel-sandbox/src/main/java/dev/jayms/ui/InventoryHud.java#L859) | ui | 24 | 15 | 4 |
| [`DuelServer.step`](../../voxel-sandbox/src/main/java/dev/jayms/combat/duel/DuelServer.java#L118) | duels | 24 | 59 | 1 |

## Highest cognitive complexity

| Method | Subsystem | Cyclomatic | Cognitive | File changes in 90 days |
|---|---|---:|---:|---:|
| [`HcfSession.submit`](../../voxel-sandbox/src/main/java/dev/jayms/combat/hcf/HcfSession.java#L186) | factions | 78 | 92 | 1 |
| [`PracticeApp.run`](../../voxel-sandbox/src/main/java/dev/jayms/combat/duel/PracticeApp.java#L60) | duels | 45 | 89 | 1 |
| [`PracticeView.renderHcf`](../../voxel-sandbox/src/main/java/dev/jayms/combat/duel/PracticeView.java#L86) | duels | 44 | 70 | 1 |
| [`DenseDistrict.building`](../../voxel-sandbox/src/main/java/dev/jayms/DenseDistrict.java#L60) | world | 35 | 62 | 1 |
| [`PracticeGame.bind`](../../voxel-sandbox/src/main/java/dev/jayms/combat/client/PracticeGame.java#L261) | combat | 2 | 60 | 0 |
| [`DuelServer.step`](../../voxel-sandbox/src/main/java/dev/jayms/combat/duel/DuelServer.java#L118) | duels | 24 | 59 | 1 |
| [`DuelSession.step`](../../voxel-sandbox/src/main/java/dev/jayms/combat/duel/DuelSession.java#L136) | duels | 31 | 55 | 1 |
| [`DenseDistrict.build`](../../voxel-sandbox/src/main/java/dev/jayms/DenseDistrict.java#L36) | world | 24 | 53 | 1 |
| [`BasaltCourtyard.blockAt`](../../voxel-sandbox/src/main/java/dev/jayms/combat/arena/BasaltCourtyard.java#L76) | arena | 37 | 51 | 1 |
| [`SurvivalWorld.SurvivalWorld`](../../voxel-sandbox/src/main/java/dev/jayms/net/SurvivalWorld.java#L29) | survival | 28 | 45 | 6 |
| [`Player.step`](../../voxel-sandbox/src/main/java/dev/jayms/player/Player.java#L198) | player | 29 | 44 | 1 |
| [`HcfApp.run`](../../voxel-sandbox/src/main/java/dev/jayms/combat/hcf/HcfApp.java#L49) | factions | 26 | 43 | 1 |
| [`PracticeView.render`](../../voxel-sandbox/src/main/java/dev/jayms/combat/duel/PracticeView.java#L47) | duels | 25 | 40 | 1 |
| [`DuelClient.connect`](../../voxel-sandbox/src/main/java/dev/jayms/combat/duel/DuelClient.java#L28) | duels | 7 | 39 | 1 |
| [`DuelSession.submit`](../../voxel-sandbox/src/main/java/dev/jayms/combat/duel/DuelSession.java#L82) | duels | 34 | 39 | 1 |

Ranked by cognitive complexity × file changes, then by cognitive complexity alone. See [metric definitions](../README.md).
