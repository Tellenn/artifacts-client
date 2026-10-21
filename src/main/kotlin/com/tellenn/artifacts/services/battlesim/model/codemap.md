# src/main/kotlin/com/tellenn/artifacts/services/battlesim/model/

## Responsibility

Shared, dependency-free data types of the simulator: the effect payload, the per-run fight context,
the damage vector, the per-fight result and the aggregated Monte-Carlo result. This package is the
neutral ground that lets `engine/` and `effects/` reference each other without `engine/` owning the
contract — it deliberately imports nothing from `engine/` except `Combatant` (in `FightContext`).

## Design

- `ActiveEffect(code: String, value: Int)` — `data class`, immutable, the only bridge between
  `loadout/` and `effects/`. `value` is a percentage or a flat amount depending on the code; the
  type does not encode which.
- `HealPotion(code: String, healPerUse: Int, var remaining: Int)` — plain **mutable** class (not a
  data class), decremented by `FightEngine.consumePotion`. `fun HealPotion.copyFresh(): HealPotion`
  is a top-level extension used once per Monte-Carlo run so the mutable `remaining` does not leak
  between runs.
- `FightContext(log: MutableList<String>, rng: Random)` — mutable run context:
  - `var turn: Int` (current round, set by `FightEngine`), `lateinit var characters: List<Combatant>`,
    `lateinit var monsters: List<Combatant>`.
  - Navigation helpers resolve sides by the `isMonster` flag, not by list identity:
    `sideOf(c)`, `allies(of)` (excludes self via `!==`, filters `isAlive`),
    `enemies(of)` (filters `isAlive`).
  - `log` is the only mutable output channel handlers use (poison/burn lines).
- `DamageBreakdown(fire, earth, water, air)` — `data class` with defaulted zeros, derived
  `val total` and `fun crit(): DamageBreakdown` multiplying each element by `1.5` and rounding
  per element.
- `FightOutcome(charactersWin, turns, finalHp: Map<String, Int>, logs: List<String>)` — one
  simulated fight; `finalHp` is keyed by combatant `name` (monster keyed by its `code`).
- `LocalSimulationResult(wins, losses, winrate: Int, avgTurns: Double, results: List<FightOutcome>)`
  — aggregate of N runs; `winrate` is an **integer percentage**, `avgTurns` a `Double`.
- No Spring, no Jackson annotations: these types are serialised by Spring's default Jackson setup
  when returned directly by `BattleSimulatorController.simulateLocally`.

## Flow

1. `loadout/CombatEffectResolver` produces `ActiveEffect`s → stored in `Combatant.effects`.
2. `FightEngine.run` creates a `FightContext`, fills `characters`/`monsters` and `turn`, appends to
   `log`; handlers read `ctx.turn`, `ctx.enemies/allies` and the shared `ctx.rng`.
3. `DamageCalculator.computeHit` returns a `DamageBreakdown`; handlers return transformed copies
   through `modifyIncomingDamage`; `DamageBreakdown.total` is what is subtracted from `hp`.
4. `FightEngine` returns a `FightOutcome`; `MonteCarloRunner` folds the list into a
   `LocalSimulationResult`; the controller optionally strips `logs`
   (`copy(results = results.map { it.copy(logs = emptyList()) }))`).

## Integration

- Referenced by every battlesim sub-package: `engine/{FightEngine,Combatant,DamageCalculator,MonteCarloRunner}`,
  `effects/EffectHandler`, `effects/handlers/*`, `loadout/CombatEffectResolver`.
- Exposed outside the module by `BattleSimulatorController` (`LocalSimulationResult` as response
  body) and observed by `BattleSimulatorService.simulateLocally`.
- Tests: `model/DamageBreakdownTest`, plus assertions on `FightOutcome`/`LocalSimulationResult` in
  `engine/{FightEngineTest,MonteCarloRunnerTest}` and `ApiComparisonTest`.

- Suspect: `DamageBreakdown.crit()` hard-codes the `1.5` multiplier and rounds **per element**, so
  the critical `total` is the sum of four roundings and no longer exactly `1.5 × total`; likewise
  `FightContext.characters`/`monsters` are `lateinit var`, so any handler invoked before
  `FightEngine` assigns them throws `UninitializedPropertyAccessException` instead of a domain error.
