# src/main/kotlin/com/tellenn/artifacts/db/documents/

## Responsibility

MongoDB document mapping layer: `@Document`-annotated `data class`es describing the
persisted shape of the game referential (items, maps, monsters, effects, resources, raids)
plus the two operational collections (`bankItems`, `gathering_tasks`). Each document owns its
model ⇄ document conversion in a `companion object` (`fromItemDetails`, `toRaid`, ...).
No business logic, no repository access.

## Design

Collections (exact names):

| Collection | Document class | `@Id` | Notes |
|---|---|---|---|
| `bankItems` | `BankItemDocument` | `code` | mutable `var quantity`, denormalized item snapshot |
| `clientErrors` | `ClientErrorDocument` | generated `ObjectId().toString()` | debugging log, `timestamp: Instant` |
| `craftedItems` | `CraftedItemDocument` | `code` | immutable `val quantity` |
| `effects` | `EffectDocument` | `code` | Jackson `@JsonProperty` mixed into a Mongo doc |
| `gathering_tasks` | `GatheringTaskDocument` | `materialCode` | shared work pool, nested `List<SliceReservation>` |
| `raids` | `RaidDocument` | `code` | static definition only; live status stays in API |
| `resources` | `ResourceDocument` | `code` | nested `ResourceDropDocument` (separate persisted shape) |
| `server_versions` | `ServerVersionDocument` | `"server_version"` singleton | `version` + `lastSyncTime` |

Implicit collections (no `@Document`, no `@Id`) — Spring Data falls back to the uncapitalized
class name: `itemDetails` (`models/ItemDetails.kt`), `mapData` (`models/MapData.kt`),
`monsterData` (`models/MonsterData.kt`). `transition_mappers` is the exception: `TransitionMapper`
lives in `models/` but does declare `@Document(collection = "transition_mappers")` and `@Id`.

Patterns:
- **Denormalization**: `BankItemDocument` duplicates `ItemDetails` fields (+`quantity`) to avoid a join.
- **Snapshot fields**: `GatheringTaskDocument.bankQuantityAtPost` is informational only; the
  published shortfall is already net of bank stock.
- **Reservation embedding**: reservations are an embedded array, not a separate collection, so a
  slice can be claimed in a single `findAndModify` on the task.
- **Static/dynamic split**: `RaidDocument` deliberately omits status/instances/next start.
- **No index annotation anywhere**: no `@Indexed`, `@CompoundIndex`, `@TextIndexed` in the module.
- **No DB-level TTL**: staleness of `gathering_tasks` is handled in application code
  (`deleteStaleTasks`, 24h), not via a TTL index.

## Flow

Sync services populate documents wholesale: `deleteAll()` then `saveAll(...)` (items, effects,
monsters, raids, resources, transition mappers), so writes are replace-the-world, never delta.
`BankItemDocument` is written by `insert` after a `deleteAll`, and mutated one-by-one by
`BankService` (`save`/`delete`) on bank/recycle events. `ClientErrorDocument` is append-only.

## Integration

Consumed by `db/repositories/*` (persistence) and produced by `services/sync/*`
(`ItemSyncService`, `EffectSyncService`, `MonsterSyncService`, `RaidSyncService`,
`ResourceSyncService`, `BankItemSyncService`, `TransitionMapperSyncService`).
`GatheringTaskDocument` is central to the crafter ⇄ gatherer pool:
`services/GatheringTaskService` (read/write) and `services/GatheringWorkerService` (read).
Mapping caveat: documents carry **no Jackson annotations** except `EffectDocument`, so the
persisted field names are the Kotlin property names — renaming one silently orphans data.
