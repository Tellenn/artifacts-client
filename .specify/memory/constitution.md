# artifacts-client Constitution

<!-- Project constitution for the Artifacts MMO crew bot. Ratified from AGENTS.md and the
     completed roadmap chapters (docs/roadmap.md #1-#23), which stand as done tickets:
     their decisions are precedent, not proposals. -->

## Core Principles

### I. The Game Is the Oracle (NON-NEGOTIABLE)

Upstream truth comes first: the official docs, the OpenAPI spec and the live API beat
any local assumption. When the `/effects` catalog or an item description leaves a
detail open (trigger timing, rounding, effect scope), call `POST /simulation/fight`
and pin the observed numbers in a unit test instead of guessing. Every interpretation
the catalog alone forced MUST be documented where it lives and marked unverified.
Game data is never invented, and a live API disagreement with a fixture is resolved
by fixing the fixture.

### II. Every Bug Is Logged and Pinned

A bug fix MUST land with (a) an entry in `docs/bugs.md` (symptom, root cause, fix)
and (b) a unit or integration test that would have caught it. No fix without the
test. Fixtures mirror the real payload shape, including the ugly parts (every
inventory slot listed, empty ones with a blank code). A fix without a reproducible
test is not done.

### III. Document the Decision, Then Ship It

Every feature is a roadmap chapter in `docs/roadmap.md` with a status
(`planned → detailed → in progress → done`), its decisions with rationale, and its
open questions. Decisions are written at the time they are made, with the
alternative that was rejected and why. Docs describing behaviour are updated in the
same change as the behaviour (`docs/objects.md`, `docs/game-api.md`,
`docs/feature-comparison.md`, `docs/bugs.md`). A completed chapter is precedent:
reopening a settled decision requires a new decision entry, never a silent reversal.
We detail one chapter at a time.

### IV. One Pass, One Ladder, Never Mid-Action

Each character loop runs ONE self-contained pass at a time (fresh data in, ends
emptied at the bank), isolated per character: a crash or stop never touches the
others. Every pass obeys one explicit priority ladder, highest first:
Manual → Raid → World event → Group-up → Endgame → Job default. Preemption is
action-granular through the shared interrupt seam: the running action always
completes, the pass unwinds at the next safe point, and locked shared work is
released (banked progress kept). No feature may invent its own priority or
interrupt mechanism.

### V. Simulate Before You Risk (NON-NEGOTIABLE)

Combat is always gated by the local simulator before any character moves or fights:
≥90% wins over 30 battles for tasks, grinds and group-ups; 100% survival for raids.
Wisdom gear is only worn when it still clears the gate and does not increase mean
turns to win. The gate result is stated, not assumed: an unwinnable draw is skipped
with a reason instead of dying. The battle simulator is also the arbiter of gear
choices, and its upstream-oracle tests are part of the contract.

### VI. Bank First, Delegate Second, Never Both

The bank is the crew's shared cupboard and the game server is the persistence layer:
no local loop intent survives a restart (only the bank cache does). Materials are
resolved bank-first; a shortfall is delegated through the shared work pool before a
character self-gathers, and the crafter MUST NOT self-gather what it delegated (no
dual supply). Work chunks are free (no recipient), claimed by capability, role as a
priority and never a restriction, reconciled every pass, and observable (lock,
banked progress). Withdrawals are always clamped to free bag space.

### VII. Time Is the Currency

Planning compares options in seconds (movement, cooldowns, acquisition time), never
in raw distance or counts. Pacing respects the per-character timegate and the
process-wide header-driven rate-limit pacer, aligned to the server clock. Retries
are bounded: a 499/429 waits the seconds the server asks for, never a blind long
sleep, and the job loop's 10-minute retry is the last resort. Retry policies never
duplicate a completed action.

### VIII. Tests Are Deterministic

`./mvnw test` is the gate. Time-dependent tests drive the clock explicitly (virtual
time); they never race real sleeps against the HTTP dispatcher or concurrent
fetches. The test context stays inert: no token, no MongoDB, no game calls unless
the test doubles them. Every new behaviour ships with a test at the seam it adds.

## Technology & Repository Constraints

- **Stack (frozen):** Spring Boot 4.2.0, Kotlin 2.4.21, Java 25, Spring Data MongoDB,
  Ktor client, kotlinx-serialization. Direct dependencies carry explicit `<version>`
  tags in `pom.xml` (Kotlin ones via `kotlin.version`); the Spring Boot parent BOM
  pins transitives. Bumping anything is a deliberate pom edit, never silent drift.
- **Code:** Kotlin with tab indentation. Strict JSR-305 nullability
  (`-Xjsr305=strict`) is enforced. Lombok is wired in but plain Kotlin is preferred
  where either works. MongoDB repositories live under the `com.tellenn.artifacts`
  package so repository scanning finds them.
- **Secrets:** `ARTIFACTS_API_TOKEN` (and any credential) comes from the
  environment. It is never hardcoded, printed or committed; the token-less test
  context stays inert.
- **Mongo dates:** date fields are BSON Dates. Filter with `ISODate(...)`, never a
  string.

## Development Workflow & Quality Gates

- Run `./mvnw test` before committing. A change that touches a shared name is
  grep-checked across every caller, test and doc (renames are repo-wide).
- Before any fix, re-read the recurring bug classes in `AGENTS.md` (bag/bank space
  via `isOccupied`, bag-full mid-gather, withdrawal clamping, retries and timegates,
  Mongo dates, time-dependent tests).
- Spec, plan and tasks artifacts produced by the SDD workflow MUST be consistent
  with this constitution; a plan that violates a principle states the exception and
  why in its Complexity Tracking section.
- The deployment surface stays simple: report endpoints sit behind the reverse proxy
  (no app-level auth), SSE carries snapshots rather than deltas, commands are typed
  REST and fire-and-forget with idempotent submits.
- `AGENTS.md` is the runtime guidance for agents and tools; this file is the
  project's principles. When they disagree, this constitution wins and `AGENTS.md`
  is corrected.

## Governance

This constitution supersedes other practices for this repository. Amendments
require a documented decision (a roadmap entry or an explicit amendment note here)
and an update to this file's version line; removal or redefinition of a
NON-NEGOTIABLE principle needs explicit user approval. Every spec, plan, review and
PR MUST verify compliance; unjustified complexity is rejected. Versioning is
semantic: MAJOR for a principle removed or redefined, MINOR for a new principle or
section, PATCH for wording and clarifications.

**Version**: 1.0.0 | **Ratified**: 2026-12-18 | **Last Amended**: 2026-12-18
