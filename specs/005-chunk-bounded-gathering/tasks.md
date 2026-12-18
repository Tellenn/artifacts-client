---

description: "Task list for chunk-bounded gathering"
---

# Tasks: Chunk-bounded gathering

**Input**: Design documents from `/specs/005-chunk-bounded-gathering/`

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md, data-model.md, contracts/, quickstart.md

**Tests**: Required. The project constitution pins every bug fix with a
regression test (and the spec's Assumptions say so); test tasks come first and
are expected to fail before the implementation task that follows.

**Organization**: Tasks are grouped by user story so each story is
independently implementable and testable.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependency on an incomplete task)
- **[Story]**: Which user story this task belongs to (US1, US2)
- Every task names its exact file path.

## Path Conventions

Single Spring Boot module: `src/main/kotlin/com/tellenn/artifacts/` and
`src/test/kotlin/com/tellenn/artifacts/` at the repository root.

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: No project initialization is needed (existing module); record the
pre-change state so the baseline is known.

- [X] T001 Record the green baseline and active feature: run `./mvnw test` at the repo root and confirm `.specify/feature.json` points to `specs/005-chunk-bounded-gathering`.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Shared bag math and the chunk's display field, used by both stories.

**⚠️ CRITICAL**: No user story work can begin until this phase is complete.

- [X] T002 [P] Add `InventoryFillTest` cases for the item-level carried count (stacked slots summed, empty listed slots ignored, absent item is 0) in `src/test/kotlin/com/tellenn/artifacts/services/InventoryFillTest.kt`.
- [X] T003 Add `carried(character: Character, itemCode: String): Int` to `src/main/kotlin/com/tellenn/artifacts/services/InventoryFill.kt` (canonical definition: `data-model.md` `InventoryFill.carried`; contract: `contracts/chunk-serving.md`).
- [X] T004 [P] Add `InterCharacterBusTest` cases: `carried` is display-only (reconcile keeps `quantity - banked`, completion keeps `banked >= quantity`), release resets it, a missing chunk is a no-op, `secured` never exceeds `quantity` in `src/test/kotlin/com/tellenn/artifacts/engine/InterCharacterBusTest.kt`.
- [X] T005 Add `carried: Int = 0` to `WorkChunk` plus `remaining(carried)` and `secured` in `src/main/kotlin/com/tellenn/artifacts/engine/InterCharacterBus.kt` (canonical: `data-model.md` `WorkChunk.carried`, `WorkChunk.remaining`, `WorkChunk.secured`).
- [X] T006 Add `carried(chunkId: Long, units: Int)` and reset `carried` on lock, release and open in `src/main/kotlin/com/tellenn/artifacts/engine/InterCharacterBus.kt` (contract: `contracts/chunk-serving.md` `InterCharacterBus.carried`).
- [X] T007 Replace the private carried helpers with `InventoryFill.carried` in `src/main/kotlin/com/tellenn/artifacts/services/ProductionService.kt` and `src/main/kotlin/com/tellenn/artifacts/services/RoamingCombatService.kt` (depends on T003).

**Checkpoint**: Foundation ready - both stories can start.

---

## Phase 3: User Story 1 - A gatherer stops at the need, not at the bag (Priority: P1) 🎯 MVP

**Goal**: A character serving a chunk produces only its remaining need
(quantity − banked − carried), reporting its own deliveries, so a 17-unit
need no longer costs a bag.

**Independent Test**: queue a 17-unit chunk with a 110-unit empty bag and run
one pass: at most 17 + one action's yield is gathered, the chunk completes at
the bank, and an already-covered chunk gathers nothing.

### Tests for User Story 1 ⚠️

> Write these first; they must fail before T012-T017.

- [X] T008 [P] [US1] Add `ResourceProductionTest` scenarios in `src/test/kotlin/com/tellenn/artifacts/pilot/jobs/ResourceProductionTest.kt`: a 17-unit chunk stops at 17 (no full bag), 10 carried units mean 7 more, a covered chunk banks with zero gather actions, a crafted-item chunk caps its crafts at the remaining product units.
- [X] T009 [P] [US1] Add a `ProductionServiceTest` case in `src/test/kotlin/com/tellenn/artifacts/services/ProductionServiceTest.kt`: `gather`'s `onProgress` fires after every gather action and every bank trip with the post-action character.
- [X] T010 [P] [US1] Add a `RoamingCombatServiceTest` case in `src/test/kotlin/com/tellenn/artifacts/services/RoamingCombatServiceTest.kt`: `grind`'s `onProgress` fires after every fight and every bank trip.
- [X] T011 [P] [US1] Add a `FighterJobTest` case in `src/test/kotlin/com/tellenn/artifacts/pilot/jobs/FighterJobTest.kt`: a combat chunk is credited from the character's own snapshots even when a concurrent withdrawal cancels the bank delta.

### Implementation for User Story 1

- [X] T012 [P] [US1] Add the `onProgress: (Character) -> Unit` parameter and invoke it after every gather and every bank trip in `ProductionService.gather` in `src/main/kotlin/com/tellenn/artifacts/services/ProductionService.kt` (contract: `contracts/chunk-serving.md` `ProductionService.gather`).
- [X] T013 [P] [US1] Add the `onProgress` parameter to `grind`/`grindMonster`/`grindAt` and invoke it after every fight and bank trip in `src/main/kotlin/com/tellenn/artifacts/services/RoamingCombatService.kt` (contract: `contracts/chunk-serving.md` `RoamingCombatService.grind`).
- [X] T014 [US1] Create the own-snapshot reporter `ChunkDelivery` in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/ChunkDelivery.kt` (canonical: `data-model.md` `ChunkDelivery.observe`; clamp to the need, never throw, update `bus.carried`).
- [X] T015 [US1] Rewrite the raw-resource branch of `serveChunk` in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/ResourceProduction.kt`: compute `remaining`, skip gathering when 0, call `production.gather(..., remaining, delivery::observe)`, bank the tail and report it (depends on T012, T014).
- [X] T016 [US1] Rewrite the crafted-item branch of `serveChunk` in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/ResourceProduction.kt`: size the batch under the unload threshold (`(target - occupied) / perCraft`), bank and end the pass when it is 0, gather the materials for `crafts`, craft from the bag, bank and report (depends on T015).
- [X] T017 [US1] Wire `CombatChunkWork.serve` to `ChunkDelivery` instead of the bank delta in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/CombatChunkWork.kt` (depends on T013, T014).

**Checkpoint**: User Story 1 works and is testable on its own; the over-gather is gone.

---

## Phase 4: User Story 2 - The progress label shows the live work (Priority: P1)

**Goal**: The objective and queue views show
`min(quantity, banked + carried)/quantity`, never a stale `0/17` nor `41/17`.

**Independent Test**: with a locked 17-unit chunk, read `/report/objectives`
while the bag holds units: the numerator follows the bag and caps at 17.

### Tests for User Story 2 ⚠️

- [X] T018 [P] [US2] Add `ObjectiveServiceTest` cases in `src/test/kotlin/com/tellenn/artifacts/report/ObjectiveServiceTest.kt`: 41 carried renders `(17/17)`, 10 banked + 5 carried renders `(15/17)`, an idle character stays `Au repos`.
- [X] T019 [P] [US2] Add a `ReportControllerTest` case in `src/test/kotlin/com/tellenn/artifacts/report/ReportControllerTest.kt`: `GET /report/queue` exposes `carried` for a locked chunk.

### Implementation for User Story 2

- [X] T020 [US2] Render the work label from `secured` in `src/main/kotlin/com/tellenn/artifacts/report/ObjectiveService.kt` (canonical: `data-model.md` `CharacterObjectiveView`; contract: `contracts/report-queue-api.md`).
- [X] T021 [US2] Add `carried` to `WorkChunkView` in `src/main/kotlin/com/tellenn/artifacts/report/ReportViews.kt` and map it in `src/main/kotlin/com/tellenn/artifacts/report/ReportService.kt` (canonical: `data-model.md` `WorkChunkView.carried`).
- [X] T022 [US2] Update the `CharacterObjective` and work-chunk entries in `docs/objects.md` to describe banked + carried progress.

**Checkpoint**: Both stories work independently and together.

---

## Phase 5: Polish & Cross-Cutting Concerns

- [X] T023 [P] Add the `docs/bugs.md` entry: symptom (`0/17` while 41 are in the bag, gathering past the need), root cause, fix, regression tests.
- [X] T024 [P] Add the roadmap #4 decision note in `docs/roadmap.md`: a chunk pass is bounded by the chunk's remaining need, the bag being only the upper bound (revises the "one bag-pass" wording).
- [X] T025 Run the quickstart validation in `specs/005-chunk-bounded-gathering/quickstart.md`: targeted classes, then the full `./mvnw test`.
- [X] T026 Final review: `rg -n "bag-pass|banked progress" docs src/main`, reconcile every touched file, and confirm no stale banked-only label or "one bag-pass" claim remains.

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: none.
- **Foundational (Phase 2)**: after Setup; blocks both stories.
- **US1 (Phase 3)** and **US2 (Phase 4)**: both after Foundational; they touch
  disjoint files except `InterCharacterBus.kt` (foundational only), so they can
  run in parallel.
- **Polish (Phase 5)**: after both stories.

### Within Each Story

- Tests first (they must fail), then implementation.
- `ProductionService`/`RoamingCombatService` callbacks before `ChunkDelivery`,
  `ChunkDelivery` before `serveChunk`/`CombatChunkWork`.
- The two `serveChunk` branches are sequential (same file).

### Parallel Opportunities

- T002 and T004 (different test files) run in parallel.
- US1 tests T008-T011 run in parallel (four different test files).
- US1 callbacks T012 and T013 run in parallel (different source files).
- US2 tests T018 and T019 run in parallel.
- Polish docs T023 and T024 run in parallel.

---

## Parallel Example: User Story 1

```bash
# Tests first, all failing:
Task: "T008 ResourceProductionTest scenarios"
Task: "T009 ProductionServiceTest onProgress"
Task: "T010 RoamingCombatServiceTest onProgress"
Task: "T011 FighterJobTest own-snapshot delivery"

# Then the two independent callbacks:
Task: "T012 onProgress in ProductionService.gather"
Task: "T013 onProgress in RoamingCombatService.grind"
```

---

## Implementation Strategy

### MVP First (User Story 1)

1. Complete T001-T007 (baseline + foundation).
2. Complete T008-T017: US1 stops the over-gathering and fixes delivery.
3. **STOP and VALIDATE**: run the US1 tests, then `./mvnw test`.
4. Demo the log label and the bounded pass.

### Incremental Delivery

1. Foundation → 2. US1 (the reported bug is gone) → 3. US2 (the label tells
the truth) → 4. Polish (docs, full gate). Each step leaves the suite green.

---

## Notes

- [P] tasks touch different files and have no incomplete dependency.
- Every new behavior ships with the test at its seam; no fix without it.
- Keep the display-only `carried` out of reconcile and completion math.
- Commit after each logical group; run `./mvnw test` before committing.
