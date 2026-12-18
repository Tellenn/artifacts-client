# Contract: upstream item actions and their client mapping

Facts from the OpenAPI spec served at `https://api.artifactsmmo.com/openapi.json`
(verified 2026-12-18). The game is the oracle: these shapes are copied, not
assumed.

## Character actions (this repo: `api/actions/CharacterActionsApi.kt`)

### Destroy an item

```http
POST /my/{name}/action/delete
Authorization: Bearer <token>
Content-Type: application/json

{ "code": "iron_ore", "quantity": 2 }
```

- Request: `SimpleItemSchema` (`code` pattern `^[a-zA-Z0-9_-]+$`, `quantity` integer `>= 1`).
- 200 `DeleteItemResponseSchema` → `data: DeleteItemSchema { cooldown, item: SimpleItemSchema, character: CharacterSchema }`.
- Errors: 422 (invalid payload), 478 (missing required item(s)), 486 (action already in progress), 498 (character not found), 499 (cooldown).

Client mapping: `CharacterActionsApi.delete(character, code, quantity): DeleteItemActionData`,
through `act(character)` like every action (the timegate consumes the cooldown).

### Use an item

```http
POST /my/{name}/action/use

{ "code": "small_health_potion", "quantity": 3 }
```

- Request: `SimpleItemSchema`.
- 200 `UseItemResponseSchema` → `data: UseItemSchema { cooldown, item: ItemSchema, character: CharacterSchema }`.
- Errors: 403 (commercial features disabled), 404 (item not found), 422, 476 (this item is not a consumable), 478, 486, 496 (conditions not met), 498, 499.

Client mapping: `CharacterActionsApi.use(...)` already exists (`UseItemActionData`).

## Shared request model

Both bodies are the same `SimpleItemSchema`, so `UseItemRequest` becomes one
`ItemActionRequest(code, quantity)` used by both calls (single caller today:
grep before renaming, per the repo rule).

## Bank actions (unchanged, reused by the errand)

- `POST /my/{name}/action/bank/withdraw/item` - body `[SimpleItemSchema]`, answered with the post-action character (wrapped by `BankService.withdraw`, which clamps to free bag space and keeps the mirror exact).
- `POST /my/{name}/action/bank/deposit/item` - body `[SimpleItemSchema]` (wrapped by `BankService.depositAll`).

## Orchestration invariants

- The character must stand on a bank tile for the bank calls; the errand moves it there first.
- The item must be in the character's inventory for delete/use: the errand withdraws it first.
- No automatic retry of delete/use: a 4xx is reported, a 499 waits out the timegate like any action, and a 429 is the pacer's business (bounded retries, never a duplicate of a completed action).
