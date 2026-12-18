# Contract: `POST /simulation/gear-plan` (artifact uniqueness)

The response **shape** is unchanged; this contract fixes the guarantees of the
`best` field for artifact slots. The endpoint stays read-only: no simulation, no
game action.

## Request

```json
{ "character": "Cloud", "monster": "chicken" }
```

Both fields are required and non-blank (`simulation/SimulationRequests.kt`).

## Response

```
GearPlanView(
  character: String,
  monster: String,
  monsterName: String,
  bankKnown: Boolean,
  slots: [ GearSlotPlanView(
    slot: String,          // includes artifact1, artifact2, artifact3
    type: String,          // "artifact" for the three artifact slots
    worn: GearOptionView?, // the worn item, stock = 0
    options: [GearOptionView(code, name, level, score, stock)],
    best: String?,         // stock-aware, strictly better than worn
  ) ]
)
```

## Guarantees

1. The three artifact slots are always present, with `type = "artifact"`.
2. `options` lists every equippable bank artifact for each artifact slot; the
   same code may appear in several slots' option lists (it is the same bank
   item).
3. `best` never names the same artifact code in two artifact slots, even when
   the bank holds several copies.
4. An artifact code worn in any artifact slot is never proposed as `best` for
   another artifact slot.
5. `best` is set only when its score is strictly above that slot's worn score.
6. `bankKnown = false` → every `options` list is empty and every `best` is null;
   worn items are still reported.

## Errors (unchanged)

| Cause | Status |
|---|---|
| Blank character/monster | 400 |
| Unknown character or monster | 404 |
| Game API failure | 502 |

## Example

Bank holds two copies of one artifact, character wears none:

- `artifact1.best` = the artifact
- `artifact2.best` = null
- `artifact3.best` = null
