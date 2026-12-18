# Implementation Plan: Rate-limit indicator in the header

**Branch**: `007-rate-limit-header` | **Date**: 2026-12-18 | **Spec**: [spec.md](./spec.md)

## Summary

Expose the crew's remaining game-API allowance to the report front-end through a read-only report endpoint backed by an in-process snapshot. Every game response already carries the `X-RateLimit-*` headers the pacer parses, so a tracker can keep the newest complete snapshot for free. The endpoint serves it with its age and staleness, and only performs a dedicated `/my/rates` read (at most once per minute, shared by every viewer) when nothing has ever been observed. The front-end header polls it once a minute and renders three chips; it never talks to the game API. The front-end half lives in the separate `artifacts-front` repo and is built against the endpoint contract in [contracts/rate-limit-endpoint.md](./contracts/rate-limit-endpoint.md).

## Technical Context

**Language/Version**: Kotlin 2.4.21 on Java 25 (JVM toolchain)

**Primary Dependencies**: Spring Boot 4.2.0 (web MVC, Spring Data MongoDB), Ktor client, kotlinx-serialization; no new dependency

**Storage**: MongoDB for the existing catalog / bank / event caches (untouched); the allowance snapshot is in-memory only; the refresh interval is `application.yaml` config

**Testing**: JUnit 5 + kotlinx-coroutines-test via `./mvnw test`; scripted Ktor engine for HTTP, a fixed clock for the one-minute coalescing

**Target Platform**: JVM server (Linux container in production, macOS for development)

**Project Type**: single project — Spring Boot web service (pilot engine + report REST API); the report front-end is a separate repository

**Performance Goals**: zero additional game-API calls while allowance data has been observed; the endpoint is an O(1) in-memory read; at most one upstream `/my/rates` read per minute across all viewers when nothing has been observed

**Constraints**: no new dependencies; frozen versions; the pacer's waiting behavior unchanged; the test context stays inert (no token, no Mongo); the report API stays unauthenticated behind the reverse proxy

**Scale/Scope**: one process, ≤5 characters, one shared snapshot, a handful of windows (second / minute / hour, day tolerated)

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle | Gate | Status |
|---|---|---|
| I. The Game Is the Oracle | Every number comes from upstream headers or `/my/rates`; unknown is shown as unknown, never invented | PASS |
| II. Every Bug Is Logged and Pinned | Not a bug fix; the new behavior is pinned by tests at each seam it adds | PASS |
| III. Document the Decision, Then Ship It | Roadmap chapter and `docs/game-api.md`'s rate-limit note updated in the same change | PASS |
| IV. One Pass, One Ladder, Never Mid-Action | Display only: no pass, priority or interrupt is touched | PASS (n/a) |
| V. Simulate Before You Risk | No combat or gear decision changes | PASS (n/a) |
| VI. Bank First, Delegate Second, Never Both | No bank or work-pool interaction | PASS (n/a) |
| VII. Time Is the Currency | Reads go through the existing pacer; the snapshot adds no waits and never loops; the fallback is bounded to one read per minute | PASS |
| VIII. Tests Are Deterministic | Fixed clock, scripted HTTP, no real sleeps; the token-less test context stays inert | PASS |

No violations: the Complexity Tracking section stays empty.

## Project Structure

### Documentation (this feature)

```text
specs/007-rate-limit-header/
├── plan.md                          # this file
├── research.md                      # Phase 0: the design decisions
├── data-model.md                    # Phase 1: snapshot, view and states
├── quickstart.md                    # Phase 1: runnable validation
├── contracts/
│   └── rate-limit-endpoint.md       # Phase 1: the front-end contract
├── checklists/
│   └── requirements.md
└── tasks.md                         # /speckit.tasks (not created here)
```

### Source Code (repository root)

```text
src/main/kotlin/com/tellenn/artifacts/
├── api/
│   ├── RateLimitPacer.kt             # existing: waiting logic; header parsing moves out
│   ├── RateLimitHeaders.kt          # new: one parser for the X-RateLimit-* headers
│   ├── RateLimitTracker.kt          # new: the newest complete snapshot
│   ├── GameApiHttp.kt               # feeds every response's headers to the tracker
│   ├── GameApi.kt                   # passes the tracker down (defaulted for tests)
│   └── GameApiConfiguration.kt      # the tracker bean
└── report/
    ├── ReportController.kt          # GET /report/rate-limit
    ├── ReportService.kt             # delegates to the allowance service
    ├── RateLimitReportService.kt    # new: view, staleness, coalesced fallback read
    └── ReportViews.kt               # RateLimitView / RateLimitWindowView

src/main/resources/application.yaml  # artifacts-client.report.rate-limit.refresh-interval

src/test/kotlin/com/tellenn/artifacts/
├── api/RateLimitHeadersTest.kt
├── api/RateLimitTrackerTest.kt
├── api/RateLimitPacerTest.kt        # kept green: pacer behavior unchanged
├── report/RateLimitReportServiceTest.kt
└── report/ReportControllerTest.kt
```

**Structure Decision**: single project. This repository delivers the backend half (tracker, endpoint, contract); the header UI, the minute poll and the hidden-tab handling are front-end work in `artifacts-front`, which consumes the contract document.

## Complexity Tracking

None — no Constitution Check violations.
