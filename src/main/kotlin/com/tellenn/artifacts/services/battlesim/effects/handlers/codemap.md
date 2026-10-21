# src/main/kotlin/com/tellenn/artifacts/services/battlesim/effects/handlers/

## Responsibility

One `@Component` class per combat effect code — the concrete behaviour plugged into
`EffectHandler` and discovered by `EffectRegistry` through Spring's `List<EffectHandler>`
injection. 27 handlers in five files, grouped by family rather than by one-file-per-class.

## Design

- **OffenseHandlers.kt** — reactions on damage dealt/taken:
  - `GreedHandler` — on damage taken, adds `value × newly crossed 10%-HP-lost thresholds` to
    `bonusDamagePct`.
  - `BerserkerRageHandler` — one-shot (`berserkUsed`) `bonusDamagePct += value` below 25% HP.
  - `FrenzyHandler` — on critical, self-damages the attacker and all living allies by
    `dmg.total * value / 100`.
  - `ChristmasMagicHandler` — on damage taken, grants `bonusDamagePct += value` to every enemy of
    the defender (a debuff modelled as a reaction).
  - `LifestealHandler` — on critical, heals the attacker by `totalAttack * value / 100`.
  - `VampiricStrikeHandler` — on critical, heals the lowest-`hpRatio` ally (or self) by
    `dmg.total * value / 100`.
  - `GuardHandler` — documented stub: only increments `guardActivations` up to 3; no damage
    redirection is implemented.
- **DefenseHandlers.kt** — attenuation of `modifyIncomingDamage` / on-hit reactions:
  - `SunShieldHandler` — reduction `1 - value/100` while `firstHitTakenThisTurn` is still `true`.
  - `BarrierHandler` — absorbs up to `barrierHp`, collapses the remainder into `DamageBreakdown(fire = remaining)`.
  - `ShellHandler` — below 40% HP once, sets `shellResTurnsLeft = 3` and `shellPendingRes = value`.
  - `CorruptedHandler` — permanently lowers `resFire/resEarth/resWater/resAir` by `value` on each
    damaging element, never restored.
  - `EnchantedMirrorHandler` — reflects `dealt * value / 100` at most every 3 turns
    (`ctx.turn - lastMirrorTurn >= 3`).
  - `ProtectiveBubbleHandler` — reduces one element by `value%`, cycling on `ctx.turn % 4`.
- **BuffHandlers.kt** — `BoostHpHandler` (`maxHp += value`, `hp += value`) plus eight one-liners
  `BoostDmg{Fire,Earth,Water,Air}Handler` / `BoostRes{Fire,Earth,Water,Air}Handler`, all
  `onFightStart` only, all flat additions.
- **HealHandlers.kt** — `RestoreHandler` (self, `< 50% HP`), `SplashRestoreHandler` (lowest-HP
  ally `< 50%`), `HealingHandler` (`turnsPlayed % 3 == 0`, `value%` of max HP), `ReconstitutionHandler`
  (`turnsPlayed % value == 0`, full heal), `VoidDrainHandler` (`turnsPlayed % 4 == 0`, drains
  `value%` of each enemy `maxHp` and heals the total), `HealingAuraHandler` (allies only, never self).
- **DamageOverTimeHandlers.kt** — `PoisonHandler` and `BurnHandler` only **seed** the stack on the
  owner's first turn (`turnsPlayed == 0`) onto every living enemy; the tick itself is inside
  `FightEngine`. `AntipoisonHandler` decrements `poisonStack`.

## Flow

1. `FightEngine` calls the matching hook; handlers mutate `Combatant` public vars and, for
   poison/burn, append one line to `FightContext.log`.2. Periodic handlers read `turnsPlayed`, which `FightEngine` increments **after** the owner's
   attack — so a `% 3` check fires on the 4th `onTurnStart` of the combat; ordering between two
   effects is the order of the combatant's `ActiveEffect` list (equipment, then utilities).

## Integration

- Depends on `effects/EffectHandler`, `engine/Combatant`, `model/{FightContext, DamageBreakdown}`.
- Registered by Spring, dispatched by `effects/EffectRegistry`, exercised by `engine/FightEngine`.
- Tests: `src/test/kotlin/com/tellenn/artifacts/services/battlesim/effects/handlers/`,
  `EffectCoverageTest` (each code must exist) and `EffectRegistryTest`.

- Suspect: `ShellHandler` writes `shellResTurnsLeft` / `shellPendingRes` that **nothing ever reads**
  (the effect has no gameplay impact), `GuardHandler` measures but never redirects, and
  `LifestealHandler` heals from total attack rather than from damage actually dealt.
