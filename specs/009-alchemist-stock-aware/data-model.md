# Data model: alchemist over-gathering and cooking

No persisted entity, no Mongo collection, no schema change. The feature works on
in-memory value objects and existing shared reads (the bank state cache, the item
catalog).

## Existing inputs

| Name | Source | Meaning |
|---|---|---|
| Banked stock | `BankService.contents()` (the #17 cache) | item code → banked quantity, exact and local |
| Item catalog | `GameApi.docs.items` | recipes: skill, level, materials (code, quantity), product |
| Character | one free `GET /characters/{name}` per pass | skill levels (cooking / alchemy / fishing), bag, wisdom |
| Potion reserve policy | `PotionStockPlanner` | per-kind target and half-target trigger (unchanged) |

## New value objects

### `StockDecision` (pure value, computed per pass)

| Field | Type | Rule |
|---|---|---|
| `item` | `String` | the material the default gather would yield (sunflower) |
| `stock` | `Int` | `bank[item] ?: 0` |
| `consumable` | `Int` | `max over craftable recipes using item of (units per craft × CRAFTS_PER_PASS)`, 0 if none |
| `mayGather` | `Boolean` | `stock < consumable` |

Validation rules from the spec:

- `stock >= consumable` → no autonomous gather (FR-004). There is no configured
  cap: `consumable` is recomputed from the catalog every pass.
- An unreadable bank stock → no gather (FR-008): the read happens before the
  decision, and a failed read fails the pass into the bounded retry, never into
  a gather.
- The decision never blocks consuming stock: brewing, cooking, crafting and task
  delivery are untouched (FR-011).

### `CookRotation` (in-memory, per process)

| Field | Type | Rule |
|---|---|---|
| `worked` | `MutableMap<String, Int>` | recipe code → number of times cooked since start |

Selection: among the payable cooking candidates, the smallest `worked` count
first, then the candidate's XP/s rank, then its code. A restart resets the counts
(the piles are still in the bank, so the next pass simply starts a new rotation).
It is not persisted: like the restocking hysteresis, it is a hint, not state of
record.

### Bank-cost overlay (pure parameter)

`MaterialCostEstimator.secondsPerUnit(code, stock: Map<String, Int>)`:

| Case | Cost |
|---|---|
| `stock[code] > 0` | `WITHDRAW_SECONDS` (1 s) |
| otherwise | the existing recursive estimate (gather cooldown, recipe chain, fight, unknown) |

It is an estimate, not an allocation: the stock is not decremented across recipe
branches (documented in the KDoc).

## State machine: one alchemist pass

```text
start
 ├─ potion reserve under trigger? ── brew ── landed? → END
 ├─ simple bank-paid cooking recipe? (rotation, shared ingredients excluded)
 │    └─ cook a bounded batch ── landed? → END
 ├─ leveling activity? (bank-aware ranking)
 │    ├─ fish → gather at the spot → END
 │    └─ craft → craft ── landed? → END
 └─ default gather branch
      ├─ stock decision: mayGather?
      │    ├─ yes → existing pass (chunk / hunt / refine / gather) → END
      │    └─ no  → serve a pool chunk or hunt if the pass can;
      │             if nothing ran, one task pass → END
```

The potion reserve policy and the priority ladder above the job are unchanged;
this machine replaces the food-reserve branch and the last gather branch.

## Regression scenarios (pinned by tests)

- **Given** bank `{sunflower: 7000}`, no potion need, alchemy lowest, and a
  leveling craft the bank can pay, **when** a pass runs, **then** a craft action
  fires and no gathering action does.
- **Given** the same bank and a leveling craft the bank cannot pay, **when** a
  pass runs, **then** no sunflower gathering fires and one task pass runs.
- **Given** bank `{sunflower: 0}`, **when** a pass runs with a recipe consuming
  sunflower, **then** gathering resumes.
- **Given** two payable cooking recipes, **when** several passes run, **then**
  both are cooked (rotation), and a recipe whose ingredient another trade uses
  is never cooked.
