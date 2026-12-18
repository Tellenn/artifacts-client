# Implementation Plan: Compact, mobile-first navigation

**Branch**: `002-compact-mobile-nav` | **Date**: 2026-12-18 | **Spec**: [spec.md](./spec.md)

**Note**: Produced by `/speckit.plan`. The implementing code lives in the sibling `artifacts-front` repository (Next.js); this repository hosts the specification artifacts and its backend is not modified.

## Summary

Consolidate the report front-end navigation from eleven entries to five desktop entries
(Personnages with stacked Tasks, Carte, Banque, Échanges fusing Grand Exchange and Marchand,
Outils grouping Ops/Ordres/Simulation/Réglages) and four phone tabs plus an overflow sheet.
Move History into a modal opened from Personnages, keep every legacy address alive through
redirects, and make the whole surface usable from 320px with 44px touch targets, safe-area
handling, keyboard access and no horizontal scrolling.

## Technical Context

**Language/Version**: TypeScript 5 (strict), React 19.2.4, Next.js 16.2.7 (App Router)

**Primary Dependencies**: Next.js 16.2.7, React 19.2.4, Tailwind CSS 4, the existing backend client `src/lib/api.ts`; new dev-only Playwright and `@axe-core/playwright`

**Storage**: N/A — no client persistence; data comes from the Spring report API (`API_BASE`) and URL query state

**Testing**: Playwright end-to-end tests (new to `artifacts-front`) for navigation, redirects, dialog and exchange flows at phone and desktop viewports, plus `@axe-core/playwright` for accessibility; ESLint and `next build` as static gates. The backend gate `./mvnw test` stays green because no backend code changes.

**Target Platform**: Web — mobile browsers at 320–430px and desktop browsers, served behind the existing reverse proxy (no auth change)

**Project Type**: Web application (front-end only, Next.js App Router in `../artifacts-front`)

**Performance Goals**: History modal interactive in under 1s and closes in under 300ms; exchange switch in under 1s with no network round-trip; history fetching never blocks the initial page render

**Constraints**: No backend or API change; French interface labels preserved; `node_modules/next/dist/docs/` must be consulted before coding (Next 16 breaking changes per the front-end AGENTS.md); no horizontal scroll at 320px; 44×44px touch targets; safe-area insets; reduced-motion support; keyboard and assistive-technology support

**Scale/Scope**: Single-operator internal dashboard; eleven navigation entries plus the character detail route consolidated into five desktop entries and four phone tabs + overflow; one user role; no new data model

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle / constraint | How this plan complies | Status |
|---|---|---|
| I. The Game Is the Oracle | Navigation and display-only changes; no game data is computed or invented, views keep rendering backend-reported data | PASS (not applicable) |
| II. Every Bug Is Logged and Pinned | Any bug found during implementation gets a `docs/bugs.md` entry and a regression test | PASS |
| III. Document the Decision, Then Ship It | Spec, plan, research and contracts record decisions; docs are updated in the same change as behaviour | PASS |
| IV. One Pass, One Ladder | Character loops and the priority ladder are untouched | PASS (not applicable) |
| V. Simulate Before You Risk | No combat or simulator change | PASS (not applicable) |
| VI. Bank First, Delegate Second | No inventory, bank or work-pool logic touched | PASS (not applicable) |
| VII. Time Is the Currency | No retries, timegates or pacing added; redirects and UI only | PASS (not applicable) |
| VIII. Tests Are Deterministic | New Playwright tests use fixed viewports, deterministic backend fixtures and auto-waiting; no real sleeps | PASS |
| Technology & repository constraints | The frozen `artifacts-client` stack is untouched: no `pom.xml` or backend dependency change. New devDependencies live only in `artifacts-front`. No secret is added. | PASS |
| Development workflow & quality gates | `./mvnw test` remains valid; front-end gates are `npm run lint`, `npm run build` and Playwright | PASS |
| Deployment surface | No auth, proxy or endpoint change; the reverse proxy keeps serving the same front-end | PASS |

**Post-design re-check (after Phase 1)**: PASS — the design adds only client-side view state and redirects, computes no game data, changes no backend artifact, and keeps its tests deterministic. No violations to justify in Complexity Tracking.

## Project Structure

### Documentation (this feature)

```text
specs/002-compact-mobile-nav/
├── plan.md              # This file (/speckit.plan command output)
├── research.md          # Phase 0 output (/speckit.plan command)
├── data-model.md        # Phase 1 output (/speckit.plan command)
├── quickstart.md        # Phase 1 output (/speckit.plan command)
├── contracts/           # Phase 1 output (/speckit.plan command)
│   ├── routes.md
│   └── ui-contracts.md
└── tasks.md             # Phase 2 output (/speckit.tasks command - NOT created by /speckit.plan)
```

### Source Code (repository root)

The implementation target is the sibling front-end repository; no source file in
`artifacts-client` changes. Paths are relative to `../artifacts-front/`; file names are
indicative until tasks are written.

```text
../artifacts-front/
├── src/
│   ├── app/
│   │   ├── layout.tsx                  # shell, NavBar, mobile bottom padding
│   │   ├── page.tsx                    # Personnages: crew + stacked Tasks + Historique button
│   │   ├── api/report/history/route.ts # lazy history proxy for the modal
│   │   ├── exchange/page.tsx           # unified Grand Exchange / Marchand workspace
│   │   ├── tasks/page.tsx              # legacy redirect -> /?section=taches
│   │   ├── history/page.tsx            # legacy redirect -> /?history=1
│   │   ├── grand-exchange/page.tsx     # legacy redirect -> /exchange?tab=ge
│   │   ├── merchant/page.tsx           # legacy redirect -> /exchange?tab=merchant
│   │   └── characters/[name]/page.tsx  # unchanged, stays under Personnages
│   ├── components/
│   │   ├── NavBar.tsx                  # desktop entries + phone tabs + Plus
│   │   ├── ToolsMenu.tsx               # Outils disclosure (desktop)
│   │   ├── OverflowSheet.tsx           # Plus sheet (phone)
│   │   ├── ExchangeWorkspace.tsx       # switch + both mounted panels
│   │   ├── HistoryDialog.tsx           # native dialog, lazy fetch, focus return
│   │   └── TasksSection.tsx            # extracted tasks body with anchor
│   └── lib/
│       └── navigation.ts              # single source of truth for destinations
├── e2e/
│   ├── navigation.spec.ts
│   ├── exchange.spec.ts
│   └── history.spec.ts
└── playwright.config.ts
```

**Structure Decision**: This is a front-end-only change in the sibling Next.js App Router
project `../artifacts-front`. The `artifacts-client` repository keeps its existing
Spring/Kotlin layout untouched and only gains the documentation artifacts under
`specs/002-compact-mobile-nav/`.

## Complexity Tracking

No constitution violations: nothing to justify.
