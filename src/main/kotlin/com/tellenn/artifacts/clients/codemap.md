# src/main/kotlin/com/tellenn/artifacts/clients/

## Responsibility

- Outbound HTTP adapter layer: one thin OkHttp client per Artifacts API resource (`AccountClient`, `BankClient`, `BattleClient`, `CharacterClient`, `CraftingClient`, `EffectClient`, `EventClient`, `GatheringClient`, `GrandExchangeClient`, `ItemClient`, `MapClient`, `MonsterClient`, `MovementClient`, `NpcClient`, `RaidClient`, `ResourceClient`, `ServerStatusClient`, `SimulateClient`, `TaskClient`).
- Owns everything transport: base URL, bearer auth, retries, rate limiting, cooldowns, HTTP status → typed exception mapping, HTTP metrics. Callers only see Kotlin models or `ArtifactsApiException`.
- Holds no business rules — durations, quantities and decisions live in `services/` and `jobs/`.

## Design

- Template Method: `abstract class BaseArtifactsClient(deps: BaseClientDependencies)` (`@Component`) exposes `sendGetRequest(path, retried, rateLimitAttempt, cooldownAttempt)` and `sendPostRequest(path, body, retried, rateLimitAttempt, cooldownAttempt)`; subclasses are Spring beans and only build paths/payloads. Every retry path forwards the full budget state.
- `BaseClientDependencies` (`@Component`) is a constructor parameter object: `ClientErrorService`, `ws.MessageService`, `TimeUtils`, `ClientMetrics`, `@param:Value("\${artifacts.api.url}") url`, `@param:Value("\${artifacts.api.key}") key`. No field injection anywhere.
- Every client bean builds its own `OkHttpClient` through `buildArtifactsHttpClient()`: 30 s connect/read/write, `retryOnConnectionFailure(false)` — silent OkHttp replay of non-idempotent POSTs caused 492/490/478 cascades after the daily UTC reset.
- Every client owns a `jacksonObjectMapper()` + `JavaTimeModule` as `objectMapper`; deserialization is hand-written per method (`readValue<ArtifactsResponseBody<T>>(...)` in `use {}`, `response.body!!`), there is no generic typed helper.
- Pre-emptive cooldown is one `companion object` `ConcurrentHashMap<String, Instant>` shared by all client beans; `waitForCooldown(name)` sleeps until the deadline parsed from `cooldown_expiration`.
- `ClientMetrics.executeTimed` times only the HTTP call (Micrometer `Timer` `artifacts.api.request`, tags `client`/`method`/`uri`/`status`); `normalizePath` collapses ids, `{code}` segments and the five hard-coded character names to keep tag cardinality bounded.
- `SimulationRateLimiter` proactively enforces ≥ 1 100 ms between `/simulation/fight` calls via an atomic slot reservation (pure `reserveSimulationSlot`), complementing the reactive 429 back-off.
- `mapResponseCodeToException` switches on `ErrorCodes` constants to ~60 typed `ArtifactsApiException` subclasses; the `else` branch degrades to `ArtifactsApiException(code, message)`.
- Adding a client: `@Component class XClient(deps: BaseClientDependencies) : BaseArtifactsClient(deps)`, one method per endpoint calling `waitForCooldown` then `send*Request`, plus envelope/payload types in `responses/`.
- Retry budgets are all bounded and propagated: `COOLDOWN_MAX_RETRIES = 3` (499), `RATE_LIMIT_MAX_RETRIES = 5` (429), one retry (502, GET only). `checkRateLimit` and the 429/499/502 branches forward `retried`, `rateLimitAttempt` and `cooldownAttempt` so no counter restarts after a wait.
- Remaining deviation: payload shape is chosen per call site (object vs raw JSON string). `/action/delete` was the only array-wrapped payload and is now fixed — never re-wrap a payload in an array (the API answers 422).

## Flow

- Example `BankClient.withdrawItems(name, items)`: `waitForCooldown(name)` → `objectMapper.writeValueAsString(items)` → `sendPostRequest("/my/$name/action/bank/withdraw/item", body)`.
- `sendPostRequest` trims the body, sets `Authorization: Bearer $key`, and executes the call inside `clientMetrics.executeTimed(clientType, "POST", path)`.
- `checkRateLimit` runs for `hour`, then `minute`, then `second`: if `x-ratelimit-remaining-*` is `0`, it sleeps until `x-ratelimit-reset-*` and replays the request.
- Failure order: `499` (`CHARACTER_IN_COOLDOWN`) → `handle499Cooldown` parses `"N seconds remaining"` (floor `COOLDOWN_MIN_DELAY_MS = 1 000L` when absent), sleeps and retries up to 3 times, restoring the interrupt flag and rethrowing on `InterruptedException`; `502` → a single retry on GET only (POST is never replayed: the action may already have been applied); `429` → up to `RATE_LIMIT_MAX_RETRIES = 5` sleeps of `rateLimitRetryDelayMillis` (1 s → 5 s); anything else → `mapResponseCodeToException` raised from `logAndThrowError`.
- `logAndThrowError` reports to `ClientErrorService.logError` (endpoint, method, status, response body, stacktrace) and rethrows the typed exception. It performs **no HTTP call**: an earlier version fetched `GET /characters/{name}` for context and recursed into itself on failure (StackOverflowError on any API outage).
- Success path: body read once as `String`, `handleCooldown` regexes character name + `cooldown_expiration` into the shared map, `handleCharacter` pushes the raw character JSON to `MessageService.sendCharacterMessage` (WebSocket), then the `Response` is rebuilt around the same bytes for the caller.

## Integration

- Consumed by nearly every service (`BankService`, `TaskService`, `MovementService`, `BattleService`, `GrandExchangeService`, `EquipmentService`, `GatheringService`, `RaidService`, `MerchantService`, sync services via `utils/PaginatedSyncUtils`), which are themselves called by `jobs/*`.
- `WebSocketService` calls `AccountClient.getCharacter` directly; controllers (`BattleSimulatorController`, `CharacterController`) reach the API only through services.
- Depends on OkHttp, Jackson Kotlin module, Micrometer `MeterRegistry`, and internal `services.ClientErrorService`, `services.ws.MessageService`, `utils.TimeUtils`, `config.CharacterConfig` (hard-coded character list reused for cooldown parsing, metric normalization and error context), `exceptions/ErrorCodes`.
- Covered by `BaseArtifactsClientHttpConfigTest`, `ClientMetricsTest`, `RateLimitRetryTest`, `SimulationRateLimiterTest`.
