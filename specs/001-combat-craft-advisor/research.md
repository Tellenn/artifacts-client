# Research: Combat Craft Advisor

Phase 0 decisions for `specs/001-combat-craft-advisor`. Every decision below is
constrained by the project constitution and the completed roadmap chapters.

## 1. Delivery surface

- **Decision**: a new read-only REST endpoint, `POST /advisor/crafts`, in a new
  `advisor/` package, with a typed request body and a serialized report.
- **Rationale**: the project already exposes the simulator over HTTP
  (`POST /simulation/local`) and the report API over HTTP; a query has many
  optional parameters (monster, character, set size, craftable-now, seed), which
  a typed body carries better than query strings. The endpoint is read-only, makes
  only free game reads, and sits behind the deployment proxy like the rest
  (`/report`, `/simulation`).
- **Alternatives considered**: a CLI dev harness (like `BattleSimulatorMain`) —
  rejected because the advisor wants the live character/bank state the Spring
  context provides, and the front-end may consume it later; a `GET` query-string
  endpoint — rejected for parameter sprawl and because the simulation surface is
  already POST-bodied.

## 2. What counts as a candidate

- **Decision**: equipment items in a wearer's slot, plus potions expressed as an
  equipped stack. Food is **not** a candidate.
- **Rationale**: `GearEffects.withGear` models equipment effects and
  `BattleEngine.runSimulation(potions = ...)` models potions. The simulator
  deliberately has no food model (roadmap #22: "no food model in the simulator's
  gates"), so ranking food would mean inventing an outcome, which the
  constitution's Principle I forbids. The spec's "consumables" therefore resolves
  to potions; this is flagged to the operator in the report.
- **Alternatives considered**: including food with a heuristic heal estimate —
  rejected as an invented mechanic; modelling food in the simulator first —
  out of scope and belongs to a roadmap chapter of its own.

## 3. Search shape and bounds

- **Decision**: evaluate singles first; only when no single clears the gate,
  evaluate pairs among the surviving top candidates per slot. Caps: at most
  8 candidates per equipment slot after pruning, set size default 2 (max 3), and
  a hard budget of 5,000 simulated loadouts per query, 30 battles each.
- **Rationale**: the spec's ranking puts the smallest winning set first, so once
  a single wins, pairs cannot improve the answer's rank position; skipping them
  keeps the common query fast. 5,000 loadouts × 30 battles is the ceiling that
  keeps the 5-minute bound credible on the current engine, and the report always
  states the bounds (FR-013).
- **Alternatives considered**: exhaustive pairs (hundreds of items → tens of
  thousands of loadouts, past the time bound); a genetic/beam search (more
  complexity than needed for small sets, and harder to make deterministic).

## 4. Pruning the pool

- **Decision**: drop items the character cannot use or the crew cannot craft,
  drop items already worn or banked, then rank each slot's remainder by
  `GearScoring.combatAgainst(item, monster)` and keep the top 8 per slot.
- **Rationale**: the scoring already discounts damaged elements by the monster's
  resistances, which is the right cheap proxy before paying for simulations.
  Keeping a per-slot cap preserves diversity across slots while bounding the
  search. The pre-rank is a heuristic, not a verdict: every kept candidate is
  still simulated.
- **Alternatives considered**: no cap (too slow); dominance pruning on full effect
  vectors (stricter but risks dropping a situational resistance winner).

## 5. Determinism and the gate

- **Decision**: every candidate is simulated with a seed derived from the query
  seed and a stable candidate key (item codes joined), 30 battles, and a strict
  gate: 100% wins (all 30 battles won). A candidate "wins" only by the gate;
  ranking then uses mean turns.
- **Rationale**: `runSimulation(seed = ...)` already derives per-battle random
  streams (`seed * 31 + index`), so a per-candidate seed gives reproducible,
  order-independent results. The advisor is stricter than the crew's runtime
  ≥90% gate on purpose: a recommendation should be a sure thing, and the
  constitution's gate is a floor, not a ceiling. The report shows wins/battles
  so 30/30 is never mistaken for proof.
- **Alternatives called out**: keeping the runtime's 90% gate was rejected by the
  operator (a recommendation that merely might win is not worth crafting); a
  larger battle count (e.g. 100) would make the 100% gate more meaningful and is
  a one-parameter change if the operator wants it.

## 6. Baseline loadout

- **Decision**: the baseline is the character's live snapshot (worn gear) plus
  no extra potions; a candidate swaps one slot or adds one potion stack.
- **Rationale**: the advisor proposes deltas on top of what the character is,
  which matches the crew's equip-for-task behavior. Counting carried but
  unequipped consumables as baseline would silently credit items the fight does
  not use.

## 7. Availability annotation

- **Decision**: for each recommended item, read its recipe from the item catalog,
  the character's craft skills from the snapshot, and the bank from
  `BankService.contents()`; compute missing materials as
  `recipe units × quantity − bank stock`, annotate "craftable now" when empty,
  and "needs acquisition" with the missing list otherwise. If the bank read
  fails, annotate availability as unknown instead of failing the query.
- **Rationale**: the bank cache already exists (roadmap #17) and is the crew's
  shared truth; acquisition itself is the crafter's ladder and out of scope.
- **Alternatives considered**: planning the acquisition route (overlaps #3/#8);
  refusing to answer without the bank (the combat ranking is still valuable).

## 8. Engine reuse, not reimplementation

- **Decision**: call `BattleEngine.runSimulation` with `GearEffects.withGear` for
  the candidate character, and never call the upstream `/simulation/fight`
  endpoint at runtime.
- **Rationale**: the local engine is what the crew actually uses to gate fights;
  the upstream endpoint is the test oracle (roadmap #7). Re-implementing combat
  would violate Principle I/V and drift from the runtime.

## 9. Scope of encounters

- **Decision**: solo 1v1 only. A boss or raid boss is reported unsupported, with
  the encounter's nature (group-only) named in the response.
- **Rationale**: the group path needs the 3-member team simulation and the
  group-up semantics, a different product; the spec was clarified to v1 solo.

## 10. Persistence and side effects

- **Decision**: no new Mongo collection, no game action, no mutation of the
  character, bank or any engine state. The advisor is a pure function of reads.
- **Rationale**: it is advisory (FR-011) and keeps the crew's loops untouched
  (Principle IV).
