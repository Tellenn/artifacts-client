# Contract: report queue and objectives API

The front-end contract of the report endpoints touched by this feature. All
endpoints are GET-only, unauthenticated at the app level (reverse proxy in
deployment), and read in-memory state — no game call, no Mongo read.

## `GET /report/queue`

A JSON array of chunk rows, ordered by item code then id.

```json
[
  {
    "id": 42,
    "requester": "Renoir",
    "itemCode": "iron_ore",
    "quantity": 17,
    "goal": "iron_bar",
    "banked": 0,
    "carried": 41,
    "state": "LOCKED",
    "claimedBy": "Renoir"
  }
]
```

| Field | Type | Invariant |
|-------|------|-----------|
| `id` | number | unique among live chunks |
| `requester` | string | roster name |
| `itemCode` | string | the needed item |
| `quantity` | number | `1..80` |
| `goal` | string \| null | final item served |
| `banked` | number | `0 <= banked <= quantity` |
| `carried` | number | `>= 0`; live estimate, never used for completion |
| `state` | `"OPEN" \| "LOCKED"` | |
| `claimedBy` | string \| null | non-null iff `state == "LOCKED"` |

**Compatibility**: `carried` is additive. Consumers must ignore unknown
fields; every existing field keeps its meaning.

## `GET /report/objectives`

A JSON array of `CharacterObjectiveView`, one per roster member in roster
order:

```json
[
  {
    "character": "Renoir",
    "kind": "WORK",
    "label": "Je récolte iron_ore pour Renoir (17/17)",
    "updatedAt": "2026-12-18T10:00:00Z"
  }
]
```

- `kind` ∈ `MANUAL`, `WORK`, `RAID`, `EVENT`, `JOB`, `IDLE` (resolution
  priority in that order).
- `WORK` label grammar:
  `Je récolte <itemCode> pour <requester> (<secured>/<quantity>)` with
  `secured = min(quantity, banked + carried)`.
- Invariants: the shown numerator never exceeds the denominator; it is never
  `0/N` while the claimer carries at least `N` units of the item; `IDLE` keeps
  the label `Au repos` and a null `updatedAt`.
- `GET /report/status` embeds the same label per loop (`LoopStatus.objective`).

## Non-goals

- No new endpoint, query parameter or response envelope.
- No change to `/report/queue/progress` (the ledger still counts clamped
  delivered units).
- No change to authentication, content type or polling model.
