# Tasks: Fighter helps the crew mid-task

**Input**: Design documents from `specs/010-fighter-crew-help/`

**Prerequisites**: [plan.md](./plan.md) (required), [spec.md](./spec.md) (required for user stories), [research.md](./research.md), [data-model.md](./data-model.md), [quickstart.md](./quickstart.md)

**Tests**: The feature specification requires them (FR-011), so every user story phase includes test tasks.

**Organization**: Tasks are grouped by user story to enable independent implementation and testing of each story.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies on incomplete tasks)
- **[Story]**: Which user story this task belongs to (US1, US2, US3)
- Every task names its exact file path

## Path Conventions

Single Maven module at the repository root: production code in `src/main/kotlin/com/tellenn/artifacts/`, tests in `src/test/kotlin/com/tellenn/artifacts/`.

---

## Phase 1: Setup

**Purpose**: Confirm the baseline before changing anything.

- [X] T001 Run the baseline gate `./mvnw test` at the repo root and confirm it is green before touching `src/`.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: The standing-check seam on the shared interrupt flag and the cheap combat capability predicate - both required by every user story.

**⚠️ CRITICAL**: No user story work can begin until this phase is complete.

- [X] T002 [P] Add standing-request registration and clearing to `src/main/kotlin/com/tellenn/artifacts/api/InterruptFlag.kt`, keyed by `StandingInterrupt.character` + `StandingInterrupt.reason` and carrying the `StandingInterrupt.applies` predicate; log a predicate error and treat it as not applicable (see `data-model.md`).
- [X] T003 Evaluate standing requests in `src/main/kotlin/com/tellenn/artifacts/api/CharacterTimegate.kt` before every action (after the one-shot check, before the cooldown wait), leaving the one-shot behaviour unchanged.
- [X] T004 [P] Add the cheap capability predicate `canServe(character)` to `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/CombatChunkWork.kt`: an OPEN `WorkChunk.state`, a monster-drop item from the cached `CombatChunkWork.itemCode -> isMonsterDrop` classification, no lock held by anyone (including the character), and not in the existing unservable memory (see `data-model.md`).
- [X] T005 Unit-test the standing seam in `src/test/kotlin/com/tellenn/artifacts/api/CharacterTimegateTest.kt`: a true predicate refuses the next action with `PassInterrupted` and stays registered; a false predicate lets it run; clearing ends it; a throwing predicate does not block the action; the one-shot interrupt behaviour is unchanged.

**Checkpoint**: The seam is ready - user stories can start.

---

## Phase 3: User Story 1 - Cloud yields to crew work in the middle of a task (Priority: P1) 🎯 MVP

**Goal**: Cloud unwinds his task pass at the next action boundary when he can serve an open combat chunk, then serves it and resumes the same task.

**Independent Test**: Start a scripted fighter task pass with fights remaining, queue a monster-drop chunk mid-pass: the pass ends after at most one completed action, the next pass grinds the chunk, and the following pass resumes the same task with no coin and no redraw.

### Tests for User Story 1

> Write these first and watch them fail before the implementation tasks.

- [X] T006 [P] [US1] Integration test in `src/test/kotlin/com/tellenn/artifacts/services/TaskManagementServiceTest.kt`: a servable chunk appearing between two scripted fights ends the pass before the next fight, keeps `Task.taskProgress` / `Task.taskTotal` and issues no task cancel or redraw request.
- [X] T007 [P] [US1] Pass-level test in `src/test/kotlin/com/tellenn/artifacts/pilot/jobs/FighterJobTest.kt`: after the yield, the next pass grinds the chunk and the pass after resumes the same task (same task code, no `tasks_coin` spent).

### Implementation for User Story 1

- [X] T008 [US1] Register the crew-help guard around the task cycle in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/FighterJob.kt`: a standing request whose predicate is `CombatChunkWork.canServe`, with `CrewHelpGuard.state` ACTIVE at start and CLEARED in a `finally` (see `data-model.md`).
- [X] T009 [US1] Suspend the guard before the reward trip in `src/main/kotlin/com/tellenn/artifacts/services/TaskManagementService.kt`: pass the guard into the fighter's `work` path, set `CrewHelpGuard.state` SUSPENDED once `Task.taskProgress >= Task.taskTotal` and before `finishTask`; `train` passes no guard.
- [X] T010 [US1] Keep the objective labels truthful (FR-010) across `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/FighterJob.kt` and `src/main/kotlin/com/tellenn/artifacts/services/TaskManagementService.kt`: the help reads `Je chasse <item> pour <requester>`, the task reads `Je fais une tâche`.

**Checkpoint**: User Story 1 is fully functional and testable on its own.

---

## Phase 4: User Story 2 - The crafter's wait is bounded whatever the wake hint did (Priority: P1)

**Goal**: The yield guarantee does not depend on the one-shot wake hint: a chunk with no hint, or whose hint was consumed elsewhere, is still noticed within one completed action.

**Independent Test**: Queue a monster-drop chunk with no wake hint (then again after consuming the hint with another activity) while Cloud runs a task: the yield happens within one completed action both times.

### Tests for User Story 2

- [X] T011 [P] [US2] Test in `src/test/kotlin/com/tellenn/artifacts/pilot/jobs/FighterJobTest.kt`: a chunk queued without a wake hint still yields within one completed action.
- [X] T012 [P] [US2] Test in `src/test/kotlin/com/tellenn/artifacts/services/TaskManagementServiceTest.kt`: after a wake hint is consumed by another activity without serving the chunk, the next task pass still yields within one completed action.

### Implementation for User Story 2

- [X] T013 [US2] Keep the guard independent of the wake hint in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/FighterJob.kt` (registered per task pass whatever the hint state) and record in `docs/roadmap.md` that the hint stays a fast path while the standing guard is the guarantee.

**Checkpoint**: User Stories 1 and 2 both hold - the bound no longer depends on the hint.

---

## Phase 5: User Story 3 - Helping never costs the task or the crew's rules (Priority: P2)

**Goal**: The yield never claims unservable work, never loops on a failure, never leaves a completed task uncollected, and never disturbs the priority ladder.

**Independent Test**: With an unwinnable chunk open Cloud keeps his task; with a manual order queued the order runs first; after a failed help Cloud resumes the task without retrying the same chunk.

### Tests for User Story 3

- [X] T014 [US3] Tests in `src/test/kotlin/com/tellenn/artifacts/pilot/jobs/FighterJobTest.kt` and `src/test/kotlin/com/tellenn/artifacts/services/TaskManagementServiceTest.kt`: no unwind for a chunk with no winnable monster, a chunk locked by another character, or an item Cloud already failed; and no immediate re-yield after a failed serve (no livelock).
- [X] T015 [P] [US3] Test the reward-first rule in `src/test/kotlin/com/tellenn/artifacts/services/TaskManagementServiceTest.kt`: with all kills done and a servable chunk open, the pass completes the task at the master and banks before any help runs.

### Implementation for User Story 3

- [X] T016 [US3] Suppress a just-failed chunk id until the next task pass boundary in `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/FighterJob.kt` (`CrewHelpGuard.suppressedChunkIds`, see `data-model.md`) so a transient failure backs off at the job cadence.
- [X] T017 [US3] Verify the priority ladder is unchanged: run `./mvnw test -Dtest=ManualTaskServiceTest,GroupUpServiceTest` and keep `src/main/kotlin` untouched for this task.

**Checkpoint**: Helping is a detour, never a reset.

---

## Phase 6: Polish & Cross-Cutting Concerns

**Purpose**: Documentation, the bug policy and the final gate.

- [X] T018 [P] Record the chapter in `docs/roadmap.md` (decision: standing guard on the interrupt seam, hint kept as a fast path; status) and fill `docs/objects.md` if the standing interrupt becomes a cataloged object.
- [X] T019 Determine whether the observed gap is a lost wake hint; if it is, add the `docs/bugs.md` entry (symptom, root cause, fix) citing the regression test from T011/T012.
- [X] T020 Final review of the changed Kotlin files (`src/main/kotlin/com/tellenn/artifacts/api/InterruptFlag.kt`, `api/CharacterTimegate.kt`, `pilot/jobs/CombatChunkWork.kt`, `pilot/jobs/FighterJob.kt`, `services/TaskManagementService.kt`) for tab indentation, no debug logging and consistent terms.
- [X] T021 Run the full gate `./mvnw test` and the [quickstart.md](./quickstart.md) scenarios.

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: no dependencies.
- **Foundational (Phase 2)**: depends on Setup - blocks all user stories.
- **User Stories (Phase 3+)**: depend on Foundational.
- **Polish (Phase 6)**: depends on the delivered stories.

### User Story Dependencies

- **US1 (P1)**: after Foundational - no dependency on other stories. MVP.
- **US2 (P1)**: after US1 - it validates the same guard against a missed hint.
- **US3 (P2)**: after US1 - it hardens the guard (no-yield cases, livelock, reward-first).

### Within Each User Story

- Tests are written first and must fail before the implementation tasks.
- Implementation tasks ordered by dependency: guard registration → guard suspension → labels.
- One story complete before the next priority starts.

### Parallel Opportunities

- Phase 2: T002 and T004 touch different files and can run together.
- US1: T006 and T007 are in different test files and can run together.
- US2: T011 and T012 are in different test files and can run together.
- Polish: T018 and T019 touch different docs.

---

## Parallel Example: User Story 1

```text
# Launch both US1 tests together (different files):
Task: "Integration test in src/test/kotlin/com/tellenn/artifacts/services/TaskManagementServiceTest.kt"
Task: "Pass-level test in src/test/kotlin/com/tellenn/artifacts/pilot/jobs/FighterJobTest.kt"
```

---

## Implementation Strategy

### MVP First (User Story 1 Only)

1. Complete Phase 1 (baseline) and Phase 2 (standing seam + capability predicate).
2. Complete Phase 3 (US1): the guard, its suspension and the labels.
3. **STOP and VALIDATE**: the quickstart scenario 2 passes independently.
4. Deploy/demo if ready.

### Incremental Delivery

1. Foundational → the seam exists.
2. US1 → mid-task yield works (MVP).
3. US2 → the guarantee no longer depends on the hint.
4. US3 → no livelock, no unservable claims, reward-first.
5. Polish → docs, bug policy, full gate.

---

## Notes

- [P] tasks = different files, no dependencies on incomplete tasks.
- Every task names its file path; production and test paths follow the single-module layout.
- Verify the tests fail before implementing the task they cover.
- Commit after each task or logical group.
- No task writes to MongoDB: the guard is in memory only (`data-model.md`).
