---

description: "Task list for the artifact-aware gearer"
---

# Tasks: Artifact-aware gearer

**Input**: Design documents from `specs/004-artifact-aware-gearer/`

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md, data-model.md, contracts/

**Tests**: Included because the project constitution (VIII) requires a test at every new behavior seam and a pinning test for every bug fix; the plan's testing seam (research #8) lists them.

**Organization**: Tasks are grouped by user story to enable independent implementation and testing of each story.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[Story]**: Which user story this task belongs to (e.g., US1, US2, US3)
- Include exact file paths in descriptions

## Path Conventions

- Single project: `src/main/kotlin/`, `src/test/kotlin/`, `docs/` at repository root.

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Establish the reference state before touching code.

- [X] T001 Run `./mvnw test` from the repository root (`pom.xml`) and record the pre-change baseline (the working tree carries feature 003's in-progress changes, so note any pre-existing failure instead of assuming green).
- [X] T002 [P] Read the feature design set: `specs/004-artifact-aware-gearer/{spec.md,plan.md,research.md,data-model.md,contracts/gearer.md,contracts/gear-plan-api.md,quickstart.md}`, plus `AGENTS.md`'s recurring bug classes and the current `TaskGearService`, `GearPlanService` and `GearLoadout` sources.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: The one shared rule both P1 stories and the plan surface depend on.

**⚠️ CRITICAL**: No user story work can begin until this phase is complete

- [X] T003 Add `isUnique(type: String): Boolean` (true for `artifact`) beside `GearLoadout.SLOTS` in `src/main/kotlin/com/tellenn/artifacts/simulation/GearLoadout.kt` (data-model.md: `GearSlot.unique`).
- [X] T004 [P] Pin the rule in `src/test/kotlin/com/tellenn/artifacts/simulation/GearLoadoutTest.kt`: `artifact` is unique, `ring` / `weapon` / `utility` are not.

**Checkpoint**: Foundation ready - user stories can now begin.

---

## Phase 3: User Story 1 - Wisdom artifacts dress the crew (Priority: P1) 🎯 MVP

**Goal**: Wisdom passes fill the three artifact slots with the bank's best distinct wisdom artifacts, so the crew earns XP faster from the beginning.

**Independent Test**: Stock two distinct wisdom artifacts, leave artifact slots empty, run `equipWisdomGear`: both are withdrawn (one unit each) and equipped in distinct slots, and the character's wisdom rises by their sum. Repeat with three copies of one artifact: exactly one is equipped.

### Tests for User Story 1 ⚠️

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation**

- [X] T005 [US1] Write the failing artifact wisdom cases in `src/test/kotlin/com/tellenn/artifacts/services/TaskGearServiceTest.kt`: two distinct artifacts equipped once each (data-model.md: `Artifact.code`, `Artifact.type`); three copies of one artifact → one equip and a one-unit withdraw (data-model.md: `BankStock`); a worn artifact never equipped in another slot (data-model.md: `GearChoice` invariant 3); an artifact above the character's level skipped (data-model.md: `Artifact.level`); no improving artifact → full no-op (one bank read, no action).

### Implementation for User Story 1

- [X] T006 [US1] Derive `TaskGearService.slots` from `GearLoadout.SLOTS` minus `rune` (wire name → `ItemSlot`, worn code via `GearLoadout.wornCode`, `unique = GearLoadout.isUnique(type)`), preserving the current slot order, in `src/main/kotlin/com/tellenn/artifacts/services/TaskGearService.kt` (data-model.md: `GearSlot.slot`, `GearSlot.type`, `GearSlot.worn`).
- [X] T007 [US1] Implement uniqueness-aware assignment in `bestGear` in `src/main/kotlin/com/tellenn/artifacts/services/TaskGearService.kt`: initialize the taken set with every worn artifact code, cap a unique code at one claim regardless of stock, score through `GearScoring` (data-model.md: `Artifact.effects`), and resolve equal scores deterministically by code ascending (data-model.md: `GearChoice` invariants 1–6).
- [X] T008 [US1] Verify the equip trip and logging in `src/main/kotlin/com/tellenn/artifacts/services/TaskGearService.kt` against `contracts/gearer.md` (one withdraw grouping with one unit per artifact, one equip entry per slot, replaced artifacts deposited in the same trip, one log line naming each slot; data-model.md: `Gear pass lifecycle`); adjust the log line only if it omits artifact slots.
- [X] T009 [US1] Run `./mvnw test -Dtest=TaskGearServiceTest` (`src/test/kotlin/com/tellenn/artifacts/services/TaskGearServiceTest.kt`) and confirm the new wisdom cases pass.

**Checkpoint**: User Story 1 is fully functional and testable independently.

---

## Phase 4: User Story 2 - The fighter weighs artifacts through the simulator (Priority: P1)

**Goal**: The fighter's wisdom and combat candidate sets include artifacts; the simulator still decides, and the combat-only path scores artifacts for combat.

**Independent Test**: Stock one wisdom artifact and one combat artifact, run `equipFightGear`: both sets are simulated, the equipped artifact set appears in the equip request, and the win rate stays at or above the floor. With a monster where the wisdom artifact loses, the combat artifact is kept.

### Tests for User Story 2 ⚠️

- [X] T010 [US2] Write the fighter artifact cases in `src/test/kotlin/com/tellenn/artifacts/services/TaskGearServiceTest.kt`: both sets include artifact slots (wisdom and combat variants of the same slot); the wisdom artifact is accepted only at or above the win-rate floor with mean turns not worse; `equipCombatGear` scores artifacts for combat and never picks a zero-combat wisdom artifact over a worn combat piece; the `sameCodes` shortcut still skips the simulation.

### Implementation for User Story 2

- [X] T011 [US2] Run `./mvnw test -Dtest=TaskGearServiceTest` (`src/test/kotlin/com/tellenn/artifacts/services/TaskGearServiceTest.kt`); the fighter cases must pass with no production change beyond US1. If one fails, fix the artifact set construction in `src/main/kotlin/com/tellenn/artifacts/services/TaskGearService.kt` without changing the gate (constitution V).

**Checkpoint**: User Stories 1 and 2 both work.

---

## Phase 5: User Story 3 - Every gear surface agrees on artifact uniqueness (Priority: P2)

**Goal**: The read-only gear plan and the advisor obey the same uniqueness rule as the gearer.

**Independent Test**: Ask the gear plan for a bank holding two copies of one artifact: only one artifact slot proposes it. Ask the advisor with the same artifact craftable: no proposed set contains it twice.

### Tests for User Story 3 ⚠️

- [X] T012 [P] [US3] Write the failing gear-plan cases in `src/test/kotlin/com/tellenn/artifacts/simulation/GearPlanServiceTest.kt`: stock 2 of one artifact → `best` names it in at most one artifact slot (data-model.md: `GearSlotPlanView.best`); a worn artifact is not proposed as best for another artifact slot; `options` may still list it per slot (data-model.md: `GearSlotPlanView.options`); `bankKnown = false` keeps options empty and best null (data-model.md: `GearPlanView.bankKnown`).
- [X] T013 [P] [US3] Pin the advisor grouping in `src/test/kotlin/com/tellenn/artifacts/advisor/CandidatePoolTest.kt`: candidates from artifact1/2/3 share the `artifact` group, so no proposed set holds two artifacts (data-model.md: `CraftCandidate group`).

### Implementation for User Story 3

- [X] T014 [US3] Apply the shared cap in `src/main/kotlin/com/tellenn/artifacts/simulation/GearPlanService.kt`: a unique code is claimed at most once across slots and worn artifact codes count as taken, using `GearLoadout.isUnique` (data-model.md: `GearSlotPlanView.best`).
- [X] T015 [US3] Run `./mvnw test -Dtest=GearPlanServiceTest,CandidatePoolTest` (`src/test/kotlin/com/tellenn/artifacts/simulation/GearPlanServiceTest.kt`, `src/test/kotlin/com/tellenn/artifacts/advisor/CandidatePoolTest.kt`) and confirm green.

**Checkpoint**: All user stories are independently functional.

---

## Phase 6: Polish & Cross-Cutting Concerns

**Purpose**: Documentation and the full gate.

- [X] T016 [P] Add the feature's roadmap chapter to `docs/roadmap.md` (next free number; #25 is claimed by feature 003) with the decisions from `research.md` and a status.
- [X] T017 [P] Log the gear-plan duplicate artifact assignment in `docs/bugs.md` (symptom: one artifact named best in several slots with stock ≥ 2; root cause; fix; regression test from T012).
- [X] T018 [P] Note artifact uniqueness (three slots, each a different artifact) on the Item entry in `docs/objects.md`.
- [X] T019 Grep-check the touched shared names (`isUnique`, `artifact1`, `GearLoadout.SLOTS`) across `src/main/kotlin`, `src/test/kotlin` and `docs/` for stale references (renames are repo-wide).
- [X] T020 Run the full gate `./mvnw test` and the unit-testable quickstart scenarios (`specs/004-artifact-aware-gearer/quickstart.md` §1–6).

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: no dependencies.
- **Foundational (Phase 2)**: after Setup; blocks every story.
- **US1 (Phase 3)**: after Foundational.
- **US2 (Phase 4)**: after US1 (its artifact sets come from US1's slot table).
- **US3 (Phase 5)**: after Foundational; runs in parallel with US1/US2 on different files.
- **Polish (Phase 6)**: after the desired stories.

### User Story Dependencies

- **US1 (P1)**: no story dependency.
- **US2 (P1)**: depends on US1 (the artifact slots must exist in the gearer's table); it adds verification, not new mechanics.
- **US3 (P2)**: independent of US1/US2 (different services and test files), needs only T003.

### Within Each User Story

- Tests are written first and must fail before implementation.
- Implementation before the focused run.
- Story complete before the next priority.

### Parallel Opportunities

- T002 alone (reading).
- T003 and T004 in different files after setup.
- After Foundational: US1 (TaskGearService) and US3 (GearPlanService, CandidatePoolTest) in parallel; US2 waits for US1.
- T012 and T013 in parallel (different test files).
- T016, T017, T018 in parallel (different docs).

---

## Parallel Example: User Story 3

```bash
# Two independent test surfaces:
Task: "Gear-plan duplicate-stock cases in src/test/kotlin/com/tellenn/artifacts/simulation/GearPlanServiceTest.kt"
Task: "Advisor artifact grouping pin in src/test/kotlin/com/tellenn/artifacts/advisor/CandidatePoolTest.kt"
```

---

## Implementation Strategy

### MVP First (User Story 1 Only)

1. Complete Setup + Foundational.
2. Complete US1.
3. **STOP and VALIDATE**: `./mvnw test -Dtest=TaskGearServiceTest`, then check the wisdom pass in the quickstart.
4. The crew already gains wisdom from artifacts at this point.

### Incremental Delivery

1. Foundation → the shared unique rule.
2. US1 → wisdom artifacts equipped (MVP).
3. US2 → the fighter's choice pinned through the simulator.
4. US3 → the plan and advisor agree.
5. Polish → docs and the full gate.

---

## Notes

- Artifact uniqueness is a per-character cap, not a stock count (`research.md` #2).
- The same artifact worn in a slot is taken for the whole pass (`research.md` #3).
- [P] tasks touch different files with no unfinished dependency.
- Commit after each task or logical group; stop at every checkpoint to validate.
