# Data Model: Combat Craft Advisor

All objects are in-memory values of one request: nothing is persisted. Field
names are descriptive; the Kotlin types live in the `advisor/` package.

## AdvisorQuery

The operator's request.

| Field | Type | Rules |
|---|---|---|
| `monster` | string, required | Game monster code; must resolve to a catalog monster |
| `character` | string, optional | Crew member name; defaults to the fighter role's member |
| `maxSetSize` | int, optional | 1..3, default 2 |
| `craftableNow` | boolean, optional | default false; when true, only bank-covered candidates are reported |
| `seed` | long, optional | default a generated seed, always echoed in the report |

Validation: unknown monster → error; unknown character → error; `maxSetSize`
outside 1..3 → error.

## MonsterProfile

Derived from the monster catalog: `code`, `name`, `level`, combat stats and
element resistances, and `groupOnly` (boss/raid boss). `groupOnly` stops the
query with an "unsupported encounter" report instead of a solo evaluation.

## CharacterBaseline

Derived from the live character snapshot: `name`, `role`, `level`, the worn
`equipment` (slot → item), `skills` (craft skill → level), and the combat stats
the simulator consumes. It is the starting point every candidate is applied to.

## CraftableItem

One pool entry, from the item catalog intersected with the baseline:

- `code`, `name`, `type` (equipment slot or `potion`)
- `effects` (stat effects the simulator and scoring read)
- `recipe` (craft skill, required level, list of `RecipeMaterial`)
- `craftable` (recipe known and skill level sufficient)
- `owned` (already worn or banked → excluded)

`RecipeMaterial`: `code`, `quantity`.

## BankAvailability

`status` (`KNOWN` / `UNKNOWN`) plus `stock` (item code → quantity) when known.
For an item needing `n` units: `missing = n − stock` per material, clipped at
zero. `craftableNow` is `missing` empty for every material.

## LoadoutCandidate

The unit the simulator evaluates:

- `items`: 1..3 `CraftableItem`s, never two in the same equipment slot and never
  two stacks of the same potion
- `key`: stable string of sorted item codes (the seed and tie-break input)
- `setSize`: `items.size`
- `character`: the baseline with `GearEffects.withGear` applied for equipment and
  the potion stacks passed to the engine
- `availability`: per item, its `BankAvailability`

## CandidateOutcome

`candidate`, `battles` (30), `wins`, `winRate`, `meanTurns`, `passedGate`
(win rate = 100, all 30 battles won). Produced by the evaluator seam (the real engine, or a stub in
tests).

## Recommendation

`rank`, `outcome`, the human-readable item/slot/stack lines, and the
craftability annotation (`craftable now`, or the missing materials with
quantities).

## AdvisorReport

The response:

- the echoed query (including the seed actually used)
- `baselineWinnable`: whether the current loadout already clears the gate
- `recommendations`: ranked `Recommendation`s (bounded list)
- `bestAttempt`: the highest-ranked non-winning outcome when the list is empty
- `bounds`: candidates considered, loadouts simulated, set size searched,
  `truncated` flag
- `unsupported`: a reason when the encounter cannot be evaluated (group-only,
  non-monster)
- `notes`: fixed operator-facing notes (e.g. "food is not modelled by the
  simulator and was not ranked")

## Flow (state transitions of one query)

`validate → resolve monster + baseline → build pool (prune) → evaluate singles →
if none passes, evaluate pairs up to the cap → rank → annotate availability →
report`
