# Implementation Plan: Merchant item tooltip

**Branch**: `006-merchant-item-tooltip` (no branch hook configured; feature directory `specs/006-merchant-item-tooltip`) | **Date**: 2026-12-18 | **Spec**: [spec.md](./spec.md)

**Note**: Produced by `/speckit.plan`. The implementing code lives in the sibling `artifacts-front` repository (Next.js); this repository hosts the specification artifacts and its backend is not modified.

## Summary

Show an item detail card on every merchant listing: a hover popover on pointer devices and a bottom sheet on phones (viewport under 768px) or whenever the card is opened by touch. Focusing a trigger from the keyboard opens the card too. The card shows the item's name, code, level, type/subtype, description, effects with values, conditions and an expandable compact craft summary, always sourced from the shared item catalog (never invented). It handles explicit empty states (no effects, no conditions), unknown codes and an unreachable catalog, never triggers a trade, and stays keyboard- and screen-reader-accessible. The merchant page renders immediately: catalog details load lazily on the client through a same-origin report relay.

## Technical Context

**Language/Version**: TypeScript 5 (strict), React 19.2.4, Next.js 16.2.7 (App Router), Tailwind CSS 4

**Primary Dependencies**: The existing `artifacts-front` app only (`src/lib/api.ts`, `src/types/bank.ts` catalog types); no new package

**Storage**: N/A — the catalog comes from the backend's shared Mongo cache; an in-memory client cache avoids refetching during a visit

**Testing**: Playwright end-to-end tests (existing project, `e2e/`) with `@axe-core/playwright` for accessibility; ESLint and `next build` as static gates; `./mvnw test` in this repository stays green because no backend code changes

**Target Platform**: Web — mobile browsers at 320–430px and desktop browsers, served behind the existing reverse proxy

**Project Type**: Web application (front-end only, Next.js App Router in `../artifacts-front`)

**Performance Goals**: Card visible in under 300 ms once the catalog is loaded (measured and recorded in quickstart); zero catalog work blocking the merchant page's first render; one prefetched catalog request per page visit, then a per-code in-memory cache

**Constraints**: French interface labels; no invented or translated game data; sheet when the viewport is under 768px or the card is opened by touch, popover otherwise; keyboard focus opens the card; 44×44px touch targets; safe-area insets on the bottom sheet; reduced-motion support; no backend or API change; no horizontal scroll at 320px

**Scale/Scope**: Single-operator internal dashboard; one merchant view (buy and sell tabs), tens of listings per page; one user role; no new data model on the backend

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle / constraint | How this plan complies | Status |
|---|---|---|
| I. The Game Is the Oracle | Card fields are rendered exactly as the shared catalog reports them; effects/conditions fall back to their raw code instead of a guessed translation; unknown data is shown as unavailable | PASS |
| II. Every Bug Is Logged and Pinned | Any bug found during implementation gets a `docs/bugs.md` entry and a Playwright regression test | PASS |
| III. Document the Decision, Then Ship It | Research, data model and UI contract record the decisions; `../artifacts-front/docs/roadmap.md` gets the feature entry and the artifacts docs are updated with the behaviour | PASS |
| IV. One Pass, One Ladder | Character loops and the priority ladder are untouched | PASS (not applicable) |
| V. Simulate Before You Risk | No combat or simulator change | PASS (not applicable) |
| VI. Bank First, Delegate Second | No inventory, bank or work-pool logic touched | PASS (not applicable) |
| VII. Time Is the Currency | No retries, timegates or pacing added; lazy catalog load has no retry loop | PASS (not applicable) |
| VIII. Tests Are Deterministic | Playwright tests use fixed viewports, the deterministic mock backend and auto-waiting locators; no real sleeps | PASS |
| Technology & repository constraints | The frozen `artifacts-client` stack is untouched: no `pom.xml` or backend dependency change; no new front-end dependency either. No secret is added | PASS |
| Development workflow & quality gates | `./mvnw test` remains valid; front-end gates are `npm run lint`, `npm run build` and `npx playwright test` | PASS |
| Deployment surface | No auth, proxy or endpoint change; the same front-end is served behind the reverse proxy | PASS |

**Post-design re-check (after Phase 1)**: PASS — the design adds one same-origin report relay plus client-side view state, computes no game data, changes no backend artifact, and keeps its tests deterministic. No violations to justify in Complexity Tracking.

## Project Structure

### Documentation (this feature)

```text
specs/006-merchant-item-tooltip/
├── plan.md              # This file (/speckit.plan command output)
├── spec.md              # The clarified specification
├── research.md          # Phase 0 output
├── data-model.md        # Phase 1 output
├── quickstart.md        # Phase 1 output
├── contracts/           # Phase 1 output
│   ├── items-relay.md   # The same-origin catalog relay
│   └── ui-contract.md   # Popover/sheet behaviour, states and ARIA
├── checklists/
│   └── requirements.md  # The spec quality checklist
└── tasks.md             # Phase 2 output (/speckit.tasks command - NOT created by /speckit.plan)
```

### Source Code (repository root)

The implementation target is the sibling front-end repository; no source file in
`artifacts-client` changes. Paths are relative to `../artifacts-front/`.

```text
../artifacts-front/
├── src/
│   ├── app/
│   │   └── api/report/items/route.ts      # NEW same-origin relay: GET /report/items?codes=a,b
│   ├── components/
│   │   ├── MerchantCatalog.tsx           # triggers wired on the item cells (buy + sell tabs)
│   │   ├── ItemDetailCard.tsx            # NEW shared card content (identity, stats, craft…)
│   │   ├── ItemDetailPopover.tsx         # NEW hover popover (fixed, in the trigger wrapper)
│   │   └── ItemDetailSheet.tsx           # NEW bottom sheet (dialog, phones)
│   ├── hooks/
│   │   └── use-item-catalog.ts           # NEW lazy fetch + in-memory cache of card entries
│   └── types/
│       └── merchant.ts                  # card view-model types (catalog entry + states)
├── e2e/
│   ├── merchant-tooltip.spec.ts          # NEW: hover, sheet, keyboard, states, axe, no trade
│   └── support/mock-backend.mjs          # item catalog fixtures + a catalog-failure control
└── docs/roadmap.md                      # front-end feature entry and decisions
```

**Structure Decision**: Front-end-only feature in the single Next.js App Router project `../artifacts-front` (single-project web layout). The backend of `artifacts-client` keeps serving the existing catalog and merchant listings; the only new server surface is a thin same-origin relay for client-side lazy loading.

## Complexity Tracking

> **Fill ONLY if Constitution Check has violations that must be justified**

No violations: the feature reuses existing report endpoints, adds no dependency, and touches neither the backend stack nor the character engine.
