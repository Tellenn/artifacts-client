# Implementation Plan: Alchemist crafts potions instead of over-gathering

**Branch**: `009-alchemist-stock-aware` | **Date**: 2026-12-18 | **Spec**: [spec.md](./spec.md)

**Note**: This template is filled in by the `/speckit.plan` command; its definition describes the execution workflow.

## Summary

Bug fix, not a new cap system: Aerith keeps harvesting sunflowers although the bank
holds 7000 and potions could be brewed. Two code-level holes explain it: her
leveling ranking prices every material at its *acquisition* cost (the bank's stock
is invisible to it), and her last-resort branch is an unconditional raw gather with
no bank check. The fix makes the ranking bank-aware (a banked unit costs a
withdrawal, not a gather) and gates the raw gather on a consumption-derived
sufficiency check, so a pass brews or crafts whenever the bank can pay, and only
gathers a material it could actually consume.

## Technical Context

**Language/Version**: Kotlin 2.4.21 on Java 25 (Spring Boot 4.2.0)

**Primary Dependencies**: Spring Boot 4.2.0, Ktor client (CIO), kotlinx-serialization, Spring Data MongoDB, Micrometer - all unchanged; no new dependency

**Storage**: MongoDB is used by the app (bank state cache #17, world graph, event store) but this feature adds no collection and no schema change

**Testing**: JUnit 5 + kotlinx-coroutines-test through `./mvnw test`; the token-less context stays inert, game calls are mocked transports

**Target Platform**: JVM service (Spring Boot) deployed as a Docker container

**Project Type**: single-module backend service

**Performance Goals**: no measurable change; the recipe catalog is already fetched per call and the pass does one extra catalog scan at worst

**Constraints**: deterministic tests (virtual time, no real sleeps), no new configuration keys required, docs updated in the same change

**Scale/Scope**: one account, five characters; the change touches the alchemist's job, two planners and their tests

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle | Gate | Status |
|---|---|---|
| I. The game is the oracle | No game data is invented; the recipe/consumption facts come from the existing item catalog and tests use fixtures mirroring it | PASS |
| II. Every bug is logged and pinned | This feature IS a bug fix: a `docs/bugs.md` entry and a regression test are explicit requirements (FR-007) | PASS |
| III. Document the decision | `docs/roadmap.md` #21 gets the bank-aware decision; spec/plan/research carry the rationale | PASS |
| IV. One pass, one ladder, never mid-action | The change stays inside the job pass; the Manual/Raid/Event/Group-up/Endgame ladder and the interrupt seam are untouched | PASS |
| V. Simulate before you risk | No combat, movement or fight decision changes | PASS (not applicable) |
| VI. Bank first, delegate second, never both | The fix strengthens bank-first: banked stock is priced as already acquired, and the raw gather only serves a real shortfall | PASS |
| VII. Time is the currency | The ranking compares seconds; a banked unit costs a withdrawal time instead of its gather/fight chain; retries stay bounded (idle is a delay, not a failed pass) | PASS |
| VIII. Tests are deterministic | Unit tests with mocked transports and virtual time; no real sleep is raced | PASS |

## Project Structure

### Documentation (this feature)

```text
specs/009-alchemist-stock-aware/
├── plan.md              # This file
├── research.md          # Phase 0 output: the decisions below
├── data-model.md        # Phase 1 output: value objects, no persistence
├── quickstart.md        # Phase 1 output: how to validate
└── checklists/
    └── requirements.md  # Spec quality checklist
```

No `contracts/` directory: the feature adds no external interface, endpoint, event
or schema - the only operator-visible change is an objective label, documented in
the plan and pinned by tests.

### Source Code (repository root)

```text
src/main/kotlin/com/tellenn/artifacts/
├── pilot/jobs/
│   ├── AlchemistCookJob.kt        # pass order: fallback becomes stock-aware
│   └── ResourceProduction.kt     # pass() gains the gather guard + a worked flag
├── services/
│   ├── AlchemistLevelPlanner.kt  # bank-aware next(); consumableUnits()
│   ├── CraftPlanner.kt          # grindChoices() accepts the bank stock overlay
│   ├── MaterialCostEstimator.kt # secondsPerUnit() prices banked units as withdrawals
│   └── ConsumableStockService.kt # unchanged (its reserve policy is declared correct)
src/test/kotlin/com/tellenn/artifacts/
├── pilot/jobs/StarterJobsTest.kt            # the two alchemist fallback expectations change
└── services/
    ├── AlchemistLevelPlannerTest.kt        # consumableUnits + bank-aware choice
    ├── CraftPlannerTest.kt                 # banked recipe ranks first
    └── MaterialCostEstimatorTest.kt        # banked unit costs a withdrawal
docs/
├── bugs.md      # one entry: symptom, root cause, fix, regression test
└── roadmap.md   # #21 decision note
```

**Structure Decision**: single Spring Boot module; the change is confined to the
existing `pilot/jobs` and `services` packages and their tests, plus the two docs.

## Phase 0: Research - decisions

The resolved decisions live in [research.md](./research.md). Summary:

1. **Root cause (from code reading)**: bank-blind recipe ranking plus an
   unconditional raw-gather fallback (`Spec.product == null` skips both the
   bank-refinement and leveling-product paths of `ResourceProduction`).
2. **Bank-aware costing**: `MaterialCostEstimator.secondsPerUnit(code, stock)`
   prices a banked unit at `WITHDRAW_SECONDS`; `CraftPlanner.grindChoices` passes
   the stock through.
3. **Consumption-derived sufficiency**: no new magic cap - a material may be
   gathered only when its bank stock is below what her craftable recipes can
   consume in one pass.
4. **One shared seam**: `ResourceProduction.pass` gains
   `gatherDefault: Boolean = true` and returns whether it did any work; the
   alchemist idles (15 s) only when the pass did nothing.
5. **Reserve policy untouched** (FR-006): `ConsumableStockService`,
   `PotionStockPlanner` and `FoodStockPlanner` are not modified.

## Phase 1: Design

- [data-model.md](./data-model.md) - the value objects (`StockDecision`, the
  bank-cost overlay) and the pass decision rules; no persisted entity.
- [quickstart.md](./quickstart.md) - targeted tests, the full gate and the manual
  objective check.

## Post-design Constitution Check

Re-evaluated after the design: still PASS on every principle. The change adds no
priority level, no interrupt, no persistence, no new dependency and no external
interface; it only makes the alchemist's existing pass choose bank-consuming work
before harvesting. Complexity Tracking is empty.

## Complexity Tracking

> No constitution violation: nothing to justify.
