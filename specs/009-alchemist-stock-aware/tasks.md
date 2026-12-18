---

description: "Task list for the alchemist over-gathering and cooking fix"

---

# Tasks: Alchemist crafts potions instead of over-gathering

**Input**: Design documents from `/specs/009-alchemist-stock-aware/`

**Prerequisites**: [plan.md](../plan.md), [spec.md](../spec.md), [research.md](../research.md), [data-model.md](../data-model.md), [quickstart.md](../quickstart.md)

**Tests**: required here, not optional - the project rule pins every bug with a regression test (FR-007, constitution II) and every new behaviour ships with a test at its seam. Test tasks are written first and must fail before their implementation task runs.

**Organization**: Tasks are grouped by user story so each can be implemented and tested independently.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: can run in parallel (different files, no dependency on an incomplete task)
- **[Story]**: the user story the task serves (US1, US2, US3, US4)
- Every task names its exact file path

## Path Conventions

Single Spring Boot module: sources under `src/main/kotlin/com/tellenn/artifacts/`,
tests under `src/test/kotlin/com/tellenn/artifacts/`, docs under `docs/`.

---

## Phase 1: Setup

**Purpose**: a known reference before changing anything.

- [x] T001 Record the green baseline: run `./mvnw test`, then list the current alchemist tests in `src/test/kotlin/com/tellenn/artifacts/pilot/jobs/StarterJobsTest.kt` (the raw sunflower gather and the failed-leveling-craft fallback are the expectations that will move).

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: the shared seams every story builds on. No story starts before this phase.

- [x] T002 [P] Add the banked-stock overlay to `MaterialCostEstimator.secondsPerUnit(code, stock)` (a banked unit costs `WITHDRAW_SECONDS` instead of its recursive acquisition cost), with KDoc and unit tests in `src/test/kotlin/com/tellenn/artifacts/services/MaterialCostEstimatorTest.kt`.
- [x] T003 Thread the overlay through `CraftPlanner.grindChoices(character, skills, stock)` into `ranked()`; keep the crafter's `grindChoices(crafter)` on an empty stock so its ranking is unchanged in `src/main/kotlin/com/tellenn/artifacts/services/CraftPlanner.kt`.
- [x] T004 [P] Implement `AlchemistLevelPlanner.consumableUnits(character, itemCode)` per `data-model.md` `StockDecision.consumable`, with tests (no recipe → 0, recipe → units × bound, uncraftable recipe ignored) in `src/test/kotlin/com/tellenn/artifacts/services/AlchemistLevelPlannerTest.kt`.
- [x] T005 Add `gatherDefault: Boolean = true` and a `Boolean` worked result to `ResourceProduction.pass`, skipping only the final raw gather when false, in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/ResourceProduction.kt` (existing callers keep compiling unchanged).

**Checkpoint**: seams ready - the four story phases can proceed.

---

## Phase 3: User Story 1 - Brew from the bank instead of harvesting (Priority: P1) 🎯 MVP

**Goal**: a potion under target whose recipe the bank can pay is brewed, and that pass never harvests sunflowers.

**Independent Test**: bank 7000 sunflowers, put a craftable potion under half its target, run one pass: a brew request fires and no `/action/gathering` does.

- [x] T006 [P] [US1] Write the failing regression test "the alchemist brews a bankable potion and never gathers in that pass" in `src/test/kotlin/com/tellenn/artifacts/pilot/jobs/StarterJobsTest.kt` (scripted transport: brew request present, no gathering request).
- [x] T007 [US1] Read the bank once per pass and pass it to the level planner, keeping the potion reserve ahead of the gather fallback, in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/AlchemistCookJob.kt`.
- [x] T008 [US1] Make the brew branch name itself in the objective (`"Je brasse des potions"` or the brewed item) and assert that label in the T006 test in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/AlchemistCookJob.kt`.

**Checkpoint**: MVP - the operator's core complaint (harvest while a brew is possible) is pinned and fixed.

---

## Phase 4: User Story 2 - The sunflower surplus is spent on alchemy, not grown (Priority: P1)

**Goal**: when reserves are full, the pass crafts from the bank; a raw gather only serves a recipe need the bank cannot cover, and a blocked pass runs one task instead.

**Independent Test**: with 7000 sunflowers banked and every potion reserve at target, a failed bank-paid leveling craft leads to no sunflower harvest and one task pass; with an empty bank, the harvest resumes.

- [x] T009 [P] [US2] Write the failing tests "no sunflower gather while the bank covers her craftable recipes - one task pass instead" and "gathering resumes when the bank cannot cover a recipe" in `src/test/kotlin/com/tellenn/artifacts/pilot/jobs/StarterJobsTest.kt`.
- [x] T010 [US2] Change `AlchemistLevelPlanner.next(character, stock)` (and its `bestCraft` helper) to use the bank-aware ranking in `src/main/kotlin/com/tellenn/artifacts/services/AlchemistLevelPlanner.kt`.
- [x] T011 [US2] Compute `mayGather` per `data-model.md` `StockDecision.mayGather` and pass it as `gatherDefault` to `work.pass` in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/AlchemistCookJob.kt`.
- [x] T012 [US2] When the guarded pass did no work, run one `HuntFallback` task pass and say `"Stock de sunflower suffisant - je fais une tâche"` in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/AlchemistCookJob.kt`.
- [x] T013 [P] [US2] Add the `CraftPlannerTest` case "a recipe the bank can pay ranks before one that must be acquired" (and its flip with an empty bank) in `src/test/kotlin/com/tellenn/artifacts/services/CraftPlannerTest.kt`.

**Checkpoint**: the pile stops growing; US1 and US2 together cover the original complaint.

---

## Phase 5: User Story 3 - The bug stays fixed and visible (Priority: P2)

**Goal**: the fix is logged and documented, not a silent behavior change.

**Independent Test**: read the bug entry and the roadmap decision; confirm each regression test was observed failing before its fix.

- [x] T014 [US3] Add the `docs/bugs.md` entry (symptom: harvesting with 7000 banked and cookable piles untouched; root cause: bank-blind ranking, unconditional raw-gather fallback, target-bound food reserve; fix; regression tests) in `docs/bugs.md`.
- [x] T015 [US3] Add the #21 decision note (bank-aware ranking, no fixed cap, no food target, task fallback) in `docs/roadmap.md`.

---

## Phase 6: User Story 4 - Simple banked ingredients are cooked (Priority: P2)

**Goal**: no food target; every simple bank-paid recipe is cooked in rotation, shared ingredients are never cooked, zero-XP food is still cooked, batches stay bounded.

**Independent Test**: bank raw chicken and fish with payable recipes; over several passes both are cooked, piles shrink, and an ingredient another trade uses is never cooked.

- [x] T016 [P] [US4] Write the failing `CraftPlannerTest` cases "a zero-XP food recipe stays a cook candidate", "cook candidates are ordered for rotation" and "an ingredient another trade uses is never a cook candidate" in `src/test/kotlin/com/tellenn/artifacts/services/CraftPlannerTest.kt`.
- [x] T017 [US4] Delete `FoodStockPlanner` and `ConsumableStockService.restockFood` with their call sites and tests in `src/main/kotlin/com/tellenn/artifacts/services/FoodStockPlanner.kt`, `src/main/kotlin/com/tellenn/artifacts/services/ConsumableStockService.kt`, `src/test/kotlin/com/tellenn/artifacts/services/FoodStockPlannerTest.kt` and `src/test/kotlin/com/tellenn/artifacts/services/ConsumableStockServiceTest.kt`.
- [x] T018 [US4] Update `CraftPlanner.bankCookChoices` to keep zero-XP food candidates and return the payable list the rotation consumes in `src/main/kotlin/com/tellenn/artifacts/services/CraftPlanner.kt`.
- [x] T019 [US4] Add `CookRotation` per `data-model.md` `CookRotation.worked` (least-worked first, then XP/s, then code) with unit tests in `src/main/kotlin/com/tellenn/artifacts/services/CookRotation.kt` and `src/test/kotlin/com/tellenn/artifacts/services/CookRotationTest.kt`.
- [x] T020 [US4] Wire the rotation into the pass: cook the next simple recipe in one bank- and bag-sized batch and name it in the objective, in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/AlchemistCookJob.kt`.
- [x] T021 [P] [US4] Add the `StarterJobsTest` cases "two payable recipes are both cooked over passes" and "a fish shared with alchemy is never cooked" in `src/test/kotlin/com/tellenn/artifacts/pilot/jobs/StarterJobsTest.kt`.

**Checkpoint**: all four stories are independently green.

---

## Phase 7: Polish & Cross-Cutting Concerns

**Purpose**: repo-wide consistency and the full gate.

- [x] T022 [P] Grep the repo for `FoodStockPlanner` and `restockFood` leftovers and clean every reference in `docs/`, `src/main/` and `src/test/`.
- [x] T023 Run `./mvnw test` (the gate defined by `pom.xml`) and fix any fallout.
- [x] T024 Walk the scenarios of `specs/009-alchemist-stock-aware/quickstart.md` and confirm each expected outcome.
- [x] T025 Confirm each regression test fails against the pre-fix pass choice (locally revert the guard, observe the failure, restore) and note it in the `docs/bugs.md` entry.

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: no dependency.
- **Foundational (Phase 2)**: after Setup; BLOCKS all stories.
- **US1 (Phase 3)**: after Foundational. MVP.
- **US2 (Phase 4)**: after Foundational; its guard completes US1's "never gather" behaviour, but each has its own test.
- **US3 (Phase 5)**: after the code of the stories it documents (T014 cites the tests of US1/US2/US4).
- **US4 (Phase 6)**: after Foundational; independent of US1/US2 except the shared `AlchemistCookJob.kt` file (sequence T020 after T012).
- **Polish (Phase 7)**: after all desired stories.

### Within Each Story

- Tests first (they must fail), then implementation, then the objective/label assertions.
- `AlchemistCookJob.kt` is touched by T007/T008, T011/T012 and T020: same file, run them in order.

### Parallel Opportunities

- T002 and T004 (different files).
- T006, T009, T013, T016, T021: test files, once Foundational is done (T013/T016 share `CraftPlannerTest.kt` - sequence them).
- T022 runs alongside any remaining test work.

---

## Parallel Example: User Story 4

```bash
# After the foundational seams, launch the independent test work together:
Task: "T016 [P] [US4] CraftPlannerTest cases in src/test/kotlin/com/tellenn/artifacts/services/CraftPlannerTest.kt"
Task: "T021 [P] [US4] StarterJobsTest cases in src/test/kotlin/com/tellenn/artifacts/pilot/jobs/StarterJobsTest.kt"
```

---

## Implementation Strategy

### MVP First (User Story 1)

1. Setup + Foundational (T001-T005)
2. US1 (T006-T008)
3. **STOP and VALIDATE**: the brew regression test is green, no gather fires
4. Deploy/demo if ready - the operator's core complaint is fixed

### Incremental Delivery

1. US1 → validate the brew path
2. US2 → validate the no-gather guard and the task fallback
3. US4 → validate the cooking rotation and the removed food target
4. US3 + Polish → docs, full gate, quickstart walk-through

---

## Notes

- [P] marks different files with no incomplete dependency.
- Each story is independently testable; `StarterJobsTest.kt` and
  `AlchemistCookJob.kt` are the shared files to sequence.
- No new configuration key and no new dependency.
