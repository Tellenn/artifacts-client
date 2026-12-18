# Implementation Plan: Chunk-bounded gathering

**Branch**: `n/a` (no branch hook configured; feature directory `specs/005-chunk-bounded-gathering`) | **Date**: 2026-12-18 | **Spec**: [spec.md](./spec.md)

## Summary

A character serving a shared work chunk currently runs a whole production
pass: it gathers to the bag's 80% unload threshold, banks, and only then
reports progress. A 17-unit need therefore costs a bag of gathering, and the
objective label reads `(0/17)` for the whole pass because it shows only the
chunk's `banked` field.

The fix bounds a served chunk's work by its **remaining need** (quantity −
banked − carried) and attributes delivery from the serving character's **own
snapshots** instead of a shared-bank delta. `ProductionService.gather` and
`RoamingCombatService.grind` report each post-action character snapshot to the
serving pass through a progress callback; the pass turns a carried-units drop
into delivered units (clamped to the need) and keeps a display-only `carried`
field on the chunk current, which the objective label and `/report/queue` read
as `min(quantity, banked + carried)`.

## Technical Context

**Language/Version**: Kotlin 2.4.21 on Java 25 (Spring Boot 4.2.0)

**Primary Dependencies**: Spring Boot (web, data MongoDB), kotlinx-serialization, Ktor client, kotlinx-coroutines

**Storage**: MongoDB for report/error persistence; this feature's state stays in memory (work pool) plus the existing `BankState` cache

**Testing**: JUnit 5 + `kotlin.test` with `kotlinx-coroutines-test` (`runTest`), scripted `GameApi` doubles; `./mvnw test`

**Target Platform**: JVM 25 server

**Project Type**: single-module Spring Boot web service

**Performance Goals**: no extra game API call per pass; the cap removes gather actions; report reads stay in memory (no character fetch per poll)

**Constraints**: frozen dependency versions (no new dependency), tab indentation, deterministic tests (virtual time), the game is the oracle, the bank is the only persistence

**Scale/Scope**: a crew of 5 characters, chunks of at most 80 units, a bank of thousands of stacks

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle | Gate | Status |
|-----------|------|--------|
| I. The game is the oracle | The cap is checked between game actions; no yield is assumed (a single action may overshoot) | PASS |
| II. Every bug is logged and pinned | The plan includes a `docs/bugs.md` entry and regression tests for each acceptance scenario | PASS |
| III. Document the decision, then ship it | A decision entry lands in roadmap #4; `docs/objects.md` and `docs/bugs.md` are updated in the same change | PASS |
| IV. One pass, one ladder, never mid-action | The pass stays self-contained and ends banked; the cap only runs between actions; preemption is untouched | PASS |
| V. Simulate before you risk | No combat decision changes; the existing gate stays where it is | PASS (N/A) |
| VI. Bank first, delegate second, never both | In-flight supply becomes genuinely bounded by one chunk; no new supply path | PASS |
| VII. Time is the currency | The change removes wasted gathering seconds; retry behavior is untouched | PASS |
| VIII. Tests are deterministic | New tests use scripted API doubles and virtual time, no real sleep | PASS |

No violation requires justification: the Complexity Tracking table stays empty.

## Project Structure

### Documentation (this feature)

```text
specs/005-chunk-bounded-gathering/
├── plan.md              # This file
├── research.md          # Phase 0 output
├── data-model.md        # Phase 1 output
├── quickstart.md        # Phase 1 output
├── contracts/           # Phase 1 output
│   ├── report-queue-api.md
│   └── chunk-serving.md
└── tasks.md             # Phase 2 output (/speckit.tasks command)
```

### Source Code (repository root)

```text
src/main/kotlin/com/tellenn/artifacts/
├── engine/InterCharacterBus.kt          # WorkChunk.carried + remaining/secured; carried() update; reset on lock/release
├── services/InventoryFill.kt            # shared carried(character, itemCode) helper
├── services/ProductionService.kt        # gather() reports each snapshot through onProgress
├── services/RoamingCombatService.kt      # grind() reports each snapshot through onProgress
├── pilot/jobs/ChunkDelivery.kt          # new: own-snapshot delivery reporter (clamped, display progress)
├── pilot/jobs/ResourceProduction.kt      # serveChunk: bounded gather/craft, delivery via ChunkDelivery
├── pilot/jobs/CombatChunkWork.kt         # delivery via ChunkDelivery instead of a bank delta
├── report/ObjectiveService.kt           # label from the chunk's secured progress
├── report/ReportViews.kt                # WorkChunkView.carried
└── report/ReportService.kt              # maps carried into the view

src/test/kotlin/com/tellenn/artifacts/
├── engine/InterCharacterBusTest.kt
├── services/InventoryFillTest.kt
├── services/ProductionServiceTest.kt
├── services/RoamingCombatServiceTest.kt
├── pilot/jobs/ResourceProductionTest.kt
├── pilot/jobs/FighterJobTest.kt
└── report/ObjectiveServiceTest.kt
```

**Structure Decision**: the project is a single Spring Boot module
(`src/main/kotlin`, `src/test/kotlin`) under package
`com.tellenn.artifacts`. The change follows the existing layering: low-level
services call the game API, `pilot/jobs` composes them, `engine` owns the
shared pool, `report` renders it.

## Complexity Tracking

> No constitution violation: nothing to justify.
