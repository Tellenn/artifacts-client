# Data Model: Artifact-aware gearer

Everything here is an in-memory value of one gear pass or one read-only plan.
Nothing new is persisted; the existing catalog and bank cache are read only.
Field names are descriptive; the Kotlin types live in the packages named per
section.

## Artifact

The game's `Item` (`api/model/item/Item.kt`) with `type = "artifact"`.

| Field | Type | Rules |
|---|---|---|
| `code` | string | Stable identity; the only key uniqueness is expressed on |
| `name` | string | Catalog name, shown in logs and plan views |
| `level` | int | Must be ≤ the character's level to be equippable |
| `type` | string | `artifact` for anything that fills an artifact slot |
| `effects` | list | Scored like any gear: wisdom for the wisdom goal, combat effects for combat |

No new artifact type is introduced; artifacts are ordinary catalog items.

## GearSlot (gearer descriptor, `services/TaskGearService.kt`)

| Field | Type | Rules |
|---|---|---|
| `slot` | `ItemSlot` | Wire slot of the equip request: `ARTIFACT1`–`ARTIFACT3`, etc. |
| `type` | string | The catalog type the slot accepts (`artifact`) |
| `worn` | `(Character) -> String` | The live code in that slot, blank when empty |
| `unique` | boolean | True for artifacts: at most one instance per character |

Source of the slot list: `GearLoadout.SLOTS` minus `rune`. `unique` comes from
one shared rule (`GearLoadout.isUnique(type)`).

## GearChoice

The result of one pass: `Map<ItemSlot, String>` (slot → code).

Invariants (each maps to a functional requirement):

1. A code is claimed at most `bank stock` times across slots (rings need two units).
2. A unique code (artifact) is claimed at most once per character, whatever the stock (FR-005).
3. A unique code already worn in any artifact slot is never claimed (FR-006).
4. Every chosen code's `level` ≤ the character's level (FR-003).
5. Every chosen code scores strictly above the worn code of its slot (FR-004).
6. Among competing distinct artifacts, the highest scores are assigned first (FR-007).

## BankStock

`Map<String, Int>` from `BankService.contents()`.

Quantity is availability, never uniqueness: `{"wisdom_charm": 3}` still fills
one artifact slot. The withdraw step groups the chosen codes and sends one unit
per artifact (FR-008).

## GearPlanView / GearSlotPlanView (`simulation/SimulationViews.kt`)

Existing read-only view; shape unchanged.

| Field | Type | Rule added |
|---|---|---|
| `slots[].slot` | string | Includes `artifact1`–`artifact3` |
| `slots[].options` | list | May offer the same artifact for several artifact slots (it is in the bank for each) |
| `slots[].best` | string? | An artifact code appears as `best` in at most one artifact slot, and never when worn in another (FR-011) |
| `bankKnown` | boolean | False → options empty, best null (unchanged) |

## CraftCandidate group (advisor, `advisor/CandidatePool.kt`)

`group = slotGroup(slot)`; `artifact1`, `artifact2` and `artifact3` all map to
`artifact`. A `LoadoutCandidate` therefore holds at most one artifact, so no
set can contain the same artifact twice (FR-012).

## Gear pass lifecycle

1. Read bank stock and the character's worn codes.
2. Score every equippable bank item per slot for the goal.
3. Choose greedily, best score first, honoring stock and uniqueness.
4. Empty choice → stop (no movement, no action).
5. Move to the nearest bank, withdraw one unit per distinct code, send one
   equip request (one entry per slot), deposit everything replaced.
