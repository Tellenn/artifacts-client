# Phase 0 Research: Bank item destroy and use actions

## R1. Upstream: no bank-level action exists

- **Finding**: the OpenAPI spec (v9.0.0 shape served at `https://api.artifactsmmo.com/openapi.json`) exposes only character-level item actions:
  - `POST /my/{name}/action/delete` ("Action Delete Item"), body `SimpleItemSchema {code, quantity}`, 200 `DeleteItemSchema {cooldown, item, character}`; errors 422, 478 (missing items), 486 (action in progress), 498 (character not found), 499 (cooldown).
  - `POST /my/{name}/action/use`, body `SimpleItemSchema`, 200 `UseItemSchema {cooldown, item, character}`; errors 403, 404, 422, 476 ("This item is not a consumable."), 478, 486, 496 (conditions not met), 498, 499.
  - No bank-scoped destroy or use endpoint exists; the bank endpoints only deposit, withdraw and expand.
- **Decision**: a crew member withdraws the requested units from the bank, then runs the character action; the backend orchestrates the round trip.
- **Rationale**: the bank is shared storage, the action is per character; this is the only upstream-valid path.
- **Alternatives considered**: none upstream. Trying to "delete from the bank" directly has no endpoint.

## R2. Where the orchestration lives

- **Decision**: two new `ManualOrder` kinds (`BANK_USE`, `BANK_DESTROY`) served by the existing manual lane, with the withdraw → act → recover sequence in a small `services/BankItemActionService`.
- **Rationale**: the lane already provides queueing behind a busy crew, interrupt/preemption at the Manual priority, `Idempotency-Key` replay, cancellation of queued orders, `?wait=true`, and a bounded report history - exactly what the spec's FRs require. The service isolates the risky sequence (money-like shared stock) for focused tests instead of growing `ManualTaskService` further.
- **Alternatives considered**: a synchronous REST endpoint doing the trip in the request thread (rejected: a bank walk plus a timegated action outlives an HTTP request, and there is no queue, cancel or report); a new engine objective (rejected: duplicates the manual ladder); teaching `BankService` to use/delete (rejected: it is deliberately low-level bank-only).

## R3. Runner routing

- **Decision**: route the two orders to the alchemist by default - the manual lane's odd-job runner, as fishing already does - and honour `ManualCommand.character` as the override.
- **Rationale**: no role owns bank errands and any character can do them. The override matters when the item should be consumed by a specific character (e.g. the fighter drinking a potion before a fight).
- **Alternatives considered**: picking the least-busy character (rejected: the lane has no cross-lane availability state, and routing is role-based today); always the fighter (rejected: usually in combat, and use is not combat-only).

## R4. Bag space: refuse with details, never split

- **Decision**: bank everything first, then compare `InventoryFill.freeSlots(character)` with the requested units; if fewer fit, fail the order with "only N of M units fit in {name}'s bag" (N computed after banking). No splitting, no clamping.
- **Rationale**: the clarified answer of the spec; a split use would apply the effect several times and a split destroy would span passes, while a clamp would silently do less than confirmed. It also keeps the 497 retry bug class out.
- **Alternatives considered**: splitting across trips (rejected), clamping to what fits (rejected).

## R5. Bank stock re-validation and the shortfall race

- **Decision**: read `BankState.contents()` immediately before the withdrawal, but treat the game's answer as the authority: a `BankStockShortfall` (thrown by `BankService.withdraw` after the state was resynced) fails the order with the requested and remaining stock, no retry.
- **Rationale**: another character can withdraw between the read and the call; the game's 478 is the final word, and a retry with fewer units would execute a quantity the operator never confirmed.
- **Alternatives considered**: trusting the mirror only (rejected: a race), retrying with a reduced quantity (rejected).

## R6. Recovery after a partial failure

- **Decision**: wrap the delete/use in try/catch; on any failure, deposit the withdrawn units back at the bank (best effort) and report either "re-banked N × code" or, when that deposit also fails, the exact units left in the character's bag. A successful use consumed them; a successful destroy removed them. Never retry the action itself.
- **Rationale**: the spec's no-unit-lost rule (FR-010); a retried use could double-apply an effect, and a retried delete could fail anyway.
- **Alternatives considered**: leaving the units in the bag silently (rejected: they would vanish from the bank view), automatic retry (rejected: not idempotent upstream).

## R7. Order and report shape

- **Decision**: `POST /commands/bank-use` and `POST /commands/bank-destroy` with `{code, quantity, character?}`; the answer is the existing `ManualTaskReport` (202), with `QUEUED`, `RUNNING`, then `DONE`/`FAILED`, plus the existing `GET /commands/manual/{id}?wait=true` and `DELETE /commands/manual/{id}`.
- **Rationale**: one report shape for every manual errand; the front already polls it.
- **Alternatives surfaced**: a separate action report store (rejected: duplicates the lane).

## R8. Activity history

- **Decision**: the manual report history (last 50 orders) is the authoritative record of these actions; the game's `account_log` notifications, when emitted, continue to appear in `GET /report/history` unchanged. No new history store.
- **Rationale**: the lane is in memory by design (#12/#17), and adding a parallel audit log would duplicate it. The detail line names the action, item and quantity.
- **Alternatives considered**: persisting these orders in Mongo (rejected: manual orders do not survive a restart by decision); a dedicated history collection (rejected: same reason).

## R9. Bank view freshness

- **Decision**: the front keeps reading `GET /report/bank`; after an action it refetches on its normal poll and the mirror already reflects the withdrawal delta (kept exact by `BankState`, resynced on any failed bank call). No new read endpoint.
- **Rationale**: the bank report is the existing contract; the action's withdrawal is a real bank delta applied to the same mirror.
- **Alternatives considered**: pushing an SSE event (rejected: the stream carries character snapshots, and bank refresh is already a poll).

## R10. Test strategy

- **Decision**: unit tests for `BankItemActionService` (success for both actions, bag-space refusal, refused use re-banks, shortfall race, failed re-bank reports the location), routing and idempotency tests in `ManualTaskServiceTest`, route tests in `CommandControllerTest`, validation in `ManualCommandTest`, and the delete payload in `GameApiRealPayloadTest`.
- **Rationale**: constitution VIII plus the spec's acceptance scenarios; each is a regression test for a concrete failure class.
