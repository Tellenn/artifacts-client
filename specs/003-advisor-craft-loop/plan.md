# Implementation Plan: Advisor-driven loadout and craft loop

**Branch**: `003-advisor-craft-loop` | **Date**: 2026-12-18 | **Spec**: [spec.md](./spec.md)

**Note**: Produced by `/speckit.plan`. The backend lives in this repository (`artifacts-client`); the operator UI lives in the sibling `artifacts-front` Next.js repository, as for feature 002.

## Summary

Close the loop from a losing simulation to real crew work: the simulation response now echoes the exact loadout it fought with (every equipment slot with its worn/overlay source, plus potion stacks); a new read-only gear-plan endpoint ranks the bank's equippable items per slot against the monster so the front can offer a per-slot editor and a one-click "best gear from bank"; the advisor becomes callable from a failed result, accepts the same gear overlay as the simulation, and returns each recommended item's full recipe for the "you could win if you got that" hover window; and a new `CRAFT` manual order lets the operator tell the crafter to build an item, delegating any producible material shortfall to the shared work pool (the crafting bus) and retrying until the materials land.

## Technical Context

**Language/Version**: Kotlin 2.4.21 on JVM 25 (Java toolchain 25) for the backend; TypeScript 5 (strict), React 19.2.4 and Next.js 16.2.7 (App Router) for the front end

**Primary Dependencies**: Backend: Spring Boot 4.2.0 (`spring-boot-starter-web`, `spring-boot-starter-data-mongodb`), kotlinx-serialization-json, kotlinx-coroutines, and the existing internals (`GameApi` free reads, `CatalogCache`, `BankService`, `BattleEngine`, `GearEffects`, `GearScoring`, `InterCharacterBus`, `MaterialCrafter`). Front end: Next.js, React, Tailwind CSS 4 and the existing backend client `src/lib/api.ts`. No new dependency in either repository.

**Storage**: MongoDB, read-only for this feature (item/monster catalogs, `bank_state` cache). The craft orders ride the existing in-memory manual-order queue; no new collection and no writes.

**Testing**: Backend `./mvnw test` (kotlin-test/JUnit 5, kotlinx-coroutines-test, Ktor mock engine) with unit tests for the shared gear loadout, the gear plan, the advisor recipe view and the craft-order lifecycle (WAITING re-queue, cancel release), plus controller contract tests. Front end: `npm run lint` and `npm run build`, then the quickstart scenarios by hand (the front has no test runner today; feature 002's Playwright harness, if it lands, can automate them later).

**Target Platform**: JVM web service (Linux/Docker deployment, macOS development) behind the reverse proxy; browser front end at desktop and phone widths (320–430px)

**Project Type**: Two-repository web application: backend service here, Next.js front end in `../artifacts-front`

**Performance Goals**: Gear plan under 2 s on a typical bank (pure scoring, zero battle simulations); advisor unchanged (single-item answer under 60 s, set-size-2 under 5 min, bounded and reported); craft submission returns immediately (202) and the craft runs in the routed character's next pass

**Constraints**: Advisory stays advisory (never crafts, equips or buys); the real gear score exists once, in Kotlin (`GearScoring.combatAgainst`); the advisor's 100%/30-battle gate and the simulator's mechanics are unchanged; craft work obeys the one priority ladder through the manual lane and never self-gathers what it delegated; in-memory queue, no persistence; deterministic tests; frozen dependency versions; French UI labels; no horizontal scroll at 320px

**Scale/Scope**: Single operator; one craft order executed at a time, FIFO; 13 equipment slots plus two utility stacks; one feature spec spanning a Spring backend and one Next.js page/component tree

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle | Gate | Verdict |
|---|---|---|
| I. The Game Is the Oracle | Item names, recipes, slots and monster stats come from the catalogs; the recipe window shows catalog data and the score reuses `GearScoring.combatAgainst`; no data is invented. | PASS |
| II. Every Bug Is Logged and Pinned | Any bug found while building this lands with a `docs/bugs.md` entry and a pinning test; no bug is known yet. | PASS (process rule) |
| III. Document the Decision, Then Ship It | Adds roadmap chapter #25 and extends `docs/objects.md` with the loadout, gear plan and craft order objects; decisions with alternatives go to `research.md`. | PASS |
| IV. One Pass, One Ladder, Never Mid-Action | The craft order runs in the existing manual lane at the Manual priority, through the existing interrupt seam; a waiting order returns to the back and never blocks the lane; no new priority is invented. | PASS |
| V. Simulate Before You Risk | The feature exposes the simulator's verdict and the advisor's stricter gate; the craft order never triggers a fight and the advisor stays read-only. | PASS |
| VI. Bank First, Delegate Second, Never Both | A craft order goes bank-first through `MaterialCrafter.craft`: a producible shortfall is queued on the shared pool and the crafter does not self-gather it. | PASS |
| VII. Time Is the Currency | The gear plan is instant scoring; the advisor keeps its bounded, reported search; a waiting craft retries on pass boundaries instead of sleeping. | PASS |
| VIII. Tests Are Deterministic | Unit tests use stubbed evaluators/catalogs and virtual time; no real sleeps, no live calls; front-end checks are lint and build. | PASS |
| Technology & repository constraints | Kotlin, tab indentation, JSR-305 strict; no `pom.xml` or dependency change; no secret added; Mongo stays date-typed. | PASS |
| Development workflow & quality gates | `./mvnw test` stays the backend gate; the front adds `npm run lint` and `npm run build`; shared names are grep-checked. | PASS |
| Deployment surface | New endpoints are read-only or manual commands under the existing reverse proxy; no auth change; no SSE change. | PASS |

**Post-design re-check (after Phase 1)**: PASS. The design adds read-only
endpoints, one manual order kind and front-end wiring: it computes no game data
of its own, reuses the bank-first ladder and the existing priority, changes no
upstream mechanic, and keeps every test deterministic. No new violation to
justify.

## Project Structure

### Documentation (this feature)

```text
specs/003-advisor-craft-loop/
├── plan.md              # This file (/speckit.plan command output)
├── spec.md              # The feature specification (created from the request)
├── research.md          # Phase 0 output (/speckit.plan command)
├── data-model.md        # Phase 1 output (/speckit.plan command)
├── quickstart.md        # Phase 1 output (/speckit.plan command)
├── contracts/           # Phase 1 output (/speckit.plan command)
│   ├── simulation-api.md
│   ├── advisor-api.md
│   ├── craft-command.md
│   └── frontend-ui.md
└── tasks.md             # Phase 2 output (/speckit.tasks command - NOT created here)
```

### Source Code (repository root)

Backend (`artifacts-client`):

```text
src/main/kotlin/com/tellenn/artifacts/
├── simulation/
│   ├── GearLoadout.kt          # shared slot table, worn lookup, overlay application, loadout view builder
│   ├── SimulationRequests.kt   # keeps its shape, reads GearLoadout.SLOTS
│   ├── SimulationService.kt    # applies the overlay through GearLoadout, echoes the simulated loadout
│   ├── SimulationViews.kt      # + SimulationLoadoutView / LoadoutSlotView / PotionStackView
│   ├── GearPlanService.kt      # read-only bank plan per slot against a monster (stock-aware, scored by GearScoring.combatAgainst)
│   └── SimulationController.kt # + POST /simulation/gear-plan
├── advisor/
│   ├── AdvisorRequests.kt      # + optional gear overlay, validated like the simulation
│   ├── AdvisorViews.kt         # + AdvisorItemView.craftSkill and recipe lines
│   ├── CraftAdvisorService.kt  # overlay on the baseline; recipe mapping from the loaded catalog
│   ├── CandidatePool.kt        # unchanged
│   └── LoadoutSearch.kt        # unchanged (the evaluator still owns the engine call)
├── command/
│   ├── ManualCommand.kt        # + ManualOrder.CRAFT and its fields
│   ├── ManualTaskReport.kt     # + ManualTaskState.WAITING
│   └── CommandController.kt    # + POST/GET /commands/craft (same manual lane)
├── pilot/
│   └── ManualTaskService.kt    # craft execution, WAITING re-queue, skill-based runner routing
├── engine/
│   └── InterCharacterBus.kt    # + releasing a need's open chunks on cancel
└── services/
    └── CraftProgressionService.kt # its MaterialCrafter.craft stays the one acquisition ladder

src/test/kotlin/com/tellenn/artifacts/
├── simulation/GearLoadoutTest.kt
├── simulation/GearPlanServiceTest.kt
├── simulation/SimulationServiceTest.kt      # loadout echo (extended)
├── simulation/SimulationControllerTest.kt   # gear-plan contract (extended)
├── advisor/CraftAdvisorServiceTest.kt       # overlay baseline + recipe view (extended)
├── command/CommandControllerTest.kt         # /commands/craft contract (extended)
├── pilot/ManualTaskServiceTest.kt           # craft WAITING → DONE, cancel release (extended)
└── engine/InterCharacterBusTest.kt          # need release (extended)
```

Front end (`artifacts-front`):

```text
src/
├── app/commands/actions.ts          # advisor, gear-plan and craft-order server actions
├── app/commands/page.tsx           # passes what the form needs; unchanged behaviour
├── app/simulation/page.tsx         # same form, same props
├── components/SimulationForm.tsx   # loadout display, gear editor, best-gear action, advisor trigger/panel
├── components/GearEditor.tsx       # per-slot selects, per-slot/all reset, best-gear button
├── components/AdvisorPanel.tsx     # ranked options, verdicts, notes, craft buttons, cancel
├── components/RecipeTooltip.tsx    # hover/tap recipe window with banked/missing quantities
├── types/simulation.ts             # + loadout and gear-plan mirrors
├── types/advisor.ts                # new advisor report mirrors
└── types/manual-task.ts            # + WAITING state
```

**Structure Decision**: Backend changes stay in the existing concern packages: `simulation/` gains the shared gear loadout and the gear plan beside the simulator it feeds; `advisor/` extends its own query/report; `command/`, `pilot/` and `engine/` keep the manual lane and work pool as the only craft path. On the front, everything lives around the existing `SimulationForm`, so the feature appears identically on `/simulation` and `/commands` and survives feature 002's navigation rework. The score and slot list exist once, in Kotlin: the front is a consumer.

## Complexity Tracking

> **Fill ONLY if Constitution Check has violations that must be justified**

| Violation | Why Needed | Simpler Alternative Rejected Because |
|-----------|------------|-------------------------------------|
| (none) | | |
