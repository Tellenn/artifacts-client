# Implementation Plan: Fighter helps the crew mid-task

**Branch**: `010-fighter-crew-help` | **Date**: 2026-12-18 | **Spec**: [spec.md](./spec.md)

## Summary

Cloud (the FIGHTER) already serves queued crew work at the start of every job pass, but a task pass can run for the whole task: a monster-drop material queued mid-task waits until it ends and the crafter stays blocked. This plan adds a **standing yield guard on the existing shared interrupt seam**: while the task cycle runs, the timegate asks before every game action whether an open combat chunk Cloud can serve exists; if so, the pass unwinds at that action boundary, the next pass serves the chunk, and the task resumes afterwards (it is kept upstream: no coin, no redraw). A task whose kills are already done is collected before any help, per the clarified spec.

Technical approach: extend `InterruptFlag` with standing requests whose predicate the `CharacterTimegate` evaluates before each action, and have `FighterJob` register one around its task cycle, backed by a cheap capability predicate on `CombatChunkWork`. The detailed decisions are in [research.md](./research.md).

## Technical Context

**Language/Version**: Kotlin 2.4.21 on the JVM (Java 25)

**Primary Dependencies**: Spring Boot 4.2.0 (Spring MVC, Spring Data MongoDB), Ktor client (CIO), kotlinx-serialization, kotlinx-coroutines

**Storage**: MongoDB (world graph, bank state, API error log, event store). This feature adds no collection: the work pool, the interrupt flags and the new guard are in memory by design (roadmap #17: only the bank cache persists).

**Testing**: `./mvnw test` - kotlin-test-junit5, kotlinx-coroutines-test (virtual time), Mockito, Ktor MockEngine

**Target Platform**: JVM server (Temurin 25 in Docker on Linux in production; macOS for development)

**Project Type**: web-service backend + game-automation engine

**Performance Goals**: the per-action help check is in memory (O(open chunks) under the pool lock), adds zero game API calls per action after warm-up and zero cooldown; yield latency is at most one completed action.

**Constraints**: action-granular preemption only (the in-flight action always completes), no new priority level, the task must survive the yield, deterministic tests (virtual time, mock transport), token-less inert test context, Kotlin tab indentation.

**Scale/Scope**: one process, five roster characters, a handful of live work chunks; one fighter sharing one pool with the crew.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle | Gate | Verdict |
|---|---|---|
| I. The game is the oracle | No game data is invented: servability reuses the resource/monster catalogs and the existing claim rules | PASS |
| II. Every bug is logged and pinned | The feature ships tests; if the gap proves to be a lost wake hint, `docs/bugs.md` gets the entry | PASS |
| III. Document the decision, then ship it | A roadmap chapter records the decision; docs are updated with the behaviour | PASS |
| IV. One pass, one ladder, never mid-action | The yield goes through the shared interrupt seam; the in-flight action completes; no new priority | PASS |
| V. Simulate before you risk | The help keeps the ≥90% simulation gate in the serve pass; the guard never fights | PASS |
| VI. Bank first, delegate second | The help serves the shared pool; the fighter never gathers and there is no dual supply | PASS |
| VII. Time is the currency | The one-action bound is the design metric; no blind sleeps or polling loops | PASS |
| VIII. Tests are deterministic | Virtual time, MockEngine and a scripted pool; no real sleeps | PASS |

No violations - the Complexity Tracking section stays empty. Re-checked after Phase 1: the design only extends the existing seam, so every gate still passes.

## Project Structure

### Documentation (this feature)

```text
specs/010-fighter-crew-help/
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
└── checklists/requirements.md
```

`contracts/` is not applicable: the feature adds no external interface (no REST endpoint, no event schema).

### Source Code (repository root)

```text
src/main/kotlin/com/tellenn/artifacts/
├── api/
│   ├── InterruptFlag.kt          # standing interrupt registration (in memory, shared bean)
│   └── CharacterTimegate.kt      # evaluates standing checks before each action
├── pilot/jobs/
│   ├── CombatChunkWork.kt        # cheap "can serve" predicate + cached item classification
│   └── FighterJob.kt            # owns the guard around its task cycle
└── services/
    └── TaskManagementService.kt  # suspends the guard before the reward trip

src/test/kotlin/com/tellenn/artifacts/
├── api/CharacterTimegateTest.kt
├── pilot/jobs/FighterJobTest.kt
└── services/TaskManagementServiceTest.kt
```

**Structure Decision**: the existing single Maven module (Spring Boot app at the repository root) is kept. The feature extends existing files in `api/`, `pilot/jobs/` and `services/`; it adds no module, no new package and no persisted data.

## Complexity Tracking

No constitution violations - nothing to justify.
