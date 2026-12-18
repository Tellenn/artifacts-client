# Research: Artifact-aware gearer

Phase 0 decisions. Each one names what was chosen, why, and what was rejected.
The feature is backend-only: the operator front end (`artifacts-front`) consumes
the same gear-plan response shape and needs no change.

## 1. Artifact slots join the gearer's existing slot table, derived from `GearLoadout`

**Decision**: `TaskGearService.slots` is built from `GearLoadout.SLOTS` (every
wire slot except `rune`), mapping each wire name to its `ItemSlot` and reading
the worn code through `GearLoadout.wornCode`. The nine slots dressed today keep
their order; `artifact1`–`artifact3` are appended.

**Rationale**: `GearLoadout` is already the declared shared seam for the
simulation, the advisor and the gear plan (feature 003, research #3). Deriving
the gearer's list from it means the artifact triad is declared once, and the
worn accessor has one definition. The current order is preserved because `rune`
is filtered out and the remaining entries keep their sequence.

**Alternatives considered**: Three literal `GearSlot(ARTIFACT1, "artifact") { … }`
entries (rejected: a second artifact triad that can drift from `GearLoadout`);
a full slot-descriptor refactor shared by `CandidatePool` and the gear plan
(rejected: much larger than this feature, and `GearLoadout` already covers the
surfaces that need it).

## 2. Uniqueness is a per-character cap of one, not a stock count

**Decision**: A slot descriptor carries whether its item type is unique
(`artifact` today, from one shared rule beside `GearLoadout`). During assignment,
a unique code is claimed at most once per character no matter how many copies
the bank holds; stock counting stays for every other slot.

**Rationale**: The official equipment docs state artifacts occupy three slots,
"each must be a different artifact". Bank quantity is availability, not
permission: three copies of one artifact still fill one slot.

**Alternatives considered**: Capping the withdrawal only (rejected: the choice
could still name the same code for two slots and then withdraw one unit);
treating every equipment type as unique (rejected: two rings from two banked
copies is legal and is today's behavior); independent per-slot picks (rejected:
cross-slot duplicates are exactly the bug).

## 3. Worn artifacts count as taken for the whole pass

**Decision**: The taken set starts with every artifact code worn in any artifact
slot, so a second copy of a worn artifact is never chosen for another slot. If
the worn artifact is replaced during the pass, it becomes available again only
on the next pass.

**Rationale**: The decision is made against the character as it stands; the game
rejects a duplicate equip, so choosing one would strand the trip.

**Alternatives considered**: Reusing the replaced artifact elsewhere in the same
trip (rejected: it is still worn when the decision is made, and re-equipping it
would need an extra unequip/equip sequence mid-trip).

## 4. The fighter's artifact sets ride the existing simulation comparison

**Decision**: No new fighter logic. Both `bestGear` calls (wisdom and combat)
now include artifacts, and the existing wisdom-vs-combat simulation, the
`sameCodes` shortcut and the win-rate floor decide as before. The combat-only
path (raids, roaming) scores artifacts for combat like any other slot.

**Rationale**: The simulator is the arbiter of gear (constitution V). Artifacts
are just more gear: a wisdom artifact is accepted only when the fight stays at
the floor and no slower.

**Alternatives considered**: Always wearing wisdom artifacts in fights
(rejected: violates the gate); simulating artifacts separately (rejected: the
full-set comparison already covers them, extra battles would cost time).

## 5. The gear plan applies the same cap (bug fix, logged and pinned)

**Decision**: `GearPlanService` caps each artifact code at one `best` pick and
treats artifact codes worn in any artifact slot as taken. The current behavior
(with stock ≥ 2 it can name one artifact as best in two or three slots) is
recorded in `docs/bugs.md` and pinned by a regression test.

**Rationale**: The plan is what the front shows for the one-click best gear; an
illegal loadout would be copied into a simulation and then rejected by the game.
Constitution II requires the bug entry plus the test.

**Alternatives considered**: Leaving the plan as-is (rejected: it contradicts
the game rule and the gearer); folding the plan into `TaskGearService`
(rejected: feature 003 deliberately kept the plan read-only and separate).

## 6. The advisor keeps one artifact per proposed set

**Decision**: `slotGroup` keeps collapsing `artifact1`–`artifact3` into
`artifact`, so an advisor set carries at most one artifact. No change.

**Rationale**: Uniqueness is guaranteed by construction. Widening to three
distinct artifacts needs set-level slot assignment and multiplies combinations
against the 5,000-loadout budget, with no evidence the operator needs it.

**Alternatives considered**: Three separate artifact groups (deferred: revisit
when the advisor starts recommending artifacts; the budget is the real limit).

## 7. Deterministic tie-break among equal scores

**Decision**: When several bank items tie on score for a slot, the lowest item
code wins (`score` descending, then code ascending), replacing the current
iteration-order winner.

**Rationale**: The bank read order is not a decision input, and logs and tests
must be reproducible. The change only affects exact ties.

**Alternatives considered**: Keeping `maxByOrNull`'s first-in-order winner
(rejected: depends on API page order and Mongo map order).

## 8. Testing seam: extend the two services' tests, pin the advisor grouping

**Decision**: `TaskGearServiceTest` gains artifact scenarios (two distinct
artifacts equipped, three copies of one artifact equipped once with a
single-unit withdrawal, worn artifact counts as taken, level-gated artifact
skipped, no-improvement no-op, fighter artifact set still gated) and
`GearPlanServiceTest` gains the duplicate-stock scenario. A small
`CandidatePoolTest` (or `LoadoutSearchTest`) case pins that no set contains two
artifacts. All tests use the MockEngine fixtures and fake catalogs already in
place; no live call, no real sleep.

**Rationale**: Constitution VIII: every new behavior ships with a test at the
seam it adds, and the bug gets the test that would have caught it.

**Alternatives considered**: One end-to-end crew test (rejected: heavy, and the
service-level seams are where the rule lives).
