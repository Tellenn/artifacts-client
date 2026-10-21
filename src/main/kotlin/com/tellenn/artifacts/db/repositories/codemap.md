# src/main/kotlin/com/tellenn/artifacts/db/repositories/

## Responsibility

Spring Data Mongo data access: derived-query interfaces, plus two `MongoTemplate` custom
implementations for operations query derivation cannot express atomically
(`GatheringTaskRepositoryImpl`, `CraftedItemRepositoryImpl`). No business rules beyond
atomicity preconditions.

## Design

`MongoRepository<T, ID>` for every persisted type, in two families:

- **Documents** (`db/documents`): `BankItemRepository`, `ClientErrorRepository`,
  `CraftedItemRepository`, `EffectRepository`, `GatheringTaskRepository`, `RaidRepository`,
  `ResourceRepository`, `ServerVersionRepository`.
- **Models persisted as-is**: `ItemRepository` (`ItemDetails`), `MapRepository` (`MapData`),
  `MonsterRepository` (`MonsterData`), `TransitionMapperRepository` (`TransitionMapper`).

Custom impls follow `XxxRepositoryCustom` + `XxxRepositoryImpl` (auto-detected by Spring Data),
`@Component` with `@Autowired lateinit var mongoTemplate` — field injection, unlike the
constructor injection used elsewhere. `CraftedItemRepositoryImpl.save` shadows
`MongoRepository.save` for every save and is meant to accumulate quantities, but it queries
`Criteria.where("code")` while `CraftedItemDocument` maps `code` as `_id`: the "already exists"
branch is dead code, and `CrafterJob` compensates with a `findById` round trip.

`GatheringTaskRepositoryImpl` — the only concurrency-critical code of the module:
- `reserveSlice`: optimistic read → `findAndModify` guarded by `remaining >= granted`, `$inc
  remaining -granted`, `$push reservations`; `MAX_RETRIES = 5` then `null` (silent failure,
  indistinguishable from "nothing left").
- `reportProduced` / `releaseSlice`: `$inc` + `$pull` the reservation; `reportProduced` then
  issues a **separate** `remove` when `producedQuantity >= targetQuantity`.
- `upsertTarget`: aggregation-pipeline update (`$set` with `$max`/`$ifNull`/`$subtract`) +
  `upsert(true)` — raising a target grows `remaining` only by the delta.
- `absorbExternalProduction`: pipeline `$add` + `$max(0, remaining - amount)`, then separate
  `remove` when covered.
- `deleteStaleTasks`: `{reservations.0: {$exists:false}}` AND (`lastPostedAt < cutoff` OR legacy
  `createdAt < cutoff`).
- `releaseOrphanedReservations`: `find` old-reservation tasks, then per-reservation `updateFirst`.

## Flow

Atomic (one round trip): `reserveSlice` (guarded `findAndModify`), the `$inc`/`$pull` parts of
`reportProduced`/`releaseSlice`, `upsertTarget`, `absorbExternalProduction`.

Read-modify-write / multi-step, with no transaction protecting them (the Mongo target is a
standalone server, so `@Transactional` in `BankItemSyncService` guarantees nothing):
`reserveSlice` retry loop, `releaseOrphanedReservations`, both `remove`-after-update paths,
`BankService` (`findByCode` → mutate → `save`/`insert`), `CrafterJob` (`findById` → `copy` →
`save`), `CraftedItemRepositoryImpl`.

Indexes: **none declared** — no `@Indexed`/`@CompoundIndex`/`@TextIndexed`, no `IndexOperations`,
no migration script. Every query is a collection scan, notably `reservations.reservedAt` (orphan
sweep every 60s), `bankItems.effects.code`, `resources.drops.code`,
`transition_mappers.sourceMapData.region`, the sort in `findBySkillInAndRemainingGreaterThan`, and
the regex/level filters behind paging.

Rough edges: `MapRepository.findByCellType`/`findByCellContentType` query `cells.*`, a field
`MapData` does not have (it is `interactions.*`); `findByDynamicQuery` is `@Query("{}")`;
`findByIdEquals` duplicates `findById`; several getters are declared non-null while Mongo can
return `null` (`ItemRepository.findByCode`, `ResourceRepository.findByCode`,
`MonsterRepository.findByCode`).

## Integration

`ItemRepository` — `ItemService`, `BankService`, `EquipmentService`, `EventService`,
`TeleportService`, `UniqueArtifactService`, `CombatEffectResolver`, `CrafterJob`, `AlchemistJob`,
`ItemController`, `ItemSyncService`. `BankItemRepository` — `BankService`, `TeleportService`,
`BankItemSyncService`. `GatheringTaskRepository` — `GatheringTaskService` → `GatheringService`,
`GatheringWorkerService`, `GatheringTaskController`. `MapRepository` — `MapSyncService`,
`TransitionMapperSyncService`; `TransitionMapperRepository` — `MapService` + same sync service.
`MonsterRepository` — `MonsterService`, `MonteCarloRunner`, `MonsterSyncService`.
`ResourceRepository` — `ResourceService`, `AchievementService`, `ResourceSyncService`.
`RaidRepository`/`EffectRepository`/`ServerVersionRepository`/`ClientErrorRepository` — resp.
`RaidService`+`RaidSyncService`, `EffectSyncService`, `ServerVersionService`,
`ClientErrorService`. `CraftedItemRepository` — only `CrafterJob`.
