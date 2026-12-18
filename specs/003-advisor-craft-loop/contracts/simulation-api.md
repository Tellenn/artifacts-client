# Contract: simulation API

Base path `/simulation` (`SimulationController`). No auth, same reverse proxy as
the report API. Read-only: free game reads and local CPU simulation only.

## POST /simulation/local

The existing endpoint. Request unchanged:

```json
{
  "character": "Cloud",
  "monster": "chicken",
  "runs": 100,
  "seed": 42,
  "includeLogs": false,
  "gear": { "weapon": "iron_sword", "ring1": "life_ring" },
  "potions": { "small_life_potion": 5 }
}
```

`gear` accepts exactly the 13 equipment wire names; each code must be an item
of that slot's type. `potions` holds at most two stacks. Both are optional.

Response: the existing `SimulationView` fields (`characterName`, `monsterName`,
`battles`, `wins`, `losses`, `winRate`, `hpLeft*`, `turnsToWinMean`,
`consumablesTaken`, `executionMillis`, `xpMean`, `goldMean`, `drops`,
`sampleBattle`) plus the new loadout block:

```json
{
  "characterName": "Cloud",
  "monsterName": "Chicken",
  "battles": 100,
  "wins": 100,
  "losses": 0,
  "winRate": 100.0,
  "...": "existing fields",
  "loadout": {
    "slots": [
      { "slot": "weapon", "code": "iron_sword", "name": "Iron Sword", "source": "OVERLAY" },
      { "slot": "rune", "code": null, "name": null, "source": "WORN" },
      { "slot": "shield", "code": "wooden_shield", "name": "Wooden Shield", "source": "WORN" },
      { "slot": "ring1", "code": "life_ring", "name": "Life Ring", "source": "OVERLAY" }
    ],
    "potions": [
      { "code": "small_life_potion", "name": "Small Life Potion", "quantity": 5 }
    ]
  }
}
```

Rules:

- `slots` has all 13 slots in canonical order (`weapon`, `rune`, `shield`,
  `helmet`, `body_armor`, `leg_armor`, `boots`, `ring1`, `ring2`, `amulet`,
  `artifact1`, `artifact2`, `artifact3`); empty slots have null `code`/`name`
  and source `WORN`.
- `source` is `OVERLAY` exactly for the slots the request named.
- `potions` is the request override when sent, else the equipped stacks; each
  stack starts every simulated battle full.
- Names come from the cached item catalog, not extra game reads.

Errors: `400` invalid body/slot/type/quantity, `404` unknown character,
monster or item code, `502` upstream game API failure.

## POST /simulation/gear-plan

New read-only plan. No simulation, no game action, no character or bank
mutation.

Request:

```json
{ "character": "Cloud", "monster": "chicken" }
```

Both are required. Response:

```json
{
  "character": "Cloud",
  "monster": "chicken",
  "monsterName": "Chicken",
  "bankKnown": true,
  "slots": [
    {
      "slot": "weapon",
      "type": "weapon",
      "worn": { "code": "wooden_stick", "name": "Wooden Stick", "level": 1, "score": 3, "stock": 0 },
      "options": [
        { "code": "iron_sword", "name": "Iron Sword", "level": 5, "score": 24, "stock": 1 }
      ],
      "best": "iron_sword"
    },
    {
      "slot": "ring1",
      "type": "ring",
      "worn": null,
      "options": [],
      "best": null
    }
  ]
}
```

Rules:

- `slots` has all 13 slots in canonical order.
- `options` keeps items of the slot's type, `level <= character.level`,
  `stock > 0`, sorted by `score` descending then `code`; `score` is
  `GearScoring.combatAgainst(item, monster)`.
- `best` is the highest-score option strictly above the worn item's score, and
  each `best` consumes one stock unit in slot order, so `ring1`/`ring2` and
  `artifact1..3` never pick the same unit.
- `worn.stock` is 0 (it is worn, not banked) and `worn.score` is its score
  against the monster.
- `bankKnown: false` when the bank read failed: `options` empty and `best`
  null for every slot, worn items still reported.

Errors: `400` missing/blank field or invalid monster code, `404` unknown
character or monster, `502` upstream game API failure.
