# Repository Atlas: tellenn-artifacts-client

## Project Responsibility

A Spring Boot / Kotlin client and autonomous bot for the [Artifacts MMO](https://artifactsmmo.com) API.
Five hard-coded characters each run in their own raw `Thread`; they move, gather, craft, fight, trade and
run tasks without human input. The game referential (items, maps, monsters, effects, resources, raids) is
mirrored into MongoDB, a local battle simulator drives fight decisions, and Micrometer/Prometheus +
a STOMP WebSocket expose state.

Not a library: `MainRuntime` starts the whole thing and never returns.

## System Entry Points

- `src/main/kotlin/com/tellenn/artifacts/TellennArtifactsClientApplication.kt` — `@SpringBootApplication`
  (`@EnableScheduling`, `@ConfigurationPropertiesScan`), `main()`, and the mutable global `AppConfig.maxLevel`.
- `src/main/kotlin/com/tellenn/artifacts/MainRuntime.kt` — `ApplicationRunner`: server status → clock sync →
  referential sync (gated by `server_versions`) → bank sync → WebSocket connect → spawn character threads.
- `src/main/kotlin/com/tellenn/artifacts/services/ThreadService.kt` — boundary to the autonomous layer;
  owns thread lifecycle, mission preemption and the anti-duplication invariant.
- `pom.xml`, `src/main/resources/application.properties`, `docker-compose.yml` — build and runtime config.
  Requires JDK 25 (`mvn`; `./mvnw` is broken, see `AGENTS.md`).

## Directory Map (Aggregated)

| Directory | Responsibility Summary | Detailed Map |
|-----------|------------------------|--------------|
| `com/tellenn/artifacts/` | Bootstrap: Spring entry point, global `AppConfig`, `MainRuntime` startup sequence. | [View](src/main/kotlin/com/tellenn/artifacts/codemap.md) |
| `clients/` | Outbound HTTP adapter layer: one OkHttp client per API resource; auth, retries, rate limits, cooldowns, status → typed exception. | [View](src/main/kotlin/com/tellenn/artifacts/clients/codemap.md) |
| `clients/requests/` | Request payload DTOs posted to action endpoints. | [View](src/main/kotlin/com/tellenn/artifacts/clients/requests/codemap.md) |
| `clients/responses/` | Response envelopes and per-action payload types. | [View](src/main/kotlin/com/tellenn/artifacts/clients/responses/codemap.md) |
| `config/` | Spring wiring, hard-coded character roster, security/CORS, WebSocket registration, crafting properties. | [View](src/main/kotlin/com/tellenn/artifacts/config/codemap.md) |
| `controller/` | Inbound HTTP adapters (7 controllers, 10 endpoints) delegating to services. | [View](src/main/kotlin/com/tellenn/artifacts/controller/codemap.md) |
| `db/documents/` | MongoDB documents and the real collection names; denormalisation and embedded reservations. | [View](src/main/kotlin/com/tellenn/artifacts/db/documents/codemap.md) |
| `db/repositories/` | Data access; distinguishes atomic `findAndModify` pipelines from read-modify-write paths. | [View](src/main/kotlin/com/tellenn/artifacts/db/repositories/codemap.md) |
| `db/clients/` | Low-level `MongoTemplate` façades (partly dead code). | [View](src/main/kotlin/com/tellenn/artifacts/db/clients/codemap.md) |
| `db/config/` | Mongo wiring; no indexes, no auditing, no conversions. | [View](src/main/kotlin/com/tellenn/artifacts/db/config/codemap.md) |
| `exceptions/` | Error hierarchy and `ErrorCodes` (API status codes → typed exceptions). | [View](src/main/kotlin/com/tellenn/artifacts/exceptions/codemap.md) |
| `jobs/` | Autonomous character behaviours: `GenericJob` + 5 jobs, `run(characterName)`, singleton-held character state. | [View](src/main/kotlin/com/tellenn/artifacts/jobs/codemap.md) |
| `models/` | API models, mapped explicitly with `@param:JsonProperty`; strict deserialisation. | [View](src/main/kotlin/com/tellenn/artifacts/models/codemap.md) |
| `services/` | Business logic: movement, bank, gathering, crafting, tasks, combat, raids, GE, merchants, metrics. | [View](src/main/kotlin/com/tellenn/artifacts/services/codemap.md) |
| `services/battlesim/` | Local combat simulator (API-backed or Monte Carlo) used by fight decisions. | [View](src/main/kotlin/com/tellenn/artifacts/services/battlesim/codemap.md) |
| `services/battlesim/engine/` | `FightEngine`, `DamageCalculator`, `Combatant`, `MonteCarloRunner`. | [View](src/main/kotlin/com/tellenn/artifacts/services/battlesim/engine/codemap.md) |
| `services/battlesim/effects/` | `EffectHandler` contract and `EffectRegistry` dispatch. | [View](src/main/kotlin/com/tellenn/artifacts/services/battlesim/effects/codemap.md) |
| `services/battlesim/effects/handlers/` | The 27 concrete effect handlers (offense, defense, buff, heal, DoT). | [View](src/main/kotlin/com/tellenn/artifacts/services/battlesim/effects/handlers/codemap.md) |
| `services/battlesim/loadout/` | `CombatEffectResolver`: equipment → active combat effects. | [View](src/main/kotlin/com/tellenn/artifacts/services/battlesim/loadout/codemap.md) |
| `services/battlesim/model/` | `ActiveEffect`, `FightContext`, `FightOutcome`, `DamageBreakdown`, potions. | [View](src/main/kotlin/com/tellenn/artifacts/services/battlesim/model/codemap.md) |
| `services/sync/` | Referential sync into MongoDB, gated by server version; pagination helper. | [View](src/main/kotlin/com/tellenn/artifacts/services/sync/codemap.md) |
| `services/ws/` | STOMP `MessageService` broadcasting character snapshots to `/topic/characters`. | [View](src/main/kotlin/com/tellenn/artifacts/services/ws/codemap.md) |
| `utils/` | Pure Kotlin helpers (time, durations, pagination), no Spring dependency. | [View](src/main/kotlin/com/tellenn/artifacts/utils/codemap.md) |
| `examples/` | Standalone example, not wired into the application. | [View](src/main/kotlin/com/tellenn/artifacts/examples/codemap.md) |

## Startup Flow (summary)

`MainRuntime.run` → `ServerStatusClient.getServerStatus` (blocking retry on 502/HTML) → `TimeUtils.syncWithServerTime`
→ `AppConfig.maxLevel` → `ServerVersionService.isSyncNeeded`
→ if changed: items → maps → transitions → monsters → effects → resources → raids → persist version
→ always: `BankItemSyncService.syncAllItems` → `WebSocketService.connect` → `startCharacterThreads`.
Shutdown (`@PreDestroy`): stop character threads, then close the WebSocket.

## Cross-Cutting Invariants

- **One live thread per character.** `ThreadService.internalStartThread` refuses duplicates; missions set
  `isOnMission` *before* interrupting. Violating this yields `486` + position/inventory desync.
- **Cooldown/retry policy lives only in `BaseArtifactsClient`.** Do not reimplement it per client.
- **Deserialisation is strict.** Unknown server fields fail the whole endpoint (`FAIL_ON_UNKNOWN_PROPERTIES`
  is left on); models declare their JSON names explicitly.
- **`AppConfig.maxLevel` is mutable global state** written once at boot; must be set before threads start.
- **Circular dependency** `ThreadService ↔ jobs ↔ BossFight/Merchant/GE services` is only broken by
  `@param:Lazy` on the five jobs. Any refactor touching that edge must keep it.

> Generated by the codemap skill; `.slim/codemap.json` holds file hashes for incremental updates.
