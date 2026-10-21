# com.tellenn.artifacts — root package (bootstrap)

## Responsibility

Two files only: the Spring Boot entry point plus the global `AppConfig` object, and
`MainRuntime`, the `ApplicationRunner` that performs the whole startup sequence
(server check, referential sync, WebSocket connection, character threads).

## Design

- `TellennArtifactsClientApplication.kt:12` — `@SpringBootApplication` with
  `@EnableScheduling` (`:9`, drives `GatheringTaskService` sweeps and
  `StatusScheduleService`) and `@ConfigurationPropertiesScan` (`:10`).
  `main` (`:19`) is a thin `runApplication<TellennArtifactsClientApplication>(*args)`.
- `AppConfig` (`:15-17`) — plain `object` with `var maxLevel: Int = 0`. Mutable global state,
  written once by `MainRuntime` (`:66`) and read by jobs and `EquipmentService:617`.
  Not a bean, not testable in isolation, invisible to Spring injection.
- `MainRuntime.kt:34` — `@Component` `ApplicationRunner`, 15 constructor-injected
  collaborators (client, `ObjectMapper`, `TimeUtils`, 9 sync services, `WebSocketService`,
  `ThreadService`). Field `log` from `LogManager` (`:52`) shadows the Lombok `@Slf4j`
  (`:32`) logger — both are declared, only the Log4j2 one is used.
- `fetchServerStatusUntilAvailable()` (`:149`) is a blocking retry loop: any
  `ArtifactsApiException` other than `502` is rethrown (`:154`); `502` and a
  `JsonParseException` (maintenance HTML page, `:157`) both sleep 1 minute
  (`SERVER_RETRY_DELAY_MS`, `:56`) and retry forever.
- `startCharacterThreads` (`:172`) skips characters that already have a live thread
  (`threadService.hasCharacterThread`, `:178`) and retries once after 1 s on failure (`:189-193`).
- `@PreDestroy cleanup()` (`:205`): `threadService.stopAllThreads()` (`:210`) **then**
  `webSocketService.shutdown()` (`:213`) — threads first, transport second.

## Flow — actual boot order (`MainRuntime.run`, `:59-143`)

1. `:61` `fetchServerStatusUntilAvailable()` → `ServerStatusClient.getServerStatus().data`
   (blocking until the server answers; 502/HTML tolerated indefinitely).
2. `:62` `timeSync.syncWithServerTime(serverStatus.serverTime)` — freeze the clock offset.
3. `:66` `AppConfig.maxLevel = serverStatus.maxLevel` (after a JSON dump of the status, `:65`).
4. `:71` `serverVersionService.isSyncNeeded(serverStatus)` — compares
   `serverStatus.version` with the stored `ServerVersionDocument`.
5. If needed (`:73-113`): items `:77` → maps `:82` → transitions `:87` → monsters `:92` →
   effects `:97` → resources `:102` → raids `:107`, each followed by `sleep(1000)`, then
   `:112` `serverVersionService.updateServerVersion(serverStatus)` — the version is persisted
   **only after every sync succeeded**.
6. If not needed (`:114-122`): log "skipping syncs", then
   `raidSyncService.syncRaidsIfEmpty()` (`:118`) — raids were added after the version gate
   was introduced, so an empty raid cache is backfilled independently. This is the only
   collection that bypasses the gate.
7. `:127` `bankItemSyncService.syncAllItems()` — **always**, outside the version gate.
8. `:133` `webSocketService.connect()`; failure is logged as error (`:137`) but does **not**
   abort startup.
9. `:141` `startCharacterThreads(characterSyncService.syncPredefinedCharacters())` — characters
   are fetched from the API before threads are spawned, so one per `CharacterConfig`.
10. Shutdown: `@PreDestroy` → stop threads → close WebSocket.

## Integration

- Everything downstream is reached through this class: it is the only caller of the
  referential sync services and of `WebSocketService.connect()`.
- `ThreadService` is the boundary to the autonomous layer (`jobs/`); `MainRuntime` never
  touches a job directly.
- **Circular dependency (real):** `ThreadService` ↔ jobs ↔ `BossFightService` /
  `MerchantOrderService` / `GrandExchangeOrderService` → `ThreadService`, broken by
  `@param:Lazy` on the five jobs inside `ThreadService`. `MainRuntime` sits outside the
  cycle, so it injects `ThreadService` normally.
- `AppConfig.maxLevel` is a mutable global read by `jobs/GenericJob`, `jobs/*Job` and
  `services/EquipmentService`; setting it before thread start (`:66`) is a hard ordering
  requirement — starting threads earlier leaves every level branch at `0`.
