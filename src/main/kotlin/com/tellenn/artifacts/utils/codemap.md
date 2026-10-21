# utils — pure helpers shared across the app

## Responsibility

Small, dependency-light utilities: server time offset, paginated sync skeleton, duration
formatting, and a standalone launcher. No business logic, no persistence, no HTTP.

## Design

- `TimeUtils.kt:9` — `@Component` holding a mutable `offset: Duration` (`:11`).
  `syncWithServerTime(serverTime)` (`:18`) computes `Duration.between(Instant.now(), serverTime)`;
  `now()` (`:23`) returns `Instant.now().plus(offset)`. Also exposed as `currentOffset` (`:13`).
  Not thread-safe by construction, but written once at boot and read-only afterwards.
- `PaginatedSyncUtils.kt:7` — Kotlin `object`, two generic entry points:
  - `syncAll(logger, label, pageSize, clearFn, fetchPage, persistFn)` (`:12`) — `collectAll` first
    (every page in memory), then `clearFn()`, then `persistFn(all)`. Nothing is cleared while pages
    are still being fetched.
  - `collectAll(logger, label, pageSize, fetchPage)` (`:43`) — fetches page 1..N, accumulates in memory.
  - `DEFAULT_PAGE_SIZE = 50` (`:10`). Both loops rethrow on failure (and restore the interrupt flag on
    `InterruptedException`) instead of `break`ing, so a partial sync can no longer be persisted or
    mistaken for a small dataset.
- `DurationFormat.kt:10` — extension `Duration.toHumanReadable()`, builds day/hour/minute/second
  parts then keeps the **two most significant** ones (`parts.take(2)`), `"0s"` for empty/zero.
- `ItemSyncUtil.kt:10` — `object` with a `@JvmStatic main` (`:18`) booting the Spring app with
  the additional profile `item-sync` (`:20`) and returning the `ConfigurableApplicationContext`.
  No test coverage, no in-repo caller.

## Flow

- `TimeUtils`: `MainRuntime.run` calls `syncWithServerTime(serverStatus.serverTime)`
  (`MainRuntime.kt:62`) right after the status fetch; every later `now()` is therefore
  server-aligned.
- `PaginatedSyncUtils.syncAll`: clear collection → fetch page → persist page → sleep 500 ms →
  next page, until `currentPage > totalPages`. `pages` comes from the API response
  (`ArtifactsArrayResponseBody`).
- `toHumanReadable`: `Duration` → list of non-zero units in descending order → join first two.
- `ItemSyncUtil.main`: `SpringApplication(...)` → `setAdditionalProfiles("item-sync")` →
  `run(*args)`.

## Integration

- `TimeUtils` is injected into `clients/BaseClientDependencies.kt:13`, consumed by
  `clients/BaseArtifactsClient.kt:90` (cooldown timestamps) and
  `clients/SimulationRateLimiter.kt:27` (simulation slot reservation), plus `MainRuntime`.
  This makes it the app's single clock abstraction — use it rather than `Instant.now()`.
- `PaginatedSyncUtils` is the shared pagination engine for **all** referential syncs:
  `services/sync/{Item,Map,Monster,Effect,Resource,Raid}SyncService`. Each service supplies
  `clearFn` (repository delete) and `persistFn` (repository save), keeping paging out of
  business code.
- `toHumanReadable` has one production caller, `services/RaidScheduler.kt:51`; covered by
  `src/test/kotlin/com/tellenn/artifacts/utils/DurationFormatTest.kt`.
- `ItemSyncUtil` is **dead code by reference**: no caller in `src/`, and the `item-sync`
  profile it promises has no runner class (the profile only appears commented out in
  `application.properties:25`). Its KDoc claims an `ItemSyncRunner` — that class does not exist.
- No circular dependency: `utils` depends on `clients.responses.ArtifactsArrayResponseBody`
  and (in `ItemSyncUtil`) on the root application class, and nothing in `utils` is required
  by `clients` at construction time except the `TimeUtils` bean.
