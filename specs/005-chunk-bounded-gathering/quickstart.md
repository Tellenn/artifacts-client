# Quickstart: validating chunk-bounded gathering

Prerequisites: JDK 25 and the Maven wrapper (`./mvnw`) at the repo root. Unit
tests need no MongoDB, no game token and no network: the test context is
inert and every game call is a scripted double.

## 1. Targeted regression tests

Run after the implementation; each class pins one layer.

```bash
./mvnw test -Dtest=InventoryFillTest
./mvnw test -Dtest=InterCharacterBusTest
./mvnw test -Dtest=ProductionServiceTest
./mvnw test -Dtest=RoamingCombatServiceTest
./mvnw test -Dtest=ResourceProductionTest
./mvnw test -Dtest=FighterJobTest
./mvnw test -Dtest=ObjectiveServiceTest
```

Expected: all green.

## 2. Acceptance walk-through (unit level)

Read the tests named here for the exact scripted payloads; the expectations
are the spec's success criteria.

| Scenario | Test to run | Expected |
|----------|-------------|----------|
| A 17-unit chunk with a 110-unit bag gathers 17, banks, completes (SC-001) | `ResourceProductionTest` "a small chunk gathers only its need, not a bag" | at most 17 + one action's yield gathered; chunk gone after the bank |
| 10 units already carried ⇒ only 7 gathered (SC-004) | `ResourceProductionTest` "carried units count toward the chunk" | 7 gather actions max |
| Already carrying the need ⇒ zero gather actions | `ResourceProductionTest` "a chunk already covered by carried units banks without gathering" | no `action/gathering` request; chunk completed |
| Label shows live progress, capped (SC-002, SC-003) | `ObjectiveServiceTest` "a locked chunk shows carried progress capped at its quantity" | `(17/17)` for 41 carried, `(15/17)` for 10 banked + 5 carried |
| Concurrent withdrawal cannot stall the chunk (SC-006) | `ResourceProductionTest` "another character's withdrawal does not stall the served chunk" | chunk completes on the first bank |
| An 80-unit need still spans passes (SC-005) | `ResourceProductionTest` "a chunk spans passes and completes when its quantity is banked" | lock kept after pass 1, completed after pass 2 |

## 3. Full gate

```bash
./mvnw test
```

Expected: the whole suite green, no real sleeps, no token or Mongo needed.

## 4. Optional live check

Only with the environment's `ARTIFACTS_API_TOKEN` and a reachable MongoDB
(never hardcode or print the token):

```bash
./mvnw spring-boot:run
```

Watch the report endpoints while a gatherer serves a small chunk:

```bash
curl -s localhost:8080/report/queue | jq '.[] | {itemCode, quantity, banked, carried, state}'
curl -s localhost:8080/report/objectives | jq '.[] | select(.kind=="WORK")'
```

Expected:

- the objective numerator climbs while the bag fills and never exceeds the
  denominator (`17/17`, not `41/17`);
- a character already carrying the need completes it at the next bank with no
  extra gather;
- the log line `works ... chunk` is followed by a bounded number of gather
  actions instead of a full bag when the need is small;
- no new `497 inventory full` or `478` retry loop appears in
  `GET /report/errors`.

## 5. Documentation check

The same change must update `docs/bugs.md` (one entry: symptom, root cause,
fix, regression test), `docs/objects.md` (the `CharacterObjective` and
`WorkChunk` entries) and the roadmap #4 decision note. Grep for stale
"one bag-pass" wording:

```bash
rg -n "bag-pass|banked progress" docs src/main
```
