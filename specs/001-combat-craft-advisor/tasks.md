---

description: "Task list for the combat craft advisor"
---

# Tasks: Combat Craft Advisor

**Input**: Design documents from `/specs/001-combat-craft-advisor/`

**Prerequisites**: plan.md, spec.md, research.md, data-model.md, contracts/advisor-api.md

**Tests**: Included. The project constitution (Principle VIII) requires a test at
every seam a change adds; the search tests use a stub evaluator so they stay
deterministic and fast.

**Organization**: Tasks are grouped by user story so each story is independently
implementable and testable.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[Story]**: Which user story this task belongs to (US1, US2, US3)
- Every task names its exact file path

## Path Conventions

Single Spring web service: `src/main/kotlin/com/tellenn/artifacts/` and
`src/test/kotlin/com/tellenn/artifacts/`, with this feature in the `advisor/`
package.

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: The advisor package's shared types and test fixtures

- [X] T001 Create the `advisor/` package and `AdvisorQuery` with its validation in `src/main/kotlin/com/tellenn/artifacts/advisor/AdvisorRequests.kt` (`data-model.md` `AdvisorQuery.monster` required, `AdvisorQuery.character` optional defaulting to the fighter, `AdvisorQuery.maxSetSize` 1..3 default 2, `AdvisorQuery.craftableNow`, `AdvisorQuery.seed`)
- [X] T002 [P] Define the serialized report shapes in `src/main/kotlin/com/tellenn/artifacts/advisor/AdvisorViews.kt` (`data-model.md` `AdvisorReport` with `Recommendation`, `bounds`, `bestAttempt`, `unsupported`, `notes`)
- [X] T003 [P] Add shared test fixtures and a stub evaluator in `src/test/kotlin/com/tellenn/artifacts/advisor/AdvisorFixtures.kt` (a monster, a character baseline, an item catalog, a bank map, and a deterministic fake `CandidateOutcome` source)

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Core seams every story depends on

**⚠️ CRITICAL**: No user story work can begin until this phase is complete

- [X] T004 Implement the candidate pool in `src/main/kotlin/com/tellenn/artifacts/advisor/CandidatePool.kt`: equipment slot mapping, craftable (recipe known + skill level) and usable filters, worn/banked exclusion, and `GearScoring.combatAgainst` pre-ranking capped at 8 per slot (`data-model.md` `CraftableItem.craftable`, `CraftableItem.owned`, `LoadoutCandidate.items` no duplicate slot)
- [X] T005 Implement the evaluation seam in `src/main/kotlin/com/tellenn/artifacts/advisor/LoadoutSearch.kt`: a suspend evaluator with a real adapter over `BattleEngine.runSimulation` (`GearEffects.withGear`, 30 battles, per-candidate seed derived from `LoadoutCandidate.key`) and the stub for tests (`data-model.md` `CandidateOutcome.battles`; it returns the raw outcome, the gate policy belongs to ranking)
- [X] T006 Implement gate filtering, ranking and best-attempt fallback in `src/main/kotlin/com/tellenn/artifacts/advisor/AdvisorRanking.kt`: the strict gate is 100% wins over 30 battles (all battles won), then `Recommendation.rank` by smallest set size, then `CandidateOutcome.meanTurns`, then availability, with `AdvisorReport.bestAttempt` for the non-winning best
- [X] T007 Wire `POST /advisor/crafts` in `src/main/kotlin/com/tellenn/artifacts/advisor/AdvisorController.kt` with the `400`/`404`/`502` mapping and a service placeholder (`contracts/advisor-api.md`)

**Checkpoint**: The endpoint exists, the evaluator is real, and each story can now fill its slice.

---

## Phase 3: User Story 1 - Best single craft against a monster (Priority: P1) 🎯 MVP

**Goal**: One monster in, a ranked single-item answer out, with already-winnable and nothing-wins verdicts, under the strict 100% gate.

**Independent Test**: Query a monster with a known craftable upgrade and re-simulate the recommended loadout: the claimed 100% win rate reproduces.

### Tests for User Story 1

- [X] T008 [P] [US1] Unit-test the singles search, the seed stability and the loadout budget in `src/test/kotlin/com/tellenn/artifacts/advisor/LoadoutSearchTest.kt`
- [X] T009 [P] [US1] Unit-test the ranking: 100%-gate filtering, smallest-set ordering and the best-attempt fallback in `src/test/kotlin/com/tellenn/artifacts/advisor/AdvisorRankingTest.kt`
- [X] T010 [US1] Pin the strict gate: a 29/30 candidate is rejected and a 30/30 candidate accepted, in `src/test/kotlin/com/tellenn/artifacts/advisor/AdvisorRankingTest.kt` (same file as T009, so it runs after it)
- [X] T011 [P] [US1] Contract-test the single-recommendation response shape, the unknown-monster `400` and the unsupported boss report in `src/test/kotlin/com/tellenn/artifacts/advisor/AdvisorControllerTest.kt`
- [X] T012 [P] [US1] Pin the real engine on one catalog monster/item pair (30/30 wins) in `src/test/kotlin/com/tellenn/artifacts/advisor/CraftAdvisorServiceTest.kt`

### Implementation for User Story 1

- [X] T013 [US1] Implement the singles search loop with the 5,000-loadout hard budget in `src/main/kotlin/com/tellenn/artifacts/advisor/LoadoutSearch.kt`
- [X] T014 [US1] Implement `CraftAdvisorService` orchestration in `src/main/kotlin/com/tellenn/artifacts/advisor/CraftAdvisorService.kt`: resolve the monster (`CatalogCache.monsters`), load the baseline character (free read, same path as `SimulationService`), read the bank with a UNKNOWN fallback, run pool → search → rank
- [X] T015 [US1] Implement the baseline verdict (already winnable) and the unsupported-encounter report (group-only boss, non-fightable code) in `src/main/kotlin/com/tellenn/artifacts/advisor/CraftAdvisorService.kt` (`data-model.md` `MonsterProfile.groupOnly`)
- [X] T016 [US1] Return the bounded recommendation list plus `bounds` from the controller in `src/main/kotlin/com/tellenn/artifacts/advisor/AdvisorController.kt`

**Checkpoint**: US1 is fully functional on its own: a single-item answer with every verdict the spec's US1 lists.

---

## Phase 4: User Story 2 - Craft a combination when one item is not enough (Priority: P2)

**Goal**: Small sets (a weapon plus a potion, two gear pieces, a consumable stack) when no single item wins.

**Independent Test**: On a monster where no single craftable item clears the gate but a pair does, the pair is returned and re-simulating it clears the gate.

### Tests for User Story 2

- [X] T017 [P] [US2] Unit-test pair enumeration: runs only when no single passes, never repeats a slot, never repeats a potion, respects `maxSetSize` in `src/test/kotlin/com/tellenn/artifacts/advisor/LoadoutSearchTest.kt`
- [X] T018 [P] [US2] Unit-test the truncation flag and the reported bounds when the cap is hit in `src/test/kotlin/com/tellenn/artifacts/advisor/AdvisorRankingTest.kt`

### Implementation for User Story 2

- [X] T019 [US2] Implement bounded pair enumeration with the set-size and loadout caps in `src/main/kotlin/com/tellenn/artifacts/advisor/LoadoutSearch.kt` (`data-model.md` `LoadoutCandidate.setSize`, `LoadoutCandidate.items` no duplicate slot or potion)
- [X] T020 [US2] Add potion stack candidates to the pool and evaluate them through the engine's `potions` parameter in `src/main/kotlin/com/tellenn/artifacts/advisor/CandidatePool.kt` and `LoadoutSearch.kt`
- [X] T021 [US2] Report the search bounds and the `truncated` flag in the response in `src/main/kotlin/com/tellenn/artifacts/advisor/AdvisorViews.kt`

**Checkpoint**: US1 and US2 work independently; pairs appear only when they are the smallest winner.

---

## Phase 5: User Story 3 - Only recommend what the crew can really craft (Priority: P3)

**Goal**: Every recommendation says whether it is craftable now or which materials are missing.

**Independent Test**: An item with no recipe and an item with absent bank materials never appear as craftable-now; the second lists its missing materials.

### Tests for User Story 3

- [X] T022 [P] [US3] Unit-test availability: recipe/skill filtering, missing material quantities, and the bank-unknown status in `src/test/kotlin/com/tellenn/artifacts/advisor/CandidatePoolTest.kt`
- [X] T023 [P] [US3] Unit-test `craftableNow` filtering and the owned-item exclusion in `src/test/kotlin/com/tellenn/artifacts/advisor/CraftAdvisorServiceTest.kt`

### Implementation for User Story 3

- [X] T024 [US3] Implement per-item bank availability annotation in `src/main/kotlin/com/tellenn/artifacts/advisor/CraftAdvisorService.kt` (`data-model.md` `BankAvailability.status`, `BankAvailability.stock`, `Recommendation.availability`: missing = recipe units × quantity − stock, clipped at zero)
- [X] T025 [US3] Apply the `craftableNow` request filter and the fixed operator notes (food not ranked by the simulator) in `src/main/kotlin/com/tellenn/artifacts/advisor/CraftAdvisorService.kt` and `AdvisorViews.kt`

**Checkpoint**: All three stories are independently functional; every answer is actionable.

---

## Phase 6: Polish & Cross-Cutting Concerns

**Purpose**: Project docs, performance guard and final validation

- [X] T026 [P] Add roadmap chapter #24 to `docs/roadmap.md` (decisions from `research.md`, status done) and the advisor objects to `docs/objects.md`, per the constitution's documentation principle
- [X] T027 [P] Add a performance-guard test proving the loadout budget bounds a full-pool search with the stub evaluator in `src/test/kotlin/com/tellenn/artifacts/advisor/AdvisorPerformanceTest.kt`
- [X] T028 Run `./mvnw test`, reconcile failures, and walk the quickstart scenarios in `specs/001-combat-craft-advisor/quickstart.md`

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: no dependencies
- **Foundational (Phase 2)**: depends on Setup; blocks every story
- **US1 (Phase 3)**: depends on Foundational
- **US2 (Phase 4)**: depends on US1's search loop (T019 needs T013) and evaluator
- **US3 (Phase 5)**: depends on US1's service (T024 needs T014); independent of US2
- **Polish (Phase 6)**: depends on the stories it documents and validates

### User Story Dependencies

- **US1**: independent after Foundational (MVP)
- **US2**: extends US1's search; cannot stand alone before US1 exists
- **US3**: extends US1's service; can run in parallel with US2 once US1 is done

### Parallel Opportunities

- Setup: T002 and T003 in parallel after T001
- US1 tests: T008, T009, T011 and T012 touch different files and run in parallel; T010 follows T009 (same test file)
- After US1: US2 (T017–T021) and US3 (T022–T025) touch mostly different files and can be split across two workers; the shared files (`LoadoutSearch.kt`, `CraftAdvisorService.kt`) are the reconciliation points
- Polish: T026 and T027 in parallel

## Parallel Example: User Story 1

```text
# With four workers after the Foundational checkpoint:
T008 LoadoutSearchTest.kt
T009 AdvisorRankingTest.kt → T010 AdvisorRankingTest.kt   # same file, sequential
T011 AdvisorControllerTest.kt
T012 CraftAdvisorServiceTest.kt
# then the implementation chain:
T013 LoadoutSearch.kt → T014 CraftAdvisorService.kt → T015 CraftAdvisorService.kt → T016 AdvisorController.kt
```

## Implementation Strategy

**MVP first**: deliver US1 only (T001–T016) and validate it against the quickstart's
scenarios 1–3, 6–8. **Incremental delivery**: add US2 (sets and bounds) then US3
(availability), each behind its own tests. **Docs last, same change**: T026 keeps the
roadmap and object catalog honest.

## Notes

- All advisor work stays read-only: no task may craft, equip, buy, move or fight.
- The gate is 100% (every one of 30 simulated battles won), stricter than the
  crew's runtime 90%: a recommendation must be a sure thing, and the report shows
  wins/battles so the sample's uncertainty stays visible.
- Search tests use the stub evaluator; only T012 touches the real engine, once.
- `./mvnw test` is the gate before any commit.
