# Implementation Plan: Combat Craft Advisor

**Branch**: `001-combat-craft-advisor` | **Date**: 2026-12-18 | **Spec**: [spec.md](./spec.md)

**Note**: This template is filled in by the `/speckit.plan` command; its definition describes the execution workflow.

## Summary

An on-demand advisor that answers "what could I craft to beat this monster?" for a solo fighter: it builds the pool of craftable, usable items (equipment and simulated potions), evaluates single items and bounded combinations through the existing local battle simulator against a strict 100%/30-battle gate, ranks the winners by smallest set → fewest mean turns → material availability, and annotates each with what is craftable now versus what materials are missing. It is exposed as a typed, read-only REST endpoint, performs no game action and adds no persistence.

## Technical Context

**Language/Version**: Kotlin 2.4.21 on JVM 25 (Java toolchain 25)

**Primary Dependencies**: Spring Boot 4.2.0 (`spring-boot-starter-web`, `spring-boot-starter-data-mongodb`), kotlinx-serialization-json, kotlinx-coroutines, and the project's existing internals: `GameApi` free reads, `CatalogCache` (item/monster catalogs), `BattleEngine.runSimulation`, `GearEffects.withGear`, `GearScoring`, `BankService.contents()`

**Storage**: MongoDB, read-only for this feature (existing item/monster catalogs and the `bank_state` cache); no new collection, no writes

**Testing**: `./mvnw test` with kotlin-test (JUnit 5), kotlinx-coroutines-test and the Ktor mock engine; the advisor's search is unit-tested against a stubbed battle evaluator, and the real engine is pinned by one catalog-fixture test

**Target Platform**: JVM web service (Linux/Docker deployment, macOS development)

**Project Type**: single-project Spring web service

**Performance Goals**: single-item answer under 60 s for the full candidate pool; set-size-2 answer under 5 min (spec SC-004) on the search caps below

**Constraints**: advisory only (no craft, equip, buy, move or fight); free game reads only; deterministic for a given seed; bounded search whose bounds are always reported; tab indentation, strict JSR-305, frozen dependency versions; grouped/raid encounters reported unsupported

**Scale/Scope**: one query at a time per request; candidate pool capped per equipment slot after pre-ranking; at most 5,000 simulated loadouts per query (see research.md)

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle | Gate | Verdict |
|---|---|---|
| I. The Game Is the Oracle | Item effects, slots, recipes and monster stats come from the catalogs; nothing is invented. Interpretations (e.g. consumable scope) are documented | PASS |
| II. Every Bug Is Logged and Pinned | Any bug found while building this follows `docs/bugs.md` + a pinning test; no bug is known yet | PASS (process rule) |
| III. Document the Decision, Then Ship It | Adds roadmap chapter #24 and keeps the SDD artifacts as the decision record; `docs/objects.md` gets the advisor objects | PASS |
| IV. One Pass, One Ladder, Never Mid-Action | The advisor is an on-demand read-only tool: it runs no loop, owns no priority step and never interrupts a pass | PASS |
| V. Simulate Before You Risk | The advisor's only verdict is a simulator verdict, at a stricter 100%/30-battle gate than the constitution's ≥90% floor; it never triggers a fight | PASS |
| VI. Bank First, Delegate Second, Never Both | Bank stock is read only to annotate availability; the advisor neither crafts nor delegates | PASS |
| VII. Time Is the Currency | Ranking uses mean turns; the search is bounded and reports its bounds; deterministic seeding avoids rerun waste | PASS |
| VIII. Tests Are Deterministic | Seeded simulations and a stubbed evaluator in unit tests; no real sleeps or live calls | PASS |

No violations: Complexity Tracking stays empty.

## Project Structure

### Documentation (this feature)

```text
specs/001-combat-craft-advisor/
├── plan.md              # This file (/speckit.plan command output)
├── research.md          # Phase 0 output (/speckit.plan command)
├── data-model.md        # Phase 1 output (/speckit.plan command)
├── quickstart.md        # Phase 1 output (/speckit.plan command)
├── contracts/           # Phase 1 output (/speckit.plan command)
│   └── advisor-api.md
├── checklists/
│   └── requirements.md
└── tasks.md             # Phase 2 output (/speckit.tasks command - NOT created here)
```

### Source Code (repository root)

```text
src/main/kotlin/com/tellenn/artifacts/
└── advisor/
    ├── AdvisorController.kt        # POST /advisor/crafts (typed request/response)
    ├── AdvisorRequests.kt          # AdvisorQuery + validation
    ├── AdvisorViews.kt             # the serialized report (recommendations, bounds)
    ├── CraftAdvisorService.kt      # orchestration: catalogs, baseline, bank, search, annotation
    ├── CandidatePool.kt            # craftable/usable pool, slot mapping, domination pruning
    ├── LoadoutSearch.kt            # singles then bounded pairs, seeded evaluation
    └── AdvisorRanking.kt           # gate filter, ranking, best-attempt fallback

src/test/kotlin/com/tellenn/artifacts/advisor/
├── CandidatePoolTest.kt
├── LoadoutSearchTest.kt
├── AdvisorRankingTest.kt
├── CraftAdvisorServiceTest.kt
└── AdvisorControllerTest.kt
```

**Structure Decision**: Single project, one new `advisor/` package beside the existing domain packages (`simulation/`, `report/`, `command/`, `services/`). The package follows the project's one-concern-per-class style and keeps the REST surface (`AdvisorController`) separate from the pure search (`LoadoutSearch`, `AdvisorRanking`) so the search is unit-testable without Spring or the game.

## Complexity Tracking

> **Fill ONLY if Constitution Check has violations that must be justified**

| Violation | Why Needed | Simpler Alternative Rejected Because |
|-----------|------------|-------------------------------------|
| (none) | | |
