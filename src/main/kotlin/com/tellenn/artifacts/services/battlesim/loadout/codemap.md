# src/main/kotlin/com/tellenn/artifacts/services/battlesim/loadout/

## Responsibility

Turn an `ArtifactsCharacter` into the *inputs of a simulation*: the list of behavioural effects
granted by equipped items and utility slots, plus the heal potions available for the fight.
Aggregated stats (attack, resistance, damage bonuses, HP) are **not** computed here — they are
read directly from the already-aggregated `ArtifactsCharacter` fields by `Combatant.fromCharacter`.

## Design

- `CombatEffectResolver` (`@Service`), single dependency `ItemRepository`.
- `resolve(c: ArtifactsCharacter): ResolvedLoadout` where
  `ResolvedLoadout(effects: List<ActiveEffect>, healPotion1: HealPotion?, healPotion2: HealPotion?)`
  is a `data class` declared in the same file.
- Equipment slots are a hard-coded ordered list of 13 keys (`equipmentSlots`):
  `weapon_slot`, `rune_slot`, `shield_slot`, `helmet_slot`, `body_armor_slot`, `leg_armor_slot`,
  `boots_slot`, `ring1_slot`, `ring2_slot`, `amulet_slot`, `artifact1_slot`, `artifact2_slot`,
  `artifact3_slot`. Each is read through the `ArtifactsCharacter` map-like accessor (`c[slot]`),
  blanks skipped, then resolved via `ItemRepository.findByCode`.
- Filtering pipeline for equipment effects: `value != 0` **then** `isCombatEffect(code)`, i.e.
  `code in COMBAT_EFFECT_CODES`. Plain stat boosts on equipment are therefore dropped here (they
  are supposed to already be folded into the character stats).
- `COMBAT_EFFECT_CODES` (companion) is the behavioural allowlist: `poison`, `burn`, `antipoison`,
  `lifesteal`, `restore`, `splash_restore`, `healing`, `reconstitution`, `void_drain`,
  `healing_aura`, `sun_shield`, `barrier`, `shell`, `corrupted`, `enchanted_mirror`,
  `protective_bubble`, `greed`, `berserker_rage`, `frenzy`, `christmas_magic`, `vampiric_strike`,
  `guard`.
- Utility slots go through `resolveUtility(utility1Slot, utility1SlotQuantity, effects)` and the
  same for `utility2Slot`: `heal` becomes a `HealPotion(code, healPerUse = value, remaining = quantity)`;
  `boost_*` is appended to the **same** `effects` list, so utility boosts are handled as if they
  were equipment effects.
- `lookup()` wraps `itemRepository.findByCode` in `catch (e: Exception)` → `warn` + `null`, so a
  missing item silently removes its effects from the loadout.

## Flow

1. `MonteCarloRunner.run` calls `resolve` **once per character** before the run loop
   (`loadouts = characters.map { it to combatEffectResolver.resolve(it) }`).
2. The resulting `ResolvedLoadout` is reused for every run: `ActiveEffect` is immutable and safe to
   share; `HealPotion` is mutable (`remaining`), hence `copyFresh()` per run in
   `Combatant.fromCharacter(...)`.
3. Effects then flow into `Combatant.effects` and are dispatched by `EffectRegistry` during
   `FightEngine.run`.

## Integration

- Depends on `db/repositories/ItemRepository` (Mongo, read-only), `models/{ArtifactsCharacter,ItemDetails}`,
  `model/{ActiveEffect,HealPotion}`.
- Consumed by `engine/MonteCarloRunner` only (mocked in `MonteCarloRunnerTest` / `ApiComparisonTest`).
- `COMBAT_EFFECT_CODES` is a **third source of truth** alongside the handlers and
  `src/test/resources/battlesim/effects-snapshot.json`; `EffectCoverageTest` asserts it equals
  exactly the non-`boost_` handler codes. Only the resolver derives potions (`heal`) itself.

- Suspect: an item granting an effect absent from `COMBAT_EFFECT_CODES` is dropped silently, and
  `boost_*` from utilities is injected into `effects` while the same `boost_*` on equipment is
  filtered out — so identical effect codes are treated differently depending on the slot, a
  divergence the coverage test cannot detect.
