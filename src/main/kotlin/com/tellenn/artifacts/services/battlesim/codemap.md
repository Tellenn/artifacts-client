# src/main/kotlin/com/tellenn/artifacts/services/battlesim/

## Responsibility

Combat simulation for Artifacts MMO, behind a single public facade: `BattleSimulatorService`.
Two independent strategies coexist there — a **remote** simulation delegated to the game API
(`/simulation/fight`, ~1 req/s) and a **local** turn-by-turn Monte-Carlo engine
(`MonteCarloRunner` + `FightEngine`) with no network call and no quota. The package holds no
persistence, no threads and no scheduling: it is a pure computation service consumed by jobs,
battle decisions and the HTTP controller.

## Design

- `BattleSimulatorService` (`@Service`) depends on `SimulateClient`, `AccountClient` and
  `MonteCarloRunner`. It is stateless and holds no cache — the `WinnabilityKey` TTL cache lives in
  `BattleService`, not here.
- API surface, each with a single-character overload that just does `listOf(character)`:
  `simulateWithApi(monsterCode, character|characters): ArtifactsResponseBody<SimulationResult>`,
  `simulateWithCharacterName(monsterCode, characterName)` (`AccountClient.getCharacter` then API),
  `simulateLocally(monsterCode, character|characters, runs = 10, seed: Long? = null): LocalSimulationResult`.
- The two strategies return **different types** (`ArtifactsResponseBody<SimulationResult>` vs
  `LocalSimulationResult`); they are not interchangeable and no adapter normalises them.
- Rate limiting, `429` retries and cooldown are **not** handled here: they belong to
  `clients/BaseArtifactsClient`. The facade only documents that callers must limit API calls.
- Sub-packages form a layered stack, each with its own codemap: `engine/` (`FightEngine`,
  `DamageCalculator`, `Combatant`, `MonteCarloRunner`), `effects/` (`EffectHandler` +
  `EffectRegistry`), `loadout/` (`CombatEffectResolver`), `model/` (`ActiveEffect`, `FightContext`,
  `FightOutcome`, `DamageBreakdown`, `LocalSimulationResult`). `engine ↔ effects` reference each
  other directly; `model/` is neutral except `FightContext`, which holds `Combatant`s.

## Flow

1. A caller resolves an `ArtifactsCharacter` (current or best-equipped copy) and a `monsterCode`.
2. `simulateWithApi` → `SimulateClient.simulate(characters, monsterCode)` → remote payload used as
   `data.winrate` / `data.losses`. The payload is never wrapped in an array (API returns `422`).
3. `simulateLocally` → `MonteCarloRunner.run(...)`: `CombatEffectResolver.resolve` per character
   (once) → `Combatant.fromCharacter` / `Combatant.fromMonster` per run → `FightEngine.run` →
   `FightOutcome` → aggregation into `LocalSimulationResult` (`wins`, `losses`, `winrate` %, `avgTurns`).
4. Known callers of `BattleSimulatorService`:
   - `controller/BattleSimulatorController` — `POST /simulate/{characterName}` (API) and
     `POST /simulate/local/{characterName}` (local, `runs` default 100, `includeLogs` strips logs).
   - `services/BattleService.computeFightWinnable` — API simulation, threshold `MAX_SIMULATED_LOSSES = 1`.
   - `services/EquipmentService` — API simulation (`isWinnableWithSimulation`), same threshold.
   - `services/TaskService` — API simulation for monster tasks (`losses > 1` ⇒ abort).
   - `services/BossFightService` — API simulation, requires `winrate == 100`.
   - `services/WebSocketService` — API simulation to expose a winrate to the UI.
   In production only `simulateWithApi` is used; `simulateLocally` is reachable through HTTP only.

## Integration

- Depends on: `clients/SimulateClient`, `clients/AccountClient`, `clients/responses/{ArtifactsResponseBody,SimulationResult}`,
  `db/repositories/{MonsterRepository,ItemRepository}` (read-only), `models/{ArtifactsCharacter,MonsterData,ItemDetails}`.
- Consumed by: `services/{BattleService,EquipmentService,TaskService,BossFightService,WebSocketService}`,
  `controller/BattleSimulatorController`.
- Tests under `src/test/kotlin/com/tellenn/artifacts/services/battlesim/`: `ApiComparisonTest`
  (deterministic fight), `EffectCoverageTest` (snapshot vs registry vs resolver allowlist).

- Suspect: the default `runs` differs between layers — `simulateLocally` defaults to `10` while the
  controller defaults to `100`, so `winrate` (integer percent) is computed on different sample sizes
  and `10` runs gives 10-point granularity against a `losses <= 1` style threshold.
