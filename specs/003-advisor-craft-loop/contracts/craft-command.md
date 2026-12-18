# Contract: craft command

Part of the manual command API (`/commands`, `CommandController`). No auth, same
reverse proxy. A craft order is a `ManualOrder.CRAFT` in the one manual lane
(`ManualTaskService`), like GE, merchant, gather, fight and grind.

## POST /commands/craft → 202

```json
{ "code": "iron_sword", "quantity": 1, "character": "Renoir" }
```

- `code` required: an item code known to the catalog with a recipe.
- `quantity` optional, default 1, positive; the existing craft service refuses a
  quantity the bag cannot cover before any game action.
- `character` optional route override, validated against the roster.
- `Idempotency-Key` header supported like every manual order.

The recipe's craft skill routes the runner unless `character` overrides:
`weaponcrafting`, `gearcrafting`, `jewelrycrafting`, `woodcutting`, `mining` →
the crafter; `alchemy`, `cooking` → the alchemist.

Response: the `ManualTaskReport` of the order, state `QUEUED`:

```json
{
  "id": 41,
  "order": "CRAFT",
  "command": { "code": "iron_sword", "quantity": 1, "character": null },
  "runner": "Renoir",
  "state": "QUEUED",
  "submittedAt": "2026-12-18T10:00:00Z",
  "finishedAt": null,
  "detail": null
}
```

Submitting flags the runner's one-shot interrupt: the running action completes,
the pass unwinds, the next pass runs the order at the Manual priority.

Errors: `400` missing/blank code, unknown character, unknown item, item without
recipe, non-positive quantity, `404` no such item from the game catalog.

## Execution semantics

The order's pass:

1. reads the fresh character (the pass already does), releases nothing it does not hold;
2. if the bank already holds `quantity` of `code` → `DONE`,
   detail `already in bank: N ×"code"` (no craft);
3. runs `MaterialCrafter.craft(character, code, quantity)` (the one acquisition
   ladder: bank first, refine banked intermediates, delegate the producible
   shortfall to the shared pool, merchant-buy or self-gather only what nobody
   supplies);
4. crafted → `DONE`, detail `crafted N ×"code"`;
5. delegated materials (pool chunks with this runner and `goal = code`) →
   `WAITING`, detail `waiting for materials: item ×n, …`, the order returns to
   the back of the lane;
6. no craft and nothing delegated → `FAILED` with the cause (abandoned
   material, unpayable merchant price, …);
7. an exception (unknown recipe, skill too low, API refusal, interruption) →
   `FAILED` with the cause, nothing queued.

`WAITING` is not terminal: the next pass retries it and it becomes `DONE` when
the materials are banked. It never blocks other orders (back of the lane).

## GET /commands/craft

The recent `CRAFT` reports, newest first (the `/commands/manual` list filtered
by order). Each report keeps the shape above with its latest state, plus:

- `WAITING` while materials are delegated;
- `RUNNING` while the pass executes it;
- `DONE`, `FAILED` or `CANCELLED` when over.

## DELETE /commands/manual/{id}

Cancels a `QUEUED` or `WAITING` order: it leaves the lane, reads `CANCELLED`,
never runs again, and its OPEN pool chunks for `goal = code` are released (a
LOCKED chunk finishes its work and banks). `409` when it is running or over.

## State machine

```
QUEUED → RUNNING → DONE
   ↑         ├──→ FAILED
   │         └──→ WAITING ──(next pass)──→ RUNNING
QUEUED|WAITING ──(DELETE)──→ CANCELLED
```

The queue is in memory: a restart drops every craft order (the bank is the
persistence layer), and the pool's chunks expire on their own.
