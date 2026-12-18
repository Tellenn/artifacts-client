# Implementation Plan: Artifact-aware gearer

**Branch**: `004-artifact-aware-gearer` | **Date**: 2026-12-18 | **Spec**: [spec.md](./spec.md)

**Note**: Produced by `/speckit.plan`. Backend-only feature: the operator UI lives in the sibling `artifacts-front` repository and needs no change because the gear-plan response shape does not change.

## Summary

Make the gearer treat the three artifact slots as gear. `TaskGearService`'s slot
list is derived from the shared `GearLoadout` seam (minus the rune), so wisdom
passes wear the bank's best wisdom artifacts and the fighter's wisdom/combat sets
include them. The game's rule that a character never wears the same artifact
twice becomes an explicit per-character cap of one (independent of bank stock),
enforced in the gearer and in the read-only gear plan; the advisor already groups
all artifacts into one slot group. Tests pin duplicate stock, worn-counts-as-taken,
level gating, the no-op and the plan's uniqueness, and the docs get a roadmap
chapter plus the gear-plan bug entry.

## Technical Context

**Language/Version**: Kotlin 2.4.21 on JVM 25 (Java toolchain 25)

**Primary Dependencies**: Spring Boot 4.2.0 (`spring-boot-starter-web`, `spring-boot-starter-data-mongodb`), kotlinx-serialization-json, kotlinx-coroutines, Ktor client. Existing internals: `GameApi`, `BankService`, `EquipmentService`, `CatalogCache`, `BattleSimulator`, `BattleEngine`, `GearEffects`, `GearScoring`, `GearLoadout`. No new dependency.

**Storage**: MongoDB read-only (item catalog, `bank_state` cache). No new collection and no write.

**Testing**: `./mvnw test` (kotlin-test/JUnit 5, kotlinx-coroutines-test, Ktor `MockEngine`) with extended cases in `TaskGearServiceTest` and `GearPlanServiceTest`, plus an advisor grouping pin. No live call, no real sleep.

**Target Platform**: JVM service (Linux/Docker deployment, macOS development)

**Project Type**: Single backend service in this repository; the Next.js operator front end is untouched.

**Performance Goals**: No added game call: one bank read, catalog reads, at most one bank trip per pass; the fighter keeps its 30-battle samples per candidate set; a pass with no improvement stays a full no-op.

**Constraints**: An artifact is never equipped twice on one character; deterministic tie-break (score desc, code asc); frozen dependency versions; tab indentation; JSR-305 strict; deterministic tests; docs updated in the same change.

**Scale/Scope**: 16 equipment slots (12 dressed, utilities/bag/rune untouched), 3 artifact slots, one crew, one operator. Change limited to two services, their tests and docs.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle | Gate | Verdict |
|---|---|---|
| I. The Game Is the Oracle | The artifact type, the three slots and the "each must be a different artifact" rule come from the official equipment docs; fixtures keep the real API shape; no game data is invented. | PASS |
| II. Every Bug Is Logged and Pinned | The gear plan's current duplicate artifact assignment is recorded in `docs/bugs.md` and pinned by a regression test; no other bug is known yet. | PASS |
| III. Document the Decision, Then Ship It | A new roadmap chapter records the decisions (artifact slots in the gearer, uniqueness as a cap, plan fix, advisor stays grouped) and `docs/objects.md` notes the artifact rules; alternatives live in `research.md`. | PASS |
| IV. One Pass, One Ladder, Never Mid-Action | The gearer keeps running inside each character's pass with the existing priority ladder; no new interrupt or lock. | PASS |
| V. Simulate Before You Risk | The fighter's artifact sets go through the existing simulator comparison; wisdom is accepted only at the win-rate floor with no worse mean turns; the combat-only path never picks wisdom. | PASS |
| VI. Bank First, Delegate Second, Never Both | Artifacts come from the shared bank; the pass keeps one clamped bank trip and no self-gather. | PASS |
| VII. Time Is the Currency | No new sleep or retry; the bounded simulation is unchanged; the no-op avoids a bank trip. | PASS |
| VIII. Tests Are Deterministic | MockEngine fixtures and fake catalogs; no real sleeps; the tie-break is explicit so results do not depend on map order. | PASS |
| Technology & repository constraints | Kotlin, tab indentation, JSR-305 strict; no `pom.xml` change; no secret added; Mongo stays date-typed. | PASS |
| Development workflow & quality gates | `./mvnw test` stays the gate; the touched slot names are grep-checked across callers, tests and docs. | PASS |
| Deployment surface | No endpoint, request or response shape change; only the values of `best` become legal artifact loadouts. No auth or SSE change. | PASS |

**Post-design re-check (after Phase 1)**: PASS. The design adds no interface,
no persistence and no game mechanic: it extends an existing slot table, applies
one documented uniqueness rule to two assignment surfaces and pins the behavior
with tests. No new violation to justify.

## Project Structure

### Documentation (this feature)

```text
specs/004-artifact-aware-gearer/
├── plan.md              # This file (/speckit.plan command output)
├── spec.md              # The feature specification
├── research.md          # Phase 0 output
├── data-model.md        # Phase 1 output
├── quickstart.md        # Phase 1 output
├── contracts/           # Phase 1 output
│   ├── gearer.md
│   └── gear-plan-api.md
├── checklists/
│   └── requirements.md  # Spec quality checklist (/speckit.specify)
└── tasks.md             # Phase 2 output (/speckit.tasks command - NOT created here)
```

### Source Code (repository root)

```text
src/main/kotlin/com/tellenn/artifacts/
├── services/
│   └── TaskGearService.kt      # slot list from GearLoadout (minus rune), unique-aware assignment
└── simulation/
    ├── GearLoadout.kt         # one shared isUnique(type) rule beside the slot table
    └── GearPlanService.kt     # artifact cap of one per code, worn artifacts count as taken

src/test/kotlin/com/tellenn/artifacts/
├── services/TaskGearServiceTest.kt      # artifacts equipped once, duplicates never, no-op, fighter gate
├── simulation/GearPlanServiceTest.kt    # duplicate stock never names one artifact twice
└── advisor/CandidatePoolTest.kt         # a set never holds two artifacts (grouping pin)

docs/
├── roadmap.md               # new chapter (next free number; #25 is claimed by feature 003)
├── bugs.md                  # gear-plan duplicate artifact assignment (symptom, cause, fix, test)
└── objects.md               # artifact uniqueness note on the Item entry
```

**Structure Decision**: All changes stay in the existing backend concerns:
the gearer in `services/`, the shared slot and uniqueness rule in
`simulation/GearLoadout.kt`, and the read-only plan in
`simulation/GearPlanService.kt`, each with its test beside it. No new package,
no new endpoint and no front-end change: the crew wears artifacts server-side
and the gear-plan response keeps its shape.

## Complexity Tracking

> **Fill ONLY if Constitution Check has violations that must be justified**

| Violation | Why Needed | Simpler Alternative Rejected Because |
|-----------|------------|-------------------------------------|
| (none) | | |
