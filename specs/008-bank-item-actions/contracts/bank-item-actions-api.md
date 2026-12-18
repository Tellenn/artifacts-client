# Contract: bank item actions API

The REST surface this backend exposes to the report front-end for the two bank
actions. It reuses the manual command lane; no new report read is introduced
(the bank list stays `GET /report/bank`, item names stay `GET /report/items`).

## POST /commands/bank-destroy

Destroy a quantity of one bank item.

```http
POST /commands/bank-destroy
Content-Type: application/json
Idempotency-Key: <optional>

{ "code": "iron_ore", "quantity": 2, "character": "Tellenn" }
```

- `code` (required): item code.
- `quantity` (required): integer `>= 1`.
- `character` (optional): crew member override; omitted, the lane routes to the
  alchemist (the odd-job runner).
- `Idempotency-Key` (optional): a retried submission with the same key replays
  the original report instead of queueing twice; reusing a key for a different
  order is a 400.

**202 Accepted**

```json
{
  "id": 12,
  "order": "BANK_DESTROY",
  "command": { "code": "iron_ore", "quantity": 2, "character": "Tellenn" },
  "runner": "Tellenn",
  "state": "QUEUED",
  "submittedAt": "2026-12-18T12:00:00Z",
  "finishedAt": null,
  "detail": null
}
```

**400 Bad Request** when `code` is missing/blank, `quantity` is missing or not
positive, `character` is unknown, or the idempotency key was reused for a
different order.

## POST /commands/bank-use

Use a quantity of one bank item on the runner. Same body, statuses and errors as
`bank-destroy`; the report's `order` is `"BANK_USE"`.

```http
POST /commands/bank-use

{ "code": "small_health_potion", "quantity": 3 }
```

The game decides whether the item is consumable: an item it refuses fails the
order (state `FAILED`) with the game's reason, and the units are re-banked.

## Following an order

- `GET /commands/manual/{id}` - the current report.
- `GET /commands/manual/{id}?wait=true&timeoutSeconds=120` - waits for a terminal state (bounded by the timeout, max 300 s).
- `DELETE /commands/manual/{id}` - cancels a still-queued order (`CANCELLED`); 409 once it runs, 404 when unknown.

## Report states

`QUEUED` → `RUNNING` → `DONE` | `FAILED`; `CANCELLED` from `QUEUED` only.
`detail` carries the summary on success (`destroyed 2 ×"iron_ore"`,
`used 3 ×"small_health_potion"`) or the cause on failure:

- `only N of M units fit in "<runner>"'s bag`
- `the bank holds N of the requested M ×"<code>"`
- the game's refusal, e.g. `"iron_sword" is not a consumable (476)`
- `N ×"<code>" left in "<runner>"'s bag: <cause>` when re-banking also failed

## Front-end duties

- Offer both actions on each bank stack, with a quantity bounded by the bank stock and a whole-stack shortcut.
- Confirm before submitting, naming the item (name and code), quantity and runner; destroy's confirmation is unmistakable.
- Submit only to this API; never call the game API.
- Refresh `GET /report/bank` after the order ends; the mirror already applied the withdrawal.
