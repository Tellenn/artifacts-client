# src/main/kotlin/com/tellenn/artifacts/services/

## Responsibility

Service layer: the bot's business logic — movement, banking, crafting, gathering, combat,
raids, quests and the Grand Exchange. Controllers stay thin, jobs decide *what* to do next,
and services own *how* it is done (API sequences, cache maintenance, reservations, exceptions).
`battlesim/`, `sync/` and `ws/` are documented in their own codemaps.

## Design

Domain split (one class = one concern):

- **Character**: `CharacterService` (`rest` with healing-item consumption, `equip`/`unequip`,
  `isInventoryFull` with a 5-slot margin, `has`, `destroyAllOfOne`), `CharacterContextService`
  (two `ConcurrentHashMap`s: `objectives` + fine-grained `steps`, merged by `getAllObjectives`).
- **Movement/geography**: `MovementService` (`moveCharacterToCell`, `walkToCell`,
  `transitionsFromRegions`, `moveToBank`, `moveToMaster`, `moveToNpc`, `moveToGrandExchange`),
  `TeleportService` (potion search by savings, `MIN_CELLS_SAVED = 3`,
  `PENALTY_PER_TRANSITION = 5`), `MapService` (BFS `findTransitionPath`, cache-first
  `findClosestMap` vs live `findClosestMapFromApi`), `ResourceService`, `MonsterService`.
- **Bank**: `BankService` — per-item/per-character `reservations` of `AtomicInteger`,
  `isInBank` / `availableQuantity` / `quantityInBank` served from Mongo cache,
  `emptyInventory` (keeps one teleport potion per type), `deposit` with cache rollback,
  `withdrawMany` guarded by `inventoryMaxItems` and resynced on 497/598/404.
- **Gathering/crafting**: `GatheringService` (`craftOrGather`, `resolveCraftOrGather`,
  `assertRecipeObtainable`, `craftAndRecycleForLeveling`, `gather`, `recycle`, `tradeNpc`),
  `GatheringTaskService` (shared pool: `postShortfalls`, `produceOpenSlices`, `absorbExternalProduction`,
  scheduled orphan-reservation sweep and stale-task purge), `GatheringWorkerService`
  (`workOpenTasks` → `PoolWorkResult`), `MaterialResponsibility`, `CraftLevelingService`
  (`LevelingChoice` sealed type, `xpPerCraft`, milestone batching, rare-material floors),
  `CraftingProperties` (`rareMaterials`, `reserveFloor`).
- **Items/gear**: `ItemService` (`getInvSizeToCraft`, `getWeightToCraft`, potion queries),
  `EquipmentService` (`equipBestAvailableEquipmentForMonsterInBank`, `equipBestPotionsForFight`,
  `selectBossPotions`/`equipBossPotions` with `BossRole`, `equipBestToolForSkill`).
- **Trading**: `GrandExchangeService` (`shouldBuyFromGC` ROI vs `gold-per-second`, `buyFromGC`),
  `GrandExchangeOrderService` (human missions for trader `Aerith`, sealed `GeMissionResult`),
  `MerchantService` (NPC selling/buying, one-time purchase registry, `listBuyableItems`),
  `MerchantOrderService` (sealed `MerchantMissionResult`, `HUMAN_ORDER` priority).
- **Quests**: `TaskService` (item/monster tasks, `completeMonsterTask` simulation gate,
  reward gacha), `MonsterTaskWorkerService` (`runCycle`, fallback to strongest killable monster).
- **Combat**: `BattleService` (`battle`, `fightToGetItem`, `train`, `battleUntilInvIsFull`,
  `winnabilityCache` keyed by character+level+monster, 5-minute TTL), `BattleSimulatorService`
  (`simulateWithApi` ≈1 req/s vs `simulateLocally` Monte-Carlo `MonteCarloRunner`),
  `BossFightService` (3-character party, atomic `reserveParty`, role-based `prepareParty`,
  `runBossFights`), `RaidService` / `RaidFightService` / `RaidScheduler` (lead time 2 min).
- **Events/ops**: `EventService` (lazy event-monster set), `StatusScheduleService` (rate-limit
  headers), `MissionMetrics`, `CombatMetrics`, `EventMetrics`, `RestartBackoff`,
  `AchievementCacheService` (5-min TTL), `AchievementService`, `UniqueArtifactService`,
  `ClientErrorService`, `WebSocketService` (event-driven interruptions).

Recurring patterns:

- **Reservations**: bank stock reserved before withdrawal (`reserveInBank`, `releaseReservation`,
  `releaseAllReservations` on exception in `craftOrGather`), and gather slices reserved in Mongo
  (`reserveSlice` / `reportProduced` / `releaseSlice`) with an in-process `activeReservations` registry.
- **Caches**: `ConcurrentHashMap` + TTL for winnability and achievements; Mongo cache for bank and maps —
  deliberate, because `/my/bank/items` alone saturated the hourly quota.
- **Simulation before action**: gear/potions are simulated (read-only copies) before moving or withdrawing.
- **Read-only pre-checks, then mission**: `GrandExchangeOrderService` and `MerchantOrderService`
  validate stock/gold first, then hand a lambda to `ThreadService.assignMissionAsync`.

## Flow

1. **Harvest cycle**: `CrafterJob` → `craftAndRecycleForLeveling` → `postLevelingShortfalls` →
   `GatheringTaskService.postShortfalls`; any capable character runs `GatheringWorkerService.workOpenTasks`
   → `produceOpenSlices` (reserve → `gather`/`craftOrGather` → bank → `reportProduced`, release on failure).
   The crafter re-checks `isLevelingBatchReady` before each assemble batch.
2. **Craft cycle**: `craftOrGather(level 0)` → `assertRecipeObtainable` (level, monster presence,
   simulation) → `resolveCraftOrGather` recursion: sub-components consume reserved bank stock,
   then craft / gather / GC buy / NPC buy, always returning to the bank before assembly.
3. **Fight decision**: `isFightForItemWinnable` → `BattleService.isFightWinnable` (cache) →
   `bestEquippedCopyForSimulation` → `simulateWithApi`; if the gear-only run loses, a second run
   with the best bank potions; only then real equipment, travel and `battle()` loops.

## Integration

- **Outbound**: `clients/` through `BaseArtifactsClient` (cooldown, 429/502/499, typed exceptions);
  `db/repositories` for Mongo caches; `sync/BankItemSyncService` for forced resyncs;
  `jobs/` (`GenericJob` subclasses) are the main callers of gathering/quest/craft services.
- **Threading**: `ThreadService` (`executeMissionSync`, `assignMissionAsync`, `reserveCharacter`,
  `MissionPriority.DEFAULT/AUTOMATIC/HUMAN_ORDER`) — no service here starts a thread except
  `RaidScheduler` (own `ScheduledExecutorService`).
- **Inbound**: `BankController`, `CharacterController`, `GrandExchangeController`, `MerchantController`,
  `GatheringTaskController`, `BattleSimulatorController`, `ItemController` delegate to this layer.

## Known risk zones

- Unbounded/recursive loops: `BattleService.battleUntilInvIsFull`, `BattleService.train` (penalty−1 recursion),
  `GatheringService.gather` (`while quantityGathered < quantityToCraft`), `BossFightService.runBossFights`
  (`do … while (done <= quantity)` — off-by-one), `TaskService.completeItemTask`.
- Non-atomic bank cache: `withdrawMany` updates Mongo *after* the API call with only a logged catch;
  `deposit` mutates the cache before the API and rolls back best-effort.
- `BankService.reservations` is in-memory only: a crash loses reservations, and nothing expires them.
- `BossFightService.runBossFights` swallows every `Exception` and returns the leader's state.
- `ItemService.getInvSizeToCraft` / `BankService.canCraftFromBank` recurse without a cycle guard or memoisation.
- `StatusScheduleService` uses `lateinit @Value` fields and a raw `OkHttpClient`, bypassing `BaseArtifactsClient`.
