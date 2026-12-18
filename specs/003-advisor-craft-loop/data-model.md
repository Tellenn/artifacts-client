# Data Model: Advisor-driven loadout and craft loop

Everything here is an in-memory value of one request or one manual order,
except the work chunks the existing shared pool already holds. Nothing new is
persisted. Field names are descriptive; the Kotlin types live in the packages
named per section.

## GearOverlay

The operator's what-if equipment, sent by the simulation and the advisor.

| Field | Type | Rules |
|---|---|---|
| `slot` | string | One of the 13 equipment wire names: `weapon`, `rune`, `shield`, `helmet`, `body_armor`, `leg_armor`, `boots`, `ring1`, `ring2`, `amulet`, `artifact1`, `artifact2`, `artifact3` |
| `code` | string | Non-blank item code; its catalog `type` must match the slot's expected type |

Shape: `Map<String, String>` (slot → code). Validation: unknown slot, blank
code or wrong item type → `IllegalArgumentException` → HTTP 400. A slot left
out keeps what the character wears (`simulation/GearLoadout.kt`).

## LoadoutSlotView

One equipment slot of a simulated loadout (`simulation/SimulationViews.kt`).

| Field | Type | Rules |
|---|---|---|
| `slot` | string | One of the 13 wire names |
| `code` | string? | The item fought with; null when the slot is empty |
| `name` | string? | Catalog name, null with the code |
| `source` | `WORN` \| `OVERLAY` | `OVERLAY` when the request named this slot; `WORN` otherwise (including empty) |

## PotionStackView

| Field | Type | Rules |
|---|---|---|
| `code` | string | Potion item code |
| `name` | string | Catalog name |
| `quantity` | int | Equipped units (or the request's override) |

## SimulationLoadoutView

The response block: `slots: List<LoadoutSlotView>` with all 13 slots in the
canonical order, and `potions: List<PotionStackView>` (empty when nothing is
equipped). It is exactly what the engine received (request overlay over the
live snapshot, request potions when sent).

## GearPlan

The read-only bank plan (`POST /simulation/gear-plan`, `simulation/GearPlanService.kt`).

```
GearPlanView(
  character: String,
  monster: String,
  monsterName: String,
  bankKnown: Boolean,
  slots: List<GearSlotPlanView>,
)

GearSlotPlanView(
  slot: String,          // one of the 13 wire names
  type: String,          // expected item type
  worn: GearOptionView?, // null when empty
  options: List<GearOptionView>, // equippable bank items, best score first
  best: String?,         // code strictly better than worn, stock-aware; null when none
)

GearOptionView(
  code: String,
  name: String,
  level: Int,
  score: Int,            // GearScoring.combatAgainst(item, monster)
  stock: Int,            // units held in the bank
)
```

Rules: options keep only items of the slot's type with `level <=
character.level` and `stock > 0`; the plan walks slots in canonical order and
consumes one stock unit per assigned `best`, so `ring1`/`ring2` and
`artifact1..3` never pick the same bank unit; a slot whose best score is not
strictly greater than the worn score gets `best = null`; `bankKnown = false`
means an empty options list and worn items only.

## AdvisorQuery (extended)

`advisor/AdvisorRequests.kt`, existing fields unchanged (monster, character,
maxSetSize, craftableNow, seed) plus:

| Field | Type | Rules |
|---|---|---|
| `gear` | map, optional | The same GearOverlay rules; applied to the baseline before the candidate pool is built |

The echoed `AdvisorQueryView` gains `gear` so a report stays reproducible from
its own body.

## AdvisorItemView (extended)

`advisor/AdvisorViews.kt`, existing fields (code, name, slot, quantity,
craftableNow, missingMaterials) plus:

| Field | Type | Rules |
|---|---|---|
| `craftSkill` | string? | Catalog craft skill (`weaponcrafting`, `alchemy`, …); null for an item with no recipe |
| `recipe` | list of AdvisorMaterialView | Empty when the item has no recipe |

```
AdvisorMaterialView(
  code: String,
  name: String,
  quantity: Int, // recipe units for the recommended quantity
  banked: Int,   // min(stock, quantity)
  missing: Int,  // quantity - banked
)
```

`missingMaterials` stays the map summary it was in 001 (additive contract).

## CraftOrder

A `ManualOrder.CRAFT` in the manual lane (`command/`, `pilot/ManualTaskService.kt`).

Command fields (`ManualCommand`):

| Field | Type | Rules |
|---|---|---|
| `code` | string | Required: the item to craft |
| `quantity` | int? | Optional, default 1; positive; must fit the bag (the existing craft service refuses an uncovered quantity before any action) |
| `character` | string? | Optional route override, validated against the roster |

Routing: the recipe's craft skill decides the runner (crafter for
weapon/gear/jewelry/wood/mining, alchemist for alchemy/cooking) unless
`character` names one.

Report: the existing `ManualTaskReport` (`id`, `order`, `command`, `runner`,
`state`, `submittedAt`, `finishedAt`, `detail`) with a new state:

```
ManualTaskState: QUEUED, WAITING, RUNNING, DONE, FAILED, CANCELLED
WAITING: "materials delegated to the shared pool; the order will retry"
isTerminal stays DONE | FAILED | CANCELLED
```

State transitions:

```
QUEUED ──(pass runs it)──▶ RUNNING ──(crafted)──────────────▶ DONE
                              │
                              ├──(materials delegated)──▶ WAITING ──(next pass)──▶ RUNNING
                              ├──(recipe unknown / skill)──▶ FAILED
                              └──(API error / interruption)─▶ FAILED

QUEUED|WAITING ──(operator DELETE)──▶ CANCELLED   (its OPEN chunks are released)
```

`detail` carries the summary: `crafted N ×"code"`, `already in bank: N ×"code"`,
`waiting for materials: <item> ×<n>, …`, or the failure cause.

## WorkChunk (existing, extended behaviour)

The shared pool (`engine/InterCharacterBus.kt`): one need is
`(requester, itemCode, goal)`; a craft order queues its shortfall with
`goal = crafted item`. New operation: release a need's OPEN chunks (and its
ledger entry) when the order is cancelled; LOCKED chunks are never touched and
finish their work.

## Front-end state

`artifacts-front`, client components:

- **SimulationFormState**: character, monster, runs, seed, includeLogs, the GearOverlay and its labels, the last `SimulationOutcome`, the advisor panel state. Changing character/monster or editing gear clears the advisor panel; the last result stays until a new run replaces it (its loadout keeps it attributable).
- **GearPlanState**: loading/empty/error plus the `GearPlanView`; fetched on demand when the editor opens or the best-gear action runs.
- **AdvisorPanelState**: idle/loading/answer/error; the answer is the `AdvisorReportView` mirror; per-recommendation craft submissions keep the returned `ManualTaskReport` (id, state) and a cancel control while not terminal.
- **RecipePopoverState**: closed/open for one material list, toggled by hover on pointer devices and by tap on touch; closes on leave, Escape or a second tap.
