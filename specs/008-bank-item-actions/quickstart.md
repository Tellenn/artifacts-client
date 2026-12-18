# Quickstart: Bank item destroy and use actions

Validation guide for the feature. Details live in [spec.md](./spec.md),
[data-model.md](./data-model.md) and [contracts/](./contracts/).

## Prerequisites

- JDK 25; the Maven wrapper is enough (`./mvnw`).
- Automated tests need neither MongoDB nor a token (the test context stays inert).
- A live run needs MongoDB on `localhost:27017` and `ARTIFACTS_API_TOKEN` exported.
- Front-end validation needs the sibling report application (`artifacts-front`)
  running against this backend.

## 1. Automated validation

```bash
./mvnw test
```

Targeted while iterating:

```bash
./mvnw test -Dtest='BankItemActionServiceTest,ManualTaskServiceTest,ManualCommandTest,CommandControllerTest,GameApiRealPayloadTest'
```

Expected: all green, including the regression cases below.

| Case | Expected |
|------|----------|
| Destroy 2 units with a bank holding 5 | the order ends `DONE`, `detail` = `destroyed 2 ×"…"`, the mirror holds 3 |
| Use 3 consumables | `DONE`, the effect is in the post-action character, the mirror holds N-3 |
| Request 20 units, bag fits 12 | `FAILED`, `only 12 of 20 units fit in "…"'s bag`, no withdrawal |
| Bank holds 4 of a requested 10 | `FAILED`, `the bank holds 4 of the requested 10 ×"…"`, nothing destroyed |
| The game refuses the use (476) | `FAILED` with the game's reason, the units are back in the bank |
| Re-banking also fails | `FAILED`, the detail names the units left in the bag |
| Same submission sent twice with one `Idempotency-Key` | one order, the second answer replays the first report |
| Crew busy | the order is `QUEUED`, then runs on the runner's next pass |
| `DELETE /commands/manual/{id}` while queued | `CANCELLED`, never executed |

## 2. Live validation (real game, real bank)

With the bank holding a known stack (check the front or `GET /report/bank`):

```bash
./mvnw spring-boot:run
```

```bash
# Destroy one unit
curl -s -X POST localhost:8080/commands/bank-destroy \
  -H 'Content-Type: application/json' \
  -d '{"code":"<code>","quantity":1}'

# Follow it to the end
curl -s 'localhost:8080/commands/manual/<id>?wait=true&timeoutSeconds=180'

# The bank reflects the removal
curl -s localhost:8080/report/bank
```

```bash
# Use one consumable
curl -s -X POST localhost:8080/commands/bank-use \
  -H 'Content-Type: application/json' \
  -d '{"code":"<consumable code>","quantity":1}'
```

Expected:
- 202 with a `QUEUED` report, then `DONE` with the summary.
- `GET /report/bank` shows the stack reduced by exactly the requested quantity.
- `GET /report/history` shows the game's log entry for the action when the game emits one.
- Destroying a non-existent quantity is refused, never partially executed.

## 3. Front-end validation (sibling repo)

In the bank view:
1. Each stack offers **Détruire** and **Utiliser**.
2. Choosing Détruire opens a confirmation naming the item (name and code), the quantity and the runner; cancelling changes nothing.
3. A quantity larger than the stack cannot be entered; the whole stack is one shortcut.
4. Confirming shows the order's progress and final outcome; the bank list updates after it.
5. Using an equipment item fails with an explicit reason and the item is still in the bank.
6. Destroying with a full crew queues the order; it is visible and cancelable.
