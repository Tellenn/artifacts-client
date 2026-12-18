---
description: "Task list for the rate-limit indicator in the header"
---

# Tasks: Rate-limit indicator in the header

**Input**: Design documents from `/specs/007-rate-limit-header/`

**Prerequisites**: plan.md, spec.md, research.md, data-model.md, contracts/rate-limit-endpoint.md, quickstart.md

**Tests**: included because the project constitution (VIII. Tests Are Deterministic: "Every new behaviour ships with a test at the seam it adds") requires them; the spec itself does not request TDD, so tests sit beside their implementation in each story.

**Organization**: tasks are grouped by user story so each story is independently implementable and testable.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: can run in parallel (different files, no dependency on unfinished tasks)
- **[Story]**: US1 / US2 / US3 from spec.md
- Every task names its exact file path

## Path Conventions

Single project: `src/main/kotlin/com/tellenn/artifacts/…` and `src/test/kotlin/com/tellenn/artifacts/…` at the repository root.

---

## Phase 1: Setup

**Purpose**: a known-green baseline before touching shared rate-limit code.

- [X] T001 Run `./mvnw test -Dtest=RateLimitPacerTest` and record it green before the header parsing is extracted from `src/main/kotlin/com/tellenn/artifacts/api/RateLimitPacer.kt`

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: the shared parser and the in-process snapshot every story reads.

**⚠️ CRITICAL**: no user story can start before this phase is complete.

- [X] T002 Create `RateLimitHeaders` in `src/main/kotlin/com/tellenn/artifacts/api/RateLimitHeaders.kt`: parse `x-ratelimit-{limit,remaining,reset}-{second,minute,hour,day}` into windows, tolerating epoch seconds, epoch millis and ISO-8601 resets, ignoring unknown windows and malformed pairs (fields per `data-model.md` `RateLimitWindowSnapshot.window`, `RateLimitWindowSnapshot.limit`, `RateLimitWindowSnapshot.remaining`, `RateLimitWindowSnapshot.resetAt`)
- [X] T003 [P] Create `src/test/kotlin/com/tellenn/artifacts/api/RateLimitHeadersTest.kt`: epoch seconds, epoch millis, ISO-8601, missing headers → empty, unknown window ignored, malformed numbers skipped
- [X] T004 Refactor `src/main/kotlin/com/tellenn/artifacts/api/RateLimitPacer.kt` to call `RateLimitHeaders` (delete its private parsing); `src/test/kotlin/com/tellenn/artifacts/api/RateLimitPacerTest.kt` must stay green unchanged as the no-behaviour-change proof
- [X] T005 Create `RateLimitTracker` in `src/main/kotlin/com/tellenn/artifacts/api/RateLimitTracker.kt`: an atomic `RateLimitSnapshot` with `observe(headers, at)` (wholesale replacement) and `recordUpstream(windows, at)` for the account-scope fallback read (fields per `data-model.md` `RateLimitSnapshot.windows`, `RateLimitSnapshot.observedAt`, `RateLimitSnapshot.source`)
- [X] T006 [P] Create `src/test/kotlin/com/tellenn/artifacts/api/RateLimitTrackerTest.kt`: wholesale replacement (never a per-window merge), empty header set leaves the snapshot untouched, source labels, concurrent reads see a complete snapshot
- [X] T007 Wire the shared tracker: add the `RateLimitTracker` bean in `src/main/kotlin/com/tellenn/artifacts/api/GameApiConfiguration.kt`, thread it through `src/main/kotlin/com/tellenn/artifacts/api/GameApi.kt` into `src/main/kotlin/com/tellenn/artifacts/api/GameApiHttp.kt` with default parameters so existing call sites compile, and call `tracker.observe(response.headers, clock.instant())` beside `pacer.paceFrom(...)` for every response (success and error)
- [X] T008 Extend `src/test/kotlin/com/tellenn/artifacts/api/RateLimitRetryTest.kt` to prove one scripted response feeds the tracker (fixed clock, scripted engine, virtual time)

**Checkpoint**: foundation ready — the snapshot exists and is fed for free.

---

## Phase 3: User Story 1 - See the allowance without spending it (Priority: P1) 🎯 MVP

**Goal**: `GET /report/rate-limit` serves the observed snapshot; the only upstream read is a coalesced fallback when nothing was ever observed.

**Independent Test**: seed the tracker and call the endpoint: the payload matches the contract and no `/my/rates` call happens. With an empty tracker, many calls within a minute cause at most one `/my/rates` call.

### Tests for User Story 1

- [X] T009 [P] [US1] Create `src/test/kotlin/com/tellenn/artifacts/report/RateLimitReportServiceTest.kt`: served from the snapshot with zero upstream calls; empty tracker → one `/my/rates` read per minute coalesced across concurrent callers; a failed read keeps serving the last value; uses a fixed clock and a scripted engine
- [X] T010 [P] [US1] Extend `src/test/kotlin/com/tellenn/artifacts/report/ReportControllerTest.kt`: `GET /report/rate-limit` answers 200 with the contract shape and `Cache-Control: no-store`

### Implementation for User Story 1

- [X] T011 [P] [US1] Add `RateLimitView` and `RateLimitWindowView` to `src/main/kotlin/com/tellenn/artifacts/report/ReportViews.kt` per `contracts/rate-limit-endpoint.md` (fields per `data-model.md` `RateLimitView.available`, `RateLimitView.source`, `RateLimitView.observedAt`, `RateLimitView.ageSeconds`, `RateLimitView.windows` and `RateLimitWindowView.window`, `RateLimitWindowView.limit`, `RateLimitWindowView.remaining`, `RateLimitWindowView.resetAt`)
- [X] T012 [P] [US1] Add `RateLimitConfig` (`refreshInterval`, default one minute) and its Spring registration in a new `src/main/kotlin/com/tellenn/artifacts/report/ReportConfiguration.kt`, plus the `artifacts-client.report.rate-limit.refresh-interval` entry in `src/main/resources/application.yaml`
- [X] T013 [US1] Implement `RateLimitReportService` in `src/main/kotlin/com/tellenn/artifacts/report/RateLimitReportService.kt`: snapshot → view with `ageSeconds` from the server clock; fallback `/my/rates` guarded by a mutex and a last-attempt timestamp (at most one per refresh interval, shared by all callers), mapped from the `account` scope; never throws
- [X] T014 [US1] Add `GET /report/rate-limit` to `src/main/kotlin/com/tellenn/artifacts/report/ReportController.kt` (delegating through `src/main/kotlin/com/tellenn/artifacts/report/ReportService.kt`) returning `ResponseEntity` with `Cache-Control: no-store`

**Checkpoint**: US1 works alone: the header data is available at zero cost. MVP.

---

## Phase 4: User Story 2 - Know when capacity comes back (Priority: P2)

**Goal**: each window carries a clamped countdown and a fixed order, so the chips can say when capacity returns.

**Independent Test**: with a snapshot whose hour window reset is in the past and second window still fresh, the view lists second/minute/hour in order, the past reset is `0`, and no value is negative.

### Tests for User Story 2

- [X] T015 [US2] Extend `src/test/kotlin/com/tellenn/artifacts/report/RateLimitReportServiceTest.kt`: `resetInSeconds = max(0, resetAt − now)`, a past reset clamps to zero, fixed second/minute/hour order with day last when present, and a zero-remaining window keeps its `limit`

### Implementation for User Story 2

- [X] T016 [US2] Add `resetInSeconds` to the view mapping and sort windows in `RateLimitWindowSnapshot.window` order inside `src/main/kotlin/com/tellenn/artifacts/report/RateLimitReportService.kt` (fields per `data-model.md` `RateLimitWindowView.resetInSeconds`, `RateLimitWindowView.resetAt`)
- [X] T017 [P] [US2] Add an exhausted-window example (`remaining: 0`) to `specs/007-rate-limit-header/contracts/rate-limit-endpoint.md` and restate the chip obligation (zero distinguished by text/icon, countdown from `resetInSeconds`)

**Checkpoint**: US1 and US2 both work independently.

---

## Phase 5: User Story 3 - An honest indicator, never a broken page (Priority: P3)

**Goal**: stale data is labelled, unknown is explicit, and any upstream failure is contained.

**Independent Test**: with a snapshot older than one minute the view says `stale: true` with its age and no new upstream read happens; with no snapshot and a failing upstream the endpoint still answers 200.

### Tests for User Story 3

- [X] T018 [US3] Extend `src/test/kotlin/com/tellenn/artifacts/report/RateLimitReportServiceTest.kt`: `ageSeconds > refresh interval` → `stale: true` with the value kept and no upstream read; empty tracker + failing upstream → the unavailable shape; an exception from the upstream never escapes
- [X] T019 [P] [US3] Extend `src/test/kotlin/com/tellenn/artifacts/report/ReportControllerTest.kt`: an upstream failure still answers 200 with the last known or unavailable payload

### Implementation for User Story 3

- [X] T020 [US3] Add the `stale` computation (`ageSeconds > refreshInterval`) in `src/main/kotlin/com/tellenn/artifacts/report/RateLimitReportService.kt` (field per `data-model.md` `RateLimitView.stale`)
- [X] T021 [US3] Implement the unavailable shape and failure isolation in `src/main/kotlin/com/tellenn/artifacts/report/RateLimitReportService.kt`: `available: false` with null `source`/`observedAt`, `ageSeconds: 0` and empty `windows` when nothing was observed (per `data-model.md` `RateLimitView.available`, `RateLimitView.observedAt`, `RateLimitView.ageSeconds`, `RateLimitView.source`), catching and logging every upstream error

**Checkpoint**: all three stories work independently.

---

## Phase 6: Polish & Cross-Cutting Concerns

- [X] T022 [P] Document the decision: add the roadmap chapter for the indicator in `docs/roadmap.md` and the rate-limit note in `docs/game-api.md`; update the Report API line in `docs/architecture.md` (Constitution III)
- [X] T023 [P] Verify the front-end handoff: every client obligation in `specs/007-rate-limit-header/contracts/rate-limit-endpoint.md` maps to a spec FR, and note that the header UI lands in the `artifacts-front` repo
- [ ] T024 Run `./mvnw test` on the full suite and the quickstart scenarios 1–6 in `specs/007-rate-limit-header/quickstart.md`
- [X] T025 Regression guard: confirm `src/test/kotlin/com/tellenn/artifacts/api/RateLimitPacerTest.kt` and the API metrics tests are unchanged and green, proving pacing and call accounting did not move

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: no dependencies.
- **Foundational (Phase 2)**: after Setup; blocks every story (T002–T008).
- **US1 (Phase 3)**: after Foundational. T012 (config) and T011 (views) block T013 (service), which blocks T014 (endpoint).
- **US2 (Phase 4)**: after US1 (it extends the same service and its test file).
- **US3 (Phase 5)**: after US1; independent of US2 in behaviour but shares T013's service file, so run it after US2 to avoid file conflicts.
- **Polish (Phase 6)**: after the desired stories.

### Within Each Story

- Tests are written with (or before) their implementation and must fail first.
- Views/config → service → endpoint.
- One story complete before the next priority starts.

### Parallel Opportunities

- T003 and T006 (foundational tests) run in parallel with each other once T002/T005 exist.
- T009/T010 and T011/T012 are pairwise parallel (different files) inside US1.
- US2's T017 is parallel with T015/T016 (docs file vs code).
- Polish T022/T023/T025 are parallel.

---

## Parallel Example: User Story 1

```bash
# Different files, no mutual dependency:
Task: "Create RateLimitReportServiceTest scenarios in src/test/kotlin/com/tellenn/artifacts/report/RateLimitReportServiceTest.kt"
Task: "Extend ReportControllerTest for GET /report/rate-limit in src/test/kotlin/com/tellenn/artifacts/report/ReportControllerTest.kt"
Task: "Add RateLimitView DTOs to src/main/kotlin/com/tellenn/artifacts/report/ReportViews.kt"
Task: "Add RateLimitConfig and its yaml entry in src/main/kotlin/com/tellenn/artifacts/report/ReportConfiguration.kt"
```

---

## Implementation Strategy

### MVP First (User Story 1 only)

1. Setup + Foundational (the parser, the tracker, the wiring).
2. US1: the endpoint serving the snapshot with the coalesced fallback.
3. **STOP and VALIDATE**: quickstart scenarios 1–4.
4. Demo the header against the front-end.

### Incremental Delivery

1. Foundation → snapshot fed for free.
2. US1 → MVP endpoint, zero cost.
3. US2 → countdowns and ordering.
4. US3 → stale/unknown/unavailable.
5. Polish → docs, contract handoff, full suite.

---

## Notes

- [P] tasks touch different files and have no unfinished dependency.
- The front-end half (chips, minute poll, hidden-tab handling) is delivered in the `artifacts-front` repo against the contract; no front-end code lives here.
- Commit after each task or logical group; stop at any checkpoint to validate.
