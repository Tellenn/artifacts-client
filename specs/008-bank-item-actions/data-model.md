# Data Model: Bank item destroy and use actions

## Overview

No new persistence. The feature extends the in-memory manual-order lane with two
order kinds and one upstream action model. The shared bank contents stay in the
existing `bank_state` mirror (`BankState`), which every bank call keeps exact.

## 1. Manual order kind (`command/ManualCommand.kt`)

`ManualOrder` gains two values:

| Value | Meaning | Required command fields |
|-------|---------|-------------------------|
| `BANK_USE` | Withdraw N units of an item from the bank and use them on one crew member | `code`, `quantity`; optional `character` |
| `BANK_DESTROY` | Withdraw N units of an item from the bank and destroy them | `code`, `quantity`; optional `character` |

Validation (in `ManualCommand.validated`):
- `code` is required and non-blank.
- `quantity` is required and strictly positive (`> 0`).
- `character`, when present, is non-blank (the roster check stays in the lane's
  routing, as for every order).

`objectiveDetail()` renders `code ×quantity` like the other orders.

## 2. Manual command request (REST body)

```text
{ "code": "<item code>", "quantity": <int >= 1>, "character": "<crew member, optional>" }
```

The existing optional `Idempotency-Key` header applies unchanged.

## 3. Manual task report (existing `command/ManualTaskReport.kt`)

Unchanged shape; the two orders reuse it.

| Field | Content for these orders |
|-------|--------------------------|
| `id` | the lane's sequence id |
| `order` | `BANK_USE` or `BANK_DESTROY` |
| `command` | the validated request |
| `runner` | the crew member the order was routed to |
| `state` | lifecycle below |
| `submittedAt` / `finishedAt` | instants |
| `detail` | on success, e.g. `used 3 ×"small_health_potion" (hp 40 → 85)` or `destroyed 2 ×"iron_ore"`; on failure, the cause |

### Lifecycle

```text
submitted ──> QUEUED ──(runner's next pass)──> RUNNING ──> DONE
                  │                              │
                  │                              └────> FAILED
                  └──(DELETE while queued)──> CANCELLED
```

`WAITING` is not produced by these orders: there is no material acquisition to
wait for (a stock shortfall is a failure, not a wait).

## 4. Upstream action models (`api/model/action`)

`ItemActionRequest` (shared by use and delete, the upstream `SimpleItemSchema`):

```text
ItemActionRequest { code: String, quantity: Int }
```

`DeleteItemActionData` (upstream `DeleteItemSchema`):

```text
DeleteItemActionData {
  cooldown: Cooldown,
  item: SimpleItem,     // what was destroyed
  character: Character, // post-action state
}
```

`UseItemActionData` already exists (cooldown, item, character).

## 5. Bank errand result (`services/BankItemActionService`)

```text
BankItemErrand(
  action: DISMANTLE | CONSUME,
  code: String,
  quantity: Int,
  runner: String,
  summary: String,   // the detail reported on success
)
```

Failures are exceptions with an explicit cause, surfaced in the report's
`detail`:

| Failure | Detail (example) |
|---------|------------------|
| Bag cannot hold the requested units | `only 12 of 20 units fit in "Tellenn"'s bag` |
| Bank stock shrank before execution | `the bank holds 4 of the requested 10 ×"iron_ore"` |
| The game refuses the use | `"iron_sword" is not a consumable (476)` |
| The character cannot act | the game's message (cooldown, conditions, …) |
| Re-banking after a failure also failed | `10 ×"iron_ore" left in "Tellenn"'s bag: <cause>` |

## 6. Invariants

- **Exact quantity**: the withdrawn, used or destroyed quantity is exactly the
  confirmed one; the game's answer is the authority.
- **Conservation**: after any outcome, every unit is in the bank, in the bag
  (reported) or destroyed/consumed - never unaccounted.
- **Bank mirror**: after a withdrawal and any re-bank, `BankState` matches the
  game (deltas on success, resync on failure).
- **One action per order**: no automatic retry of delete/use.
- **Bag clamp**: a withdrawal never exceeds free bag space (`InventoryFill`).
