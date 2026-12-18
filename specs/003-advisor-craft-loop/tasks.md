---

description: "Task list for the advisor-driven loadout and craft loop"
---

# Tasks: Advisor-driven loadout and craft loop

**Input**: Design documents from `specs/003-advisor-craft-loop/`

**Prerequisites**: plan.md, spec.md, research.md, data-model.md, contracts/

**Tests**: Included. The project constitution (Principle VIII) requires a test at
every seam a change adds, and plan.md lists them; backend tests use stubbed
catalogs/evaluators and virtual time. Front-end verification is `npm run lint`,
`npm run build` and the quickstart scenarios (no test runner exists there yet).

**Organization**: Tasks are grouped by user story so each story is independently
implementable and testable.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[Story]**: Which user story this task belongs to (US1, US2, US3, US4)
- Every task names its exact file path

## Path Conventions

- Backend (this repo): `src/main/kotlin/com/tellenn/artifacts/` and
  `src/test/kotlin/com/tellenn/artifacts/`.
- Front end (sibling repo): paths starting with `../artifacts-front/`, e.g.
  `../artifacts-front/src/components/SimulationForm.tsx`.

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Confirm the baseline before touching anything

- [X] T001 Verify the baseline gates and record them as the compatibility baseline: `./mvnw test` in this repo, `npm run lint` and `npm run build` in `../artifacts-front`; no dependency is added in either repository.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: The one shared seam every story consumes

**⚠️ CRITICAL**: No user story work can begin until this phase is complete

- [X] T002 Extract the shared gear seam into `src/main/kotlin/com/tellenn/artifacts/simulation/GearLoadout.kt`: the 13-slot table (`GearOverlay.slot`/`GearOverlay.code` from `data-model.md`), the worn-code lookup and overlay application; rewire `SimulationRequests.kt` and `SimulationService.kt` to it with no behaviour change.
- [X] T003 Unit-test the seam in `src/test/kotlin/com/tellenn/artifacts/simulation/GearLoadoutTest.kt`: the table covers all 13 wire names, an overlay replaces only the named slots, empty slots stay empty, and an unknown slot or a wrong item type is rejected (`data-model.md` `GearOverlay.slot`, `GearOverlay.code`).

**Checkpoint**: One slot list, one overlay rule, shared by the simulation, the advisor and the gear plan.

---

## Phase 3: User Story 1 - The simulator shows the loadout it fought with (Priority: P1) 🎯 MVP

**Goal**: The simulation response says exactly what was simulated: all 13 equipment slots with their worn/overlay source and the potion stacks, rendered next to the result.

**Independent Test**: Run a simulation with a two-slot overlay and a potion override: every slot is listed, only the overridden ones are `OVERLAY`, empty slots are null, and the potion stacks are the override's.

### Tests for User Story 1

- [X] T004 [P] [US1] Unit-test the loadout echo in `src/test/kotlin/com/tellenn/artifacts/simulation/SimulationServiceTest.kt`: all 13 slots in canonical order, `OVERLAY` only for requested slots, empty slots null, potion override reflected, names resolved from the catalog (`data-model.md` `LoadoutSlotView.slot`, `LoadoutSlotView.code`, `LoadoutSlotView.name`, `LoadoutSlotView.source`, `PotionStackView.code`, `PotionStackView.name`, `PotionStackView.quantity`).
- [X] T005 [P] [US1] Contract-test the response shape in `src/test/kotlin/com/tellenn/artifacts/simulation/SimulationControllerTest.kt`: `loadout` present with all slots and potions, and a 400 for an unknown slot (`data-model.md` `SimulationLoadoutView.slots`, `SimulationLoadoutView.potions`).

### Implementation for User Story 1

- [X] T006 [US1] Add `LoadoutSlotView`, `PotionStackView` and `SimulationLoadoutView` to `src/main/kotlin/com/tellenn/artifacts/simulation/SimulationViews.kt`, a `loadout` field on `SimulationView`, and pass the resolved loadout into `SimulationView.from` so the view never reconstructs it from the request.
- [X] T007 [US1] Build the loadout in `src/main/kotlin/com/tellenn/artifacts/simulation/SimulationService.kt` from the post-overlay character and the potion loadout, resolving names through an injected `CatalogCache.items()` (no extra game reads, per research.md #2).
- [X] T008 [P] [US1] Mirror the loadout types in `../artifacts-front/src/types/simulation.ts` and render them in `../artifacts-front/src/components/SimulationForm.tsx` (slot → name, `(vide)` for empty, an `overlay` marker, potion stacks).

**Checkpoint**: US1 is shippable alone: every result is attributable to a loadout.

---

## Phase 4: User Story 2 - Ask the advisor when a simulation loses (Priority: P1)

**Goal**: A losing result offers the advisor for the same character, monster, gear overlay and seed; winners carry the "you could win if you got that" tooltip with their recipe on hover/tap.

**Independent Test**: On a simulation with losses, trigger the advisor: the call carries the same overlay, an overlaid item is never recommended, and hovering a recommended item shows each material's required/banked/missing quantities.

### Tests for User Story 2

- [X] T009 [P] [US2] Extend `src/test/kotlin/com/tellenn/artifacts/advisor/CraftAdvisorServiceTest.kt`: an overlaid item is excluded from the candidates, `query.gear` is echoed, each recipe line has `quantity = banked + missing`, and an unknown bank reports `banked = 0` (`data-model.md` `AdvisorQuery.gear`, `AdvisorItemView.craftSkill`, `AdvisorItemView.recipe`, `AdvisorMaterialView.code`, `AdvisorMaterialView.name`, `AdvisorMaterialView.quantity`, `AdvisorMaterialView.banked`, `AdvisorMaterialView.missing`).

### Implementation for User Story 2

- [X] T010 [US2] Add the optional `gear` field to `AdvisorQuery` and validate it through `GearLoadout` in `src/main/kotlin/com/tellenn/artifacts/advisor/AdvisorRequests.kt`; echo it in `AdvisorQueryView` in `AdvisorViews.kt`.
- [X] T011 [US2] Apply the overlay to the baseline character in `CraftAdvisorService.advise` (`src/main/kotlin/com/tellenn/artifacts/advisor/CraftAdvisorService.kt`) before `pool.build` and the baseline evaluation, so an overlaid item counts as worn.
- [X] T012 [US2] Add `craftSkill` and `recipe` to `AdvisorItemView` and fill them in the recommendation mapper of `src/main/kotlin/com/tellenn/artifacts/advisor/CraftAdvisorService.kt` from the loaded catalog, the item's craft and the bank stock (keeping `missingMaterials` as the 001 summary).
- [X] T013 [P] [US2] Add `../artifacts-front/src/types/advisor.ts` mirrors and a `runAdvisor(query)` server action in `../artifacts-front/src/app/commands/actions.ts` (POST `/advisor/crafts`, error message extraction like `runSimulation`).
- [X] T014 [P] [US2] Build `../artifacts-front/src/components/RecipeTooltip.tsx`: opens on hover and tap, closes on leave/Escape/second tap/outside tap, lists name ×quantity with banked/missing rows (missing highlighted, hidden at 0), unknown bank shows `?`, content scrolls, `role="tooltip"` + `aria-describedby`.
- [X] T015 [US2] Build `../artifacts-front/src/components/AdvisorPanel.tsx` (loading, ranked winners with win rate/mean turns/craftability, no-winner with best attempt, already-winnable, unsupported, error, notes) and wire it into `../artifacts-front/src/components/SimulationForm.tsx`: the action appears only when `losses > 0` and sends character, monster, gear overlay and seed.

**Checkpoint**: US1 and US2 give the full "lose → advise → see the recipe" loop.

---

## Phase 5: User Story 3 - Edit the gear or take the best set from the bank (Priority: P2)

**Goal**: Per-slot gear editing in the form plus one "Meilleur stuff de la banque" action fed by the backend plan, with no scoring left in TypeScript.

**Independent Test**: Edit one slot, run, and the loadout confirms it; press best-gear and every strictly improving slot fills with no bank unit reused across the ring/artifact slots.

### Tests for User Story 3

- [X] T016 [P] [US3] Unit-test `src/test/kotlin/com/tellenn/artifacts/simulation/GearPlanServiceTest.kt`: options filtered by type/level/stock and ranked by `combatAgainst`, `best` only when strictly better, two ring slots never reuse one bank unit, a failed bank read yields worn only with `bankKnown = false` (`data-model.md` `GearPlanView.character`, `GearPlanView.monster`, `GearPlanView.monsterName`, `GearPlanView.bankKnown`, `GearPlanView.slots`, `GearSlotPlanView.slot`, `GearSlotPlanView.type`, `GearSlotPlanView.worn`, `GearSlotPlanView.options`, `GearSlotPlanView.best`, `GearOptionView.code`, `GearOptionView.name`, `GearOptionView.level`, `GearOptionView.score`, `GearOptionView.stock`).
- [X] T017 [P] [US3] Contract-test `POST /simulation/gear-plan` in `src/test/kotlin/com/tellenn/artifacts/simulation/SimulationControllerTest.kt`: the 200 shape, a 400 for a blank/missing monster, a 404 for an unknown character.

### Implementation for User Story 3

- [X] T018 [US3] Add the plan views to `src/main/kotlin/com/tellenn/artifacts/simulation/SimulationViews.kt` and `src/main/kotlin/com/tellenn/artifacts/simulation/GearPlanService.kt`: read the bank (`BankService.contents()`), the catalog (`CatalogCache.items()`) and the monster (`GameApi.docs.monsters`), score with `GearScoring.combatAgainst`, consume stock greedily in slot order; read-only, no equips or withdrawals.
- [X] T019 [US3] Add `POST /simulation/gear-plan` with its 400/404/502 mapping to `src/main/kotlin/com/tellenn/artifacts/simulation/SimulationController.kt`.
- [X] T020 [P] [US3] Add the gear-plan mirrors to `../artifacts-front/src/types/simulation.ts` and replace `bestGearOverlay` with `loadGearPlan(character, monster)` in `../artifacts-front/src/app/commands/actions.ts` (thin fetch, no scoring).
- [X] T021 [US3] Build `../artifacts-front/src/components/GearEditor.tsx` (per-slot select of worn/bank options/current overlay values, per-slot reset, reset-all, best-gear button, loading/empty/error states, 44px touch targets) and wire it into `../artifacts-front/src/components/SimulationForm.tsx`: the overlay feeds the simulation request and any edit clears the advisor panel.
- [X] T022 [US3] Delete the duplicated slot table and combat scoring from `../artifacts-front/src/app/commands/actions.ts` (and unused imports) and grep `GEAR_SLOTS|COMBAT_EFFECTS|combatScore|bestGearOverlay` across `../artifacts-front/` to confirm no copy remains.

**Checkpoint**: The simulator is a what-if tool; all scores come from the backend.

---

## Phase 6: User Story 4 - Tell the crafter to craft it (Priority: P2)

**Goal**: "Faire fabriquer" queues a CRAFT manual order routed by craft skill; banked materials craft now, missing producible materials go to the shared pool, and the order waits then completes without a new click.

**Independent Test**: Submit a craft with banked materials → DONE and the item banked; submit one with missing producible materials → WAITING with chunks in the pool under the item goal, then DONE after the materials land; cancel a waiting one → CANCELLED and its open chunks released.

### Tests for User Story 4

- [X] T023 [P] [US4] Extend `src/test/kotlin/com/tellenn/artifacts/pilot/ManualTaskServiceTest.kt` with a stub `MaterialCrafter`: QUEUED → DONE with banked materials, QUEUED → WAITING when materials are delegated (and back of the lane), WAITING → DONE on the next pass, FAILED for an unknown recipe/low skill, DONE when already banked, and cancel of WAITING → CANCELLED with the need released (`data-model.md` `CraftOrder.code`, `CraftOrder.quantity`, `CraftOrder.character`, `ManualTaskState.WAITING`).
- [X] T024 [P] [US4] Extend `src/test/kotlin/com/tellenn/artifacts/command/CommandControllerTest.kt`: `POST /commands/craft` returns 202 with the QUEUED report, a 400 for an invalid command, `GET /commands/craft` filters the reports, and the runner is the crafter for gear but the alchemist for alchemy/cooking.
- [X] T025 [P] [US4] Extend `src/test/kotlin/com/tellenn/artifacts/engine/InterCharacterBusTest.kt`: releasing a need removes its OPEN chunks, keeps its LOCKED ones and leaves other needs' chunks untouched (`data-model.md` `WorkChunk`).

### Implementation for User Story 4

- [X] T026 [US4] Add `ManualOrder.CRAFT` and its fields/validation to `src/main/kotlin/com/tellenn/artifacts/command/ManualCommand.kt`, and `WAITING` (non-terminal) to `ManualTaskState` in `src/main/kotlin/com/tellenn/artifacts/command/ManualTaskReport.kt`.
- [X] T027 [US4] Add the need-release operation to `src/main/kotlin/com/tellenn/artifacts/engine/InterCharacterBus.kt`: remove a `(requester, itemCode, goal)` need's OPEN chunks and prune its ledger entry; never touch LOCKED chunks.
- [X] T028 [US4] Inject `MaterialCrafter` into `src/main/kotlin/com/tellenn/artifacts/pilot/ManualTaskService.kt`, route CRAFT by recipe skill (crafter vs alchemist, explicit `character` overrides), and execute it: already-in-bank → DONE; `craft` returns a character → DONE with the quantity; delegated pool chunks for the runner with `goal = code` → WAITING with them listed; otherwise FAILED with the cause.
- [X] T029 [US4] Make a WAITING craft survive passes in `src/main/kotlin/com/tellenn/artifacts/pilot/ManualTaskService.kt`: re-queue it at the back of the lane, keep its report id and detail, and call the need release when it is cancelled.
- [X] T030 [US4] Add `POST /commands/craft` (202, 400) and `GET /commands/craft` to `src/main/kotlin/com/tellenn/artifacts/command/CommandController.kt` on the existing manual lane.
- [X] T031 [P] [US4] Add `CRAFT` and `WAITING` to `../artifacts-front/src/types/manual-task.ts`, the `craft` kind to `../artifacts-front/src/app/commands/actions.ts`, and its fields to `../artifacts-front/src/components/ManualOrderForm.tsx` (item + quantity).
- [X] T032 [US4] Add the craft action and cancel control to `../artifacts-front/src/components/AdvisorPanel.tsx`: submit the order (`wait = false`), show id/state with `aria-live`, and allow cancel while `QUEUED`/`WAITING` via the existing `cancelManualOrder`.

**Checkpoint**: The advisor's answer becomes real crew work, with the bus carrying the materials.

---

## Phase 7: Polish & Cross-Cutting Concerns

**Purpose**: Project docs and the final gates

- [X] T033 [P] Add roadmap chapter #25 to `docs/roadmap.md` (decisions from research.md, status) and the new objects to `docs/objects.md` (simulation loadout, gear plan, advisor recipe line, craft order, WAITING state), per the constitution's documentation principle.
- [X] T034 [P] Grep both repositories for the shared names (`GEAR_SLOTS`, `bestGearOverlay`, `ManualTaskState`, `WAITING`, `CRAFT`) and reconcile every caller, test and doc; confirm no scoring or slot list is left in TypeScript.
- [ ] T035 Run `./mvnw test`, then `npm run lint` and `npm run build` in `../artifacts-front`, and walk the quickstart scenarios B1–B6 and F1–F5; reconcile any failure before reporting done.

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: no dependencies
- **Foundational (Phase 2)**: depends on Setup; blocks every story (the shared gear seam)
- **US1 (Phase 3)**: after Foundational
- **US2 (Phase 4)**: after Foundational; independent of US1 (the advisor does not read the simulation view)
- **US3 (Phase 5)**: after Foundational; independent of US1/US2 (the plan is its own endpoint)
- **US4 (Phase 6)**: backend after Foundational and independent of the others; the front-end craft button (T032) needs US2's `AdvisorPanel`
- **Polish (Phase 7)**: after the stories it documents and validates

### User Story Dependencies

- **US1 (P1)**: standalone MVP
- **US2 (P1)**: standalone after the seam; together with US1 it is the first full loop
- **US3 (P2)**: standalone after the seam; feeds the form US2 also uses (different files: editor vs panel)
- **US4 (P2)**: backend standalone; front integrates with US2's panel

### Parallel Opportunities

- Setup is a single gate (T001).
- Foundational: T002 then T003 (same seam, sequential).
- US1: T004 and T005 in parallel (different test files); T006 → T007 sequential in the same view/service chain; T008 (front) in parallel with all backend tasks.
- US2: T009 first; T010 → T011 → T012 sequential (same files); T013 and T014 in parallel (different front files); T015 after T013.
- US3: T016 and T017 in parallel; T018 → T019; T020 (front) in parallel with the backend; T021 → T022.
- US4: T023, T024, T025 in parallel (three test files); T026 and T027 in parallel (command vs engine); T028 → T029; T030 after T026; T031 (front) in parallel with the backend; T032 after T031 and US2's T015.
- Polish: T033 and T034 in parallel; T035 last.

---

## Parallel Example: User Story 1

```text
# Backend tests together (different files):
T004 SimulationServiceTest.kt
T005 SimulationControllerTest.kt
# Then the view/service chain:
T006 SimulationViews.kt → T007 SimulationService.kt
# Front end in parallel from the start:
T008 types/simulation.ts + components/SimulationForm.tsx
```

## Parallel Example: User Story 4

```text
# Three independent test files:
T023 ManualTaskServiceTest.kt
T024 CommandControllerTest.kt
T025 InterCharacterBusTest.kt
# Two independent backend seams:
T026 command/ManualCommand.kt + ManualTaskReport.kt
T027 engine/InterCharacterBus.kt
# Then the lane:
T028 pilot/ManualTaskService.kt → T029 pilot/ManualTaskService.kt → T030 command/CommandController.kt
```

---

## Implementation Strategy

### MVP First (User Story 1 only)

1. Complete Phase 1 and Phase 2 (the shared seam).
2. Complete Phase 3 (US1).
3. **STOP and VALIDATE**: a simulation result shows exactly what it simulated.
4. US1 is independently shippable, but the first full user loop is US1 + US2
   (both P1: see the loadout, then advise a loss).

### Incremental Delivery

1. Setup + Foundational → seam ready.
2. US1 → loadout echo (MVP slice).
3. US2 → advisor + recipe tooltip (the loop's payoff).
4. US3 → gear editor + best-gear plan.
5. US4 → craft order through the work pool.
6. Polish → docs + full gates.

### Parallel Team Strategy

After Phase 2, US1, US2 and US3 touch mostly disjoint backend files
(`SimulationService/Views` vs `advisor/*` vs `GearPlanService/Controller`), so
three workers can take one each; US4's backend is independent too. The front's
`SimulationForm.tsx` and `actions.ts` are the shared reconciliation points, and
US4's front craft button depends on US2's panel.

---

## Notes

- All advisor and gear-plan work stays read-only: no task may craft, equip, buy,
  move or fight on behalf of the plan.
- The craft order is the only mutating path, through the existing manual lane;
  it never self-gathers what it delegated (constitution VI).
- Tests come first within a story and must fail before the implementation.
- `./mvnw test` is the backend gate before any commit; the front's gates are
  lint and build.
