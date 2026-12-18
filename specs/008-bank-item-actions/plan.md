# Implementation Plan: Bank item destroy and use actions

**Branch**: `n/a` (no branch hook configured; feature directory `specs/008-bank-item-actions`) | **Date**: 2026-12-18 | **Spec**: [spec.md](./spec.md)

## Summary

The report front-end's bank view gains two operator actions per stack: **destroy** and **use**. The bank is account-wide while the game only offers character-level actions (`POST /my/{name}/action/delete` and `/action/use`, both taking a `SimpleItemSchema`), so the backend orchestrates the errand: one crew member walks to the bank, withdraws exactly the requested units (clamped to free bag space), runs the action, and re-banks whatever survives a failure. The two actions become manual orders in the existing lane (`/commands`), reusing its queue, interrupt, idempotency, cancel and report machinery; the front-end only submits intents and renders reports. No unit may be lost or duplicated, and a destroy of Q units is exactly Q - never a different quantity.

## Technical Context

**Language/Version**: Kotlin 2.4.21 on Java 25 (Spring Boot 4.2.0)

**Primary Dependencies**: Spring Boot (web, data MongoDB), Ktor client, kotlinx-serialization, kotlinx-coroutines; the existing Micrometer metrics facade

**Storage**: MongoDB for the bank mirror (`bank_state`) and the API error log; the manual order lane stays in memory (as every manual order does, roadmap #12/#17) - no new collection

**Testing**: JUnit 5 + `kotlin.test`, Spring `MockMvc` for the command routes, scripted `GameApi` doubles, `PassthroughBankState`; `./mvnw test`

**Target Platform**: JVM 25 server; the sibling report front-end (`artifacts-front`) consumes the REST API

**Project Type**: single-module Spring Boot web service

**Performance Goals**: submission is validation + queueing with no game call; each order costs one bank trip, one withdrawal and one delete/use action; report reads stay in memory

**Constraints**: frozen dependency versions; withdrawals always clamped to free bag space; no blind retry loop (the timegate and rate-limit pacer own retries); the bank mirror stays exact by delta or resync; idempotent submits; tab indentation

**Scale/Scope**: a crew of 5 characters, a bank of thousands of stacks, one order per pass, quantities up to the bag's capacity

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle | Gate | Status |
|-----------|------|--------|
| I. The game is the oracle | The upstream schemas are taken from the OpenAPI spec (`SimpleItemSchema` bodies, `DeleteItemSchema`/`UseItemSchema` answers, 476 "not a consumable", 478 "missing items", 486/496/498/499); nothing about the game is assumed | PASS |
| II. Every bug is logged and pinned | Every failure path lands with a `docs/bugs.md` entry and a regression test (shortfall race, refused use, failed re-bank) | PASS |
| III. Document the decision, then ship it | A decision entry lands in the roadmap (#12 follow-up) and `docs/objects.md` is updated in the same change | PASS |
| IV. One pass, one ladder, never mid-action | The order runs as one self-contained manual pass at the Manual priority and ends banked; preemption is untouched | PASS |
| V. Simulate before you risk | No combat decision changes; the existing simulation gates stay where they are | PASS (N/A) |
| VI. Bank first, delegate second, never both | One withdrawal clamped to free bag space, re-banked on failure; no dual supply, no second source | PASS |
| VII. Time is currency | Retries stay header/timegate-driven and bounded; the order adds no sleep, no loop and no duplicate of a completed action | PASS |
| VIII. Tests are deterministic | Scripted doubles and virtual time, no real sleeps | PASS |

No violation requires justification: the Complexity Tracking table stays empty.

## Project Structure

### Documentation (this feature)

```text
specs/008-bank-item-actions/
├── plan.md              # This file
├── research.md          # Phase 0 output
├── data-model.md        # Phase 1 output
├── quickstart.md        # Phase 1 output
├── contracts/           # Phase 1 output
│   ├── bank-item-actions-api.md
│   └── game-api-actions.md
└── tasks.md             # Phase 2 output (/speckit.tasks command)
```

### Source Code (repository root)

```text
src/main/kotlin/com/tellenn/artifacts/
├── api/actions/CharacterActionsApi.kt            # delete() added next to the existing use()
├── api/model/action/CharacterActionData.kt       # DeleteItemActionData (cooldown, item, character)
├── api/model/action/CharacterActionRequests.kt   # ItemActionRequest shared by use and delete
├── command/ManualCommand.kt                     # BANK_USE / BANK_DESTROY orders + validation
├── command/CommandController.kt                 # POST /commands/bank-use and /commands/bank-destroy
├── pilot/ManualTaskService.kt                   # routing the two orders to a runner
└── services/BankItemActionService.kt             # withdraw -> delete/use -> recover, one errand

src/test/kotlin/com/tellenn/artifacts/
├── api/GameApiRealPayloadTest.kt                # the delete action's payload
├── command/ManualCommandTest.kt                 # validation of the two orders
├── command/CommandControllerTest.kt             # the two POST routes
├── pilot/ManualTaskServiceTest.kt               # routing, queueing, idempotency
└── services/BankItemActionServiceTest.kt        # success, refusals, recovery
```

**Structure Decision**: the project is a single Spring Boot module
(`src/main/kotlin`, `src/test/kotlin`) under package `com.tellenn.artifacts`.
The change follows the existing layering: the game call stays in
`api/actions`, the bank sequence in `services`, the order routing in `pilot`,
the REST surface in `command` - the same split as the merchant and GE errands.

## Complexity Tracking

> No constitution violation: nothing to justify.
