# Contract: artifact-aware gear assignment

Surfaces covered: `TaskGearService` (`equipWisdomGear`, `equipFightGear`,
`equipCombatGear`), `GearPlanService.plan`, and the advisor's set construction.
This is an internal behavior contract plus one HTTP response guarantee (see
[gear-plan-api.md](./gear-plan-api.md)).

## Slot set dressed by the gearer

`weapon`, `shield`, `helmet`, `body_armor`, `leg_armor`, `boots`, `ring1`,
`ring2`, `amulet`, `artifact1`, `artifact2`, `artifact3`.

Utilities, bag and rune are not gear choices of the gearer (unchanged).

## Candidate rules

- The item's catalog `type` equals the slot's accepted type.
- The item's `level` ≤ the character's level.
- The item's code is in the bank with remaining stock.

## Scoring

| Goal | Score |
|---|---|
| Wisdom (craft/gather/jobs, fighter's wisdom set) | `GearScoring.wisdom(item)` |
| Combat against a monster | `GearScoring.combatAgainst(item, monster)` |
| Combat without a monster (raids, roaming) | `GearScoring.combat(item)` |

## Selection invariants

1. **Stock**: a code is chosen at most `stock[code]` times across all slots.
2. **Uniqueness**: an artifact code is chosen at most once per character,
   regardless of stock, and never when it is already worn in any artifact slot.
3. **Strict improvement**: a slot changes only when the candidate scores
   strictly above the worn code; ties keep the worn gear.
4. **Determinism**: equal scores resolve by item code ascending.
5. **Greedy optimality**: the three artifact slots are interchangeable, so
   assigning the highest-scoring distinct artifacts first maximizes the total
   artifact score for both goals.

## Equip trip

- One move to the nearest bank, one withdraw request (one unit per artifact),
  one equip request with one entry per chosen slot (well under the game's
  20-entry limit), one deposit-all.
- Replaced artifacts land in the inventory and are deposited in the same trip.
- An empty choice performs no movement and no action.

## Logging

One line per pass naming every equipped slot and code, artifacts included.

## Failure behavior

- A bank read failure aborts the pass before any action (unchanged).
- The fighter's artifact sets obey the same simulator gate as every other slot:
  the wisdom set is accepted only at or above the win-rate floor and with mean
  turns to win not worse than the combat set.
