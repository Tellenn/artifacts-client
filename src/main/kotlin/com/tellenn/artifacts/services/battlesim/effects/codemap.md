# src/main/kotlin/com/tellenn/artifacts/services/battlesim/effects/

## Responsibility

Define the extension point for combat behaviours and dispatch them by effect code. This package
contains **no behaviour** other than dispatch: `EffectHandler` is the contract, `EffectRegistry` is
the lookup table injected by Spring and queried by `FightEngine`. Concrete behaviours live in
`handlers/`.

## Design

- `EffectHandler` — interface with `val code: String` plus five lifecycle hooks, **all defaulted to
  a no-op** so a handler implements only what it needs:
  - `onFightStart(ctx, owner, value)` — before round 1 (buffs, barriers).
  - `onTurnStart(ctx, owner, value)` — start of the owner's own turn (regen, DoT seeding).
  - `modifyIncomingDamage(ctx, defender, attacker, dmg, value): DamageBreakdown` — damage pipeline
    transform, returns the `DamageBreakdown` unchanged by default (attenuation, absorption).
  - `onDamageTaken(ctx, defender, attacker, dealt, value)` — post-application reaction (thorns,
    rage, greed, mirrors).
  - `onCritical(ctx, attacker, defender, dmg, value)` — post-critical reaction (lifesteal, frenzy).
- `value` is always the numeric payload of the item's `ActiveEffect` (`ActiveEffect.value`), i.e.
  a percentage or a flat amount depending on the effect — the contract does not distinguish.
- Handlers are **stateless singletons** (`@Component`); all mutable state lives on
  `engine.Combatant` (e.g. `greedThresholdsCrossed`, `lastMirrorTurn`). They append to `ctx.log`
  only for poison/burn.
- `EffectRegistry` (`@Component`) receives `List<EffectHandler>` from Spring and indexes it with
  `handlers.associateBy { it.code }`. `handlerFor(code): EffectHandler?` returns `null` for an
  unknown code and logs a warning **once per code** using a `ConcurrentHashMap.newKeySet()` guard
  (`warned`), to avoid log flooding over N Monte-Carlo runs.
- Lookup is on the hot path: called once per effect per hook, per combatant, per turn, per run
  (up to `MAX_TURNS × combatants × effects × runs` map lookups).

## Flow

1. `FightEngine` iterates `owner.effects` (`List<ActiveEffect>`) at each lifecycle point and calls
   `registry.handlerFor(e.code)?.onXxx(ctx, owner, e.value)`.
2. Multiple effects on the same combatant are applied in **list order** (the order produced by
   `CombatEffectResolver.resolve`, equipment slots first then utilities) — not Spring bean order.
3. An unknown code is silently skipped after one warning, so the simulation keeps running with a
   partial model rather than failing.
4. `modifyIncomingDamage` is chained: each handler receives the `DamageBreakdown` returned by the
   previous one, `?: dmg` guarding the nullable handler.

## Integration

- Depends on `engine/Combatant` and `model/{FightContext, DamageBreakdown}`.
- Implementations: `effects/handlers/{OffenseHandlers, DefenseHandlers, BuffHandlers,
  HealHandlers, DamageOverTimeHandlers}` — 27 `@Component` handlers total.
- Consumed by `engine/FightEngine` (single consumer) and by tests:
  `EffectRegistryTest` (exact lookup / `null` for unknown codes) and `EffectCoverageTest`, which
  builds `EffectRegistry(allHandlers())` and asserts that every code of
  `src/test/resources/battlesim/effects-snapshot.json` has a handler (except `heal`).

- Suspect: `associateBy { it.code }` silently keeps the **last** bean for a duplicated code (no
  uniqueness assertion at startup), and `heal` is deliberately absent from the contract and
  hard-coded in `FightEngine.consumePotion`, so the registry is not the single source of truth for
  "what a consumable does".
