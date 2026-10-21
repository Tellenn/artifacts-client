# src/main/kotlin/com/tellenn/artifacts/services/battlesim/engine/

## Responsibility

Resolve one fight, turn by turn, entirely in memory: initiative order, start-of-turn damage over
time, elemental damage computation, target selection, potion use, and aggregation of N independent
runs into a winrate. No network, no persistence — the only I/O is a `MonsterRepository` lookup in
`MonteCarloRunner`.

## Design

- `Combatant` — mutable per-run state, **not** a data class. Two factories: `fromMonster` (sets
  `isMonster = true`, `dmgGlobal = 0`, all per-element `dmg*` at 0 — monster damage comes only from
  `attack*` — `threat = 0`, effects mapped to `ActiveEffect`) and `fromCharacter` (starts at
  `hp = maxHp`, effects from `CombatEffectResolver`, optional `HealPotion`s).
  Engine flags are public `var`s mutated directly by handlers: `bonusDamagePct`, `poisonStack`,
  `burnDamageLeft`, `barrierHp`, `greedThresholdsCrossed`, `shellResTurnsLeft`, `shellUsed`,
  `shellPendingRes`, `berserkUsed`, `guardActivations`, `lastMirrorTurn`, `firstHitTakenThisTurn`,
  `turnsPlayed`. Helpers: `isAlive`, `hpRatio()`, `healUpTo()`.
- `DamageCalculator` — `object`, pure, stateless. `elementDamage(attack, dmgPct, res)` applies
  `round(attack * (1 + dmgPct/100))` then `round(* (1 - res/100))`, floored at 0, short-circuits on
  `attack <= 0`. `computeHit` sums `dmgGlobal + bonusDamagePct` into each element's `dmgPct`, then
  `DamageBreakdown.crit()` (×1.5 per element) if the roll succeeded.
- `FightEngine` (`@Service`) — `MAX_TURNS = 100`. `run(characters, monster, rng): FightOutcome`.
  Owns the loop, the DoT tick, potion consumption and monster AI; delegates every behaviour to
  `EffectRegistry.handlerFor(code)` and ignores unknown codes (`?.` chains).
- `MonteCarloRunner` (`@Service`) — resolves loadouts **once**, then loops `runs` times building
  fresh `Combatant`s (`HealPotion.copyFresh()` per run) and calling `FightEngine.run` with a single
  shared `Random(seed ?: System.nanoTime())`. Aggregates `wins`, `losses`, `winrate` (integer %),
  `avgTurns` and every `FightOutcome` in `results`; `require(runs > 0)`.

## Flow

1. `MonteCarloRunner.run`: `monsterRepository.findByCode(monsterCode)` + `combatEffectResolver.resolve`.
2. Ordering inside `FightEngine.run`: initiative desc → `maxHp` desc → `rng.nextInt()` tie-break,
   then `onFightStart` for every effect of every combatant (buffs, barriers).
3. `for (turn in 1..MAX_TURNS)`, `ctx.turn = turn`, then for each living `owner` in `order`:
   `owner.firstHitTakenThisTurn = true` → DoT tick (`poisonStack`, then `burnDamageLeft` decaying
   ×0.9) → early exit if the tick killed it → `onTurnStart` hooks → potion if `hpRatio() < 0.5` →
   `chooseTarget` → crit roll (`rng.nextInt(100) < criticalStrike`) → `DamageCalculator.computeHit`
   → `modifyIncomingDamage` chain over **target** effects → apply `dmg.total` → `onCritical` hooks
   (attacker effects) → `onDamageTaken` hooks (target effects) → `turnsPlayed++` → stop if over.
4. Target selection: characters always hit `enemies.first()`; a monster hits max-`threat` enemies
   90% of the time (random among ties) and the lowest-HP enemy otherwise.
5. `win = monster.hp <= 0 && characters.any { it.isAlive }`; `FightOutcome.finalHp` maps
   `name → hp` for every combatant, `logs` is a copy of `ctx.log`.

## Integration

- `FightEngine` ← `MonteCarloRunner` (sole caller); `DamageCalculator` ← `FightEngine` only.
- `Combatant` is shared with `effects/handlers/*` (they mutate it) and `model/FightContext` —
  hence the `engine ↔ effects` compile cycle; `model/` breaks it for the pure data types.
- `MonteCarloRunner` ← `BattleSimulatorService.simulateLocally`; depends on
  `db/repositories/MonsterRepository` and `loadout/CombatEffectResolver`. Tests: `FightEngineTest`,
  `CombatantTest`, `DamageCalculatorTest`, `MonteCarloRunnerTest`, `ApiComparisonTest`.

- Suspect: `turns` is the last **round** index reached (`turns = turn` inside the owner loop), so a
  fight that never enters the loop reports `turns = 0` and a fight decided mid-round counts the
  whole round; poison/burn seeded on `turnsPlayed == 0` also miss a tick when the owner acts after
  the poisoned target in the initiative order.
