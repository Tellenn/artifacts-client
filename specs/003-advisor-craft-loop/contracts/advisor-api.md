# Contract: advisor API (extension)

Base path `/advisor` (`AdvisorController`). Read-only: free game reads, the
bank cache and local simulation; it never crafts, equips, buys, moves or fights.
This file extends the 001 contract (`specs/001-combat-craft-advisor/contracts/advisor-api.md`)
additively.

## POST /advisor/crafts

Request (existing fields plus `gear`):

```json
{
  "monster": "chicken",
  "character": "Cloud",
  "maxSetSize": 2,
  "craftableNow": false,
  "seed": 42,
  "gear": { "weapon": "iron_sword" }
}
```

- `gear` is optional and follows the simulation's rules: the 13 wire slot
  names, non-blank codes, and each code's catalog type must match the slot.
  It is applied to the character baseline before the candidate pool is built,
  so an overlaid item counts as worn (never proposed again).
- `monster` is required; `character` defaults to the fighter; `maxSetSize` is
  1..3 (default 2).

Response: the existing `AdvisorReportView` (`query`, `seed`,
`baselineWinnable`, `recommendations`, `bestAttempt`, `bounds`, `unsupported`,
`notes`) with:

- `query.gear`: the overlay echoed back (empty object when none), so a report
  stays reproducible from its own body.
- every `recommendations[].items[]` (and `bestAttempt`'s) gains `level`,
  `craftSkill` and `recipe`:

```json
{
  "code": "iron_sword",
  "name": "Iron Sword",
  "level": 12,
  "slot": "weapon",
  "quantity": 1,
  "craftableNow": false,
  "missingMaterials": { "iron_bar": 2 },
  "craftSkill": "weaponcrafting",
  "recipe": [
    { "code": "iron_bar", "name": "Iron Bar", "quantity": 3, "banked": 1, "missing": 2 },
    { "code": "ash_plank", "name": "Ash Plank", "quantity": 1, "banked": 1, "missing": 0 }
  ]
}
```

Rules:

- `recipe` lists the direct recipe materials of the item multiplied by the
  recommended quantity; `banked = min(bank stock, quantity)`; `missing =
  quantity - banked`. An unknown bank (read failed) reports `banked = 0` and
  `missing = quantity` with the existing bank-unknown note, never a false
  "craftable now".
- `craftSkill` is the catalog skill name lowercased (`weaponcrafting`,
  `gearcrafting`, `jewelrycrafting`, `woodcutting`, `mining`, `alchemy`,
  `cooking`), null when the item has no recipe.
- `level` is the item's catalog level; the ranking lists the weakest winning set
  first, so the list reads as a cheapest-first ladder.
- `missingMaterials` is kept as the 001 map summary.
- The pool is the whole usable catalog (not only craftable items): an item with
  no recipe, or above the crew's craft level, may be recommended with
  `craftableNow: false`, `craftSkill` set or null, and its recipe lines when it
  has one.
- Every existing verdict and note is unchanged; the 100% over 30 battles gate
  is unchanged.

Errors: `400` invalid query/slot/type/set size, `404` unknown monster,
character or item code, `502` upstream game API failure.
