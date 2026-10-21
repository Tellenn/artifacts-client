# src/main/kotlin/com/tellenn/artifacts/services/sync/

## Responsibility

Refreshes the local MongoDB copy of the game referential (items, maps, transitions, monsters, effects,
resources, raids) at boot and guarantees the configured characters exist on the server. Startup-only:
no character thread calls these services while playing, except the bank sync re-run on every boot.

## Design

- `ServerVersionService` is the single gate: one document in `server_versions`
  (`id = "server_version"`) holds `version` and `lastSyncTime`. `isSyncNeeded` returns true when the
  document is missing or when `storedVersion != serverStatus.version` (string equality,
  `ServerVersionService.kt:27-50`). No partial/diff sync: a version bump re-downloads everything.
- Paginated services wrap `PaginatedSyncUtils` (in `utils/`): `Item`, `Monster`, `Effect`, `Resource`,
  `Raid` syncs call `collectAll` (every page in memory) then `clearFn` then `persistFn`, page size 50,
  500 ms between pages.
- `MapSyncService` is not a plain wrapper: it deletes, collects all pages in memory
  (`collectAll`), then rewrites `region` with a BFS over 4-neighbours on the same layer
  (`MapSyncService.kt:45-95`). Spawn `(0, 0, "overworld")` is always region `1`; a neighbour joins a
  region only if `access?.type` matches, so open/blocked/restricted areas form separate components,
  and every map is visited, so none keeps the `-1` sentinel that blocks pathfinding.
- `TransitionMapperSyncService` rebuilds `transition_mappers` from the maps already stored
  (`findAll()` then one `findByMapId` per transition), embedding full source/destination map documents.
  `manualMappers()` (hard-coded keyed portals, `!!` on missing maps) and `getAllMappers()` are dead code.
- `BankItemSyncService` paginates itself (`while (response.pages > response.page)`), collects every page
  into a local list, resolves codes through a one-shot `associateBy { it.code }` map, skips unknown codes
  with a `warn`, then `deleteAll` + `saveAll`. It rethrows on failure: a bank sync never leaves a
  truncated cache behind.
- `CharacterSyncService` touches no collection: it maps `CharacterConfig.getPredefinedCharacters()`
  to `ArtifactsCharacter`, creating missing ones via `AccountClient`, returning an in-memory map
  `Map<CharacterConfig, ArtifactsCharacter>` rebuilt on every call.
- Target collections: `itemDetails`, `mapData`, `monsterData` (default Mongo naming, those models carry
  no `@Document`), `effects`, `resources`, `raids`, `transition_mappers`, `bankItems`, `server_versions`.
  They carry `@param:JsonProperty` on every field (strict JSON names). Sync methods are `@Transactional`,
  but Mongo transactions need a replica set — standalone `mongod` leaves "delete then insert" non-atomic.

## Flow

Boot sequence, driven by `MainRuntime.run` (`MainRuntime.kt:59-143`):

1. `fetchServerStatusUntilAvailable()` retries on 502 / HTML maintenance page (`:149-162`).
2. `serverVersionService.isSyncNeeded(serverStatus)` (`:71`).
3. Version changed branch (`:73-113`): `ItemSyncService` (`:77`) → `sleep(1000)` → `MapSyncService`
   (`:82`) → `TransitionMapperSyncService` (`:87`) → `MonsterSyncService` (`:92`) →
   `EffectSyncService` (`:97`) → `ResourceSyncService` (`:102`) → `RaidSyncService` (`:107`),
   each followed by `sleep(1000)` (rate-limit spacing, not cooldown mechanics).
4. `serverVersionService.updateServerVersion(serverStatus)` last (`:112`) — a crash mid-sequence
   leaves the old version and the next boot redoes everything.
5. Unchanged branch (`:114-122`): only `raidSyncService.syncRaidsIfEmpty()` — backfill for installs
   where `raids` was added after the stored version (`RaidSyncService.kt:24-31`).
6. `bankItemSyncService.syncAllItems()` runs unconditionally (`:127`), then the WebSocket connects.
   Character creation (`characterSyncService.syncPredefinedCharacters()`) is the very last step,
   inlined into `startCharacterThreads` (`:141`).

Pagination (`PaginatedSyncUtils.syncAll`, `PaginatedSyncUtils.kt:12-40`): `collectAll` fetches pages
1..`response.pages` into memory first, then `clearFn()` runs once, then `persistFn(all)`. Nothing is
cleared while pages are still being fetched: an interruption or API error propagates (the interrupt
flag is restored) instead of breaking into a truncated collection that would look "synced" once the
version is bumped. `MapSyncService` follows the same order (collect + BFS enrich, then delete, then
save).

## Integration

- Only `MainRuntime` (an `ApplicationRunner`) calls the sync services. Consumers: `ItemService`,
  `EquipmentService`, `BankService`, `TeleportService`, `UniqueArtifactService`, `AlchemistJob`
  (items), `MapService` + `db.clients.MapMongoClient` (maps, transitions), `MonsterService` +
  `battlesim.engine.MonteCarloRunner` (monsters), `RaidService`, `EventService` (effects/resources).
- `BankItemSyncService` depends on `ItemSyncService` having populated `itemDetails` first — implicit
  ordering, not enforced by types. `CharacterSyncService` output feeds
  `ThreadService.startCharacterThread`: a failed character sync silently means no character thread.
