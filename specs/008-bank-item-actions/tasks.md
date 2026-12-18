# Tasks: Bank item destroy and use actions

**Input**: Design documents from `specs/008-bank-item-actions/`

**Prerequisites**: [plan.md](./plan.md), [spec.md](./spec.md), [research.md](./research.md), [data-model.md](./data-model.md), [contracts/](./contracts/)

**Tests**: included. The project constitution (VIII) and AGENTS.md require a test at every new seam, and plan.md lists the test files.

**Organization**: tasks are grouped by user story so each increment can be implemented, tested and delivered on its own.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: can run in parallel (different files, no dependency on an incomplete task)
- **[Story]**: which user story (US1, US2, US3)
- Every task names its exact file path

## Path Conventions

Single Spring Boot module: `src/main/kotlin/com/tellenn/artifacts/`, `src/test/kotlin/com/tellenn/artifacts/`, and the feature documents under `specs/008-bank-item-actions/`.

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: pin the upstream contract and normalize the shared request shape before any story.

- [X] T001 [P] Verify the upstream `action/delete` and `action/use` schemas against `https://api.artifactsmmo.com/openapi.json` and refresh `specs/008-bank-item-actions/contracts/game-api-actions.md` if anything drifted.
- [X] T002 Rename `UseItemRequest` to `ItemActionRequest` in `src/main/kotlin/com/tellenn/artifacts/api/model/action/CharacterActionRequests.kt`, update its caller in `src/main/kotlin/com/tellenn/artifacts/api/actions/CharacterActionsApi.kt`, then grep the repository for leftover references (`UseItemRequest`).

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: the order kinds and routing both stories need.

**⚠️ CRITICAL**: no user story work starts before this phase.

- [X] T003 Add `BANK_USE` and `BANK_DESTROY` to `ManualOrder` and validate them in `ManualCommand.validated` (required `code`, strictly positive `quantity`, non-blank `character` when present) in `src/main/kotlin/com/tellenn/artifacts/command/ManualCommand.kt`, per `data-model.md` `ManualOrder.BANK_USE`, `ManualOrder.BANK_DESTROY` and `ManualCommand.quantity`.
- [X] T004 Route both order kinds to the alchemist by default while honouring the `character` override in `ManualTaskService.runnerFor` (`src/main/kotlin/com/tellenn/artifacts/pilot/ManualTaskService.kt`), per `data-model.md` `ManualCommand.character`.

**Checkpoint**: the two orders can be queued and routed; the errands can now be built.

---

## Phase 3: User Story 1 - Destroy a bank item deliberately (Priority: P1) 🎯 MVP

**Goal**: the operator destroys exactly a confirmed quantity of one bank stack; nothing is destroyed before an explicit confirmation, and the bank view reflects it.

**Independent Test**: with a known stack in the bank, submit `POST /commands/bank-destroy` for 2 units, wait on the report, and verify the bank mirror and `GET /report/bank` show exactly 2 units removed - and that a request for more units than the bag can hold is refused without any withdrawal.

### Tests for User Story 1

> Write these first; they must fail before the implementation.

- [X] T005 [P] [US1] Unit tests for the destroy happy path (exact quantity, summary, bank-mirror delta) in `src/test/kotlin/com/tellenn/artifacts/services/BankItemActionServiceTest.kt`, per `data-model.md` `BankItemErrand.quantity` and `BankItemErrand.summary`.
- [X] T006 [P] [US1] Unit tests for the bag-space refusal and the stock-shortfall race in `src/test/kotlin/com/tellenn/artifacts/services/BankItemActionServiceTest.kt`, per the failure table of `data-model.md`.
- [X] T007 [P] [US1] Route tests for `POST /commands/bank-destroy` (202 with a `QUEUED` report, 400 on an invalid order) in `src/test/kotlin/com/tellenn/artifacts/command/CommandControllerTest.kt`, per `contracts/bank-item-actions-api.md`.
- [X] T008 [P] [US1] Validation tests for the destroy order in `src/test/kotlin/com/tellenn/artifacts/command/ManualCommandTest.kt`, per `data-model.md` `ManualCommand.code` and `ManualCommand.quantity`.
- [X] T009 [P] [US1] Payload test for `POST /my/{name}/action/delete` in `src/test/kotlin/com/tellenn/artifacts/api/GameApiRealPayloadTest.kt`, per `data-model.md` `DeleteItemActionData.item`.

### Implementation for User Story 1

- [X] T010 [P] [US1] Add `DeleteItemActionData` (cooldown, item, character) in `src/main/kotlin/com/tellenn/artifacts/api/model/action/CharacterActionData.kt`, per `data-model.md` `DeleteItemActionData.cooldown`, `DeleteItemActionData.item` and `DeleteItemActionData.character`.
- [X] T011 [US1] Add `CharacterActionsApi.delete(character, code, quantity)` (timegated, `ItemActionRequest` body) in `src/main/kotlin/com/tellenn/artifacts/api/actions/CharacterActionsApi.kt`, per `contracts/game-api-actions.md` (depends on T002, T010).
- [X] T012 [US1] Create `src/main/kotlin/com/tellenn/artifacts/services/BankItemActionService.kt` with the shared errand and `destroy()`: bank trip, deposit, bag-space check, stock re-check, withdrawal, delete, re-bank on failure; honour the invariants of `data-model.md` (exact quantity, conservation, bag clamp) and fill `BankItemErrand.action`, `BankItemErrand.runner`, `BankItemErrand.summary` and `ManualTaskReport.detail` (depends on T003, T011).
- [X] T013 [US1] Execute `ManualOrder.BANK_DESTROY` in `ManualTaskService.run` (`src/main/kotlin/com/tellenn/artifacts/pilot/ManualTaskService.kt`), mapping the errand summary and failures into `ManualTaskReport.state` and `ManualTaskReport.detail` per `data-model.md` (depends on T004, T012).
- [X] T014 [US1] Add `POST /commands/bank-destroy` in `src/main/kotlin/com/tellenn/artifacts/command/CommandController.kt`, per `contracts/bank-item-actions-api.md` (depends on T003, T013).

**Checkpoint**: the MVP - destroying bank items works end to end.

---

## Phase 4: User Story 2 - Use a bank item on a crew member (Priority: P2)

**Goal**: the operator uses a quantity of a bank consumable on one crew member, without withdrawing by hand; a refused use is reported and the units return to the bank.

**Independent Test**: submit `POST /commands/bank-use` for one potion in the bank, wait on the report, and verify the effect is reflected in the post-action character, the bank quantity dropped by one, and that using an equipment item fails with the game's reason while the bank quantity is unchanged.

### Tests for User Story 2

- [X] T015 [P] [US2] Unit tests for the use happy path and for a refused use being re-banked in `src/test/kotlin/com/tellenn/artifacts/services/BankItemActionServiceTest.kt`, per the failure table of `data-model.md` (not a consumable).
- [X] T016 [P] [US2] Route test for `POST /commands/bank-use` in `src/test/kotlin/com/tellenn/artifacts/command/CommandControllerTest.kt`, per `contracts/bank-item-actions-api.md`.
- [X] T017 [P] [US2] Validation tests for the use order in `src/test/kotlin/com/tellenn/artifacts/command/ManualCommandTest.kt`.

### Implementation for User Story 2

- [X] T018 [US2] Add `use()` to `BankItemActionService` reusing the shared errand with `CharacterActionsApi.use` in `src/main/kotlin/com/tellenn/artifacts/services/BankItemActionService.kt`, per `data-model.md` `BankItemErrand.action` (depends on T012).
- [X] T019 [US2] Execute `ManualOrder.BANK_USE` in `ManualTaskService.run` (`src/main/kotlin/com/tellenn/artifacts/pilot/ManualTaskService.kt`) (depends on T004, T018).
- [X] T020 [US2] Add `POST /commands/bank-use` in `src/main/kotlin/com/tellenn/artifacts/command/CommandController.kt`, per `contracts/bank-item-actions-api.md` (depends on T014, T019).

---

## Phase 5: User Story 3 - Honest, recoverable outcomes (Priority: P3)

**Goal**: every failure between display and execution leaves every unit accounted for and reported; repeated submissions execute once; queued orders are visible and cancelable.

**Independent Test**: inject each failure (refused use, failed re-bank, double submit, cancel while queued) and verify the report names the outcome and no unit is lost or duplicated.

### Tests for User Story 3

- [X] T021 [P] [US3] Test that a failed re-bank reports the units left in the bag in `src/test/kotlin/com/tellenn/artifacts/services/BankItemActionServiceTest.kt`, per the last failure row of `data-model.md`.
- [X] T022 [P] [US3] Lane tests for idempotent replay, queueing while the crew is busy and cancellation while queued in `src/test/kotlin/com/tellenn/artifacts/pilot/ManualTaskServiceTest.kt`, per the lifecycle of `data-model.md` (`ManualTaskReport.state`).

### Implementation for User Story 3

- [X] T023 [US3] Fix every defect T021/T022 reveal in `BankItemActionService.kt` or the bank recovery path, and log each fix in `docs/bugs.md` with its pinned regression test (constitution II).

---

## Phase 6: Polish & Cross-Cutting Concerns

- [X] T024 [P] Update the Bank section of `docs/objects.md` with the two operator actions, their recovery rule and their report states.
- [X] T025 [P] Write the roadmap decision entry (a #12 follow-up: bank item actions, with rejected alternatives from `research.md` R2/R3/R4) in `docs/roadmap.md`.
- [X] T026 [P] Update the action rows in `docs/feature-comparison.md` if the destroy/use coverage changed.
- [X] T027 Run the full `./mvnw test` suite and grep for stale `UseItemRequest` or `bank-destroy`-adjacent names across callers, tests and docs.

---

## Dependencies & Execution Order

### Phase dependencies

- Setup (T001, T002) - T002 feeds T011; T001 is independent.
- Foundational (T003, T004) blocks every story.
- US1 (T005-T014) is the MVP and must land before US2 (shared service file).
- US2 (T015-T020) after US1.
- US3 (T021-T023) after US1 and US2 (it exercises both).
- Polish (T024-T027) last.

### Within each story

Tests first (they must fail), then models, then service, then lane, then route.

### Parallel opportunities

- T001 and T002 run in parallel.
- US1: T005, T006, T007, T008, T009 (different test files/sections) and T010 (model) run in parallel; T011-T014 are sequential.
- US2: T015, T016, T017 in parallel; T018-T020 sequential.
- US3: T021 and T022 in parallel.
- Polish: T024, T025, T026 in parallel.

---

## Parallel Example per Story

```bash
# US1 tests (each own file/section)
T005 BankItemActionServiceTest - destroy happy path
T006 BankItemActionServiceTest - refusals and shortfall
T007 CommandControllerTest  - POST /commands/bank-destroy
T008 ManualCommandTest      - destroy validation
T009 GameApiRealPayloadTest - delete payload

# US2 tests
T015 BankItemActionServiceTest - use and refused use
T016 CommandControllerTest     - POST /commands/bank-use
T017 ManualCommandTest         - use validation

# Polish docs
T024 docs/objects.md
T025 docs/roadmap.md
T026 docs/feature-comparison.md
```

---

## Implementation Strategy

### MVP first

1. Setup + Foundational.
2. US1 only: destroy end to end (T005-T014).
3. Validate with `./mvnw test -Dtest='BankItemActionServiceTest,ManualCommandTest,CommandControllerTest,GameApiRealPayloadTest'` and the quickstart's destroy scenario.

### Incremental delivery

- US2 adds use on the same errand machinery.
- US3 hardens the failure matrix and pins every bug found.
- Polish brings the docs in line with the shipped behaviour.

### Format validation

Every task above starts with `- [ ]`, carries a `T0xx` id, uses `[P]`/`[USx]` only where allowed, and names an exact file path.
