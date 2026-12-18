# Contract: Advisor API

Read-only HTTP surface of the combat craft advisor. JSON in, JSON out, no
authentication (same trust as `/report` and `/simulation`: behind the deployment
reverse proxy).

## `POST /advisor/crafts`

Semantically a query (safe and idempotent for a given seed), POST-bodied because
the parameter set is open-ended.

### Request

```json
{
  "monster": "chicken",
  "character": "Cloud",
  "maxSetSize": 2,
  "craftableNow": false,
  "seed": 42
}
```

| Field | Required | Default | Rules |
|---|---|---|---|
| `monster` | yes | — | Existing monster code |
| `character` | no | the fighter | A crew member name |
| `maxSetSize` | no | `2` | `1..3` |
| `craftableNow` | no | `false` | Only report bank-covered candidates |
| `seed` | no | generated | Any long; echoed in the response |

### Response `200`

```json
{
  "query": { "monster": "chicken", "character": "Cloud", "maxSetSize": 2, "craftableNow": false },
  "seed": 42,
  "baselineWinnable": false,
  "recommendations": [
    {
      "rank": 1,
      "setSize": 1,
      "items": [
        {
          "code": "copper_sword",
          "name": "Copper Sword",
          "slot": "weapon",
          "quantity": 1,
          "craftableNow": true,
          "missingMaterials": []
        }
      ],
      "battles": 30,
      "wins": 28,
      "winRate": 93.3,
      "meanTurns": 12.4
    }
  ],
  "bestAttempt": null,
  "bounds": {
    "candidates": 42,
    "loadoutsSimulated": 120,
    "maxSetSize": 2,
    "truncated": false
  },
  "unsupported": null,
  "notes": [
    "Food is not modelled by the battle simulator and was not ranked."
  ]
}
```

Response rules:

- `recommendations` only contains candidates with `winRate == 100` (all 30
  battles won, a deliberately stricter gate than the crew's runtime 90%), ranked
  by smallest `setSize`, then lowest `meanTurns`, then material
  availability.
- `bestAttempt` is the best non-winning entry when `recommendations` is empty;
  both empty is impossible except for an unsupported encounter.
- `bounds` is always present and states the search that was actually run; a
  `truncated: true` means the answer is a bounded best, not a proof.
- `unsupported` is non-null for group-only monsters (boss/raid boss) and
  non-fightable content codes; then `recommendations` is empty.
- A consumable line carries `slot: "potion"` and a `quantity` stack size.

### Errors

| Status | Cause |
|---|---|
| `400` | Malformed body, unknown monster, unknown character, `maxSetSize` out of range |
| `404` | The game API reports the monster/character missing |
| `502` | A game read failed upstream |

Same mapping as `SimulationController`: a `GameApiException` with 404 stays 404,
any other game failure is 502.
