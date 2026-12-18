# Tasks: Compact, mobile-first navigation

**Input**: Design documents from `specs/002-compact-mobile-nav/`

**Prerequisites**: plan.md, spec.md, research.md, data-model.md, contracts/, quickstart.md

**Tests**: Included because the project constitution requires every new behaviour to ship with a test at the seam it adds. The Playwright harness is new to `artifacts-front`.

**Organization**: Tasks are grouped by user story so each story stays independently implementable and testable.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependency on an incomplete task)
- **[Story]**: Which user story this task belongs to (US1–US4)
- Every task names an exact file path

## Path Conventions

The implementing code lives in the sibling front-end repository. All source paths below
are relative to `../artifacts-front/`; specification artifacts stay in
`specs/002-compact-mobile-nav/` in this repository.

- Web app: `src/app/`, `src/components/`, `src/lib/`
- Tests: `e2e/`
- Config: `playwright.config.ts`, `package.json`

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Tooling and version-specific knowledge before any story work

- [x] T001 Read the bundled Next.js 16 docs for App Router routing, `redirect`, `searchParams` and client navigation in `../artifacts-front/node_modules/next/dist/docs/`, then record any deviation from the plan in `specs/002-compact-mobile-nav/research.md`.
- [x] T002 Add Playwright and `@axe-core/playwright` devDependencies plus a `test:e2e` script in `../artifacts-front/package.json`, and create `../artifacts-front/playwright.config.ts` with 320×568, 390×844 and 1280×800 projects and a webServer entry.
- [x] T003 Create deterministic backend fixtures and viewport helpers for the E2E suite in `../artifacts-front/e2e/support/fixtures.ts`.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Shared model, proxy and shell work that every story needs

**⚠️ CRITICAL**: No user story work can begin until this phase is complete

- [x] T004 [P] Create the navigation model and full destination list in `../artifacts-front/src/lib/navigation.ts`, implementing `data-model.md` `NavDestination.id`, `NavDestination.label`, `NavDestination.icon`, `NavDestination.href`, `NavDestination.placements`, `NavDestination.matchPrefixes` and `NavDestination.children` (five desktop entries, four phone tabs, four Outils children, Historique as a page action).
- [x] T005 [P] Create the lazy history proxy at `../artifacts-front/src/app/api/report/history/route.ts` (GET → `${API_BASE}/report/history?limit=200`, `no-store`, 502 on upstream failure), returning the `data-model.md` `ActivityEntry.character`, `ActivityEntry.description`, `ActivityEntry.type`, `ActivityEntry.createdAt` and `ActivityEntry.receivedAt` payload unchanged.
- [x] T006 [P] Add mobile shell spacing and safe-area handling for the bottom bar in `../artifacts-front/src/app/layout.tsx` and `../artifacts-front/src/app/globals.css` (`env(safe-area-inset-bottom)`, no horizontal overflow at 320px).

**Checkpoint**: Foundation ready — user stories can now proceed.

---

## Phase 3: User Story 1 - A short menu that fits a phone (Priority: P1) 🎯 MVP

**Goal**: Five desktop entries and four phone tabs plus a "Plus" sheet, with no horizontal scrolling and 44px targets.

**Independent Test**: At 390px the bottom bar shows five controls and no sideways scroll; "Plus" lists the remaining destinations; desktop shows five entries and Outils reveals four children.

### Tests for User Story 1

- [x] T007 [P] [US1] Write the Playwright navigation suite in `../artifacts-front/e2e/navigation.spec.ts`: control counts at 320/390/1280, no horizontal overflow, "Plus" sheet open/close, Outils disclosure, active state on `/characters/*`, and axe checks on the phone and desktop navigation.

### Implementation for User Story 1

- [x] T008 [US1] Rewrite `../artifacts-front/src/components/NavBar.tsx` to consume `src/lib/navigation.ts`, render five desktop entries and four phone tabs plus "Plus", and derive the active entry from `NavDestination.matchPrefixes`.
- [x] T009 [P] [US1] Create the accessible Outils disclosure in `../artifacts-front/src/components/ToolsMenu.tsx` (`aria-expanded`, `aria-controls`, close on selection/Escape/outside click/route change).
- [x] T010 [P] [US1] Create the phone overflow sheet in `../artifacts-front/src/components/OverflowSheet.tsx`, implementing `data-model.md` `OverflowSheetState.open` and `OverflowSheetState.returnFocus` (close on selection, Escape, backdrop, route change or resize to desktop).
- [x] T011 [US1] Integrate `ToolsMenu` and `OverflowSheet` into `../artifacts-front/src/components/NavBar.tsx` and enforce 44×44px targets and safe-area padding in `../artifacts-front/src/app/globals.css`.

**Checkpoint**: User Story 1 works independently and is the first shippable slice.

---

## Phase 4: User Story 2 - Tasks live inside Personnages (Priority: P1)

**Goal**: The tasks view is stacked below the crew overview with an anchor and shortcut; the old address redirects.

**Independent Test**: `/` shows crew first and tasks below; the shortcut reaches the section in one interaction; `/tasks` redirects to `/?section=taches`; Personnages stays active.

### Tests for User Story 2

- [x] T012 [P] [US2] Write the Playwright tasks suite in `../artifacts-front/e2e/tasks.spec.ts`: section order, shortcut, `?section=taches` scroll/focus, `/tasks` redirect and Personnages active state.

### Implementation for User Story 2

- [x] T013 [US2] Extract the tasks body from `../artifacts-front/src/app/tasks/page.tsx` into `../artifacts-front/src/components/TasksSection.tsx`, implementing `data-model.md` `TasksSection.anchorId`, `TasksSection.canonicalAddress`, `TasksSection.shortcutHref` and `TasksSection.position` with a focusable heading.
- [x] T014 [US2] Render `TasksSection` below the crew grid in `../artifacts-front/src/app/page.tsx` and add the in-page "Tâches" shortcut to the page header.
- [x] T015 [P] [US2] Create the client helper `../artifacts-front/src/components/TasksAnchor.tsx` that scrolls to and focuses the tasks heading when `?section=taches` is present.
- [x] T016 [US2] Replace `../artifacts-front/src/app/tasks/page.tsx` with a server-component redirect to `/?section=taches`.

**Checkpoint**: User Stories 1 and 2 together deliver the full menu consolidation.

---

## Phase 5: User Story 3 - One exchange page with a switch (Priority: P2)

**Goal**: Grand Exchange and Marchand share `/exchange`, switch without reload, preserve state, and keep legacy addresses alive.

**Independent Test**: `/exchange` shows Grand Exchange; switching updates `?tab=`, preserves a typed filter, fires no network request; `/merchant` and `/grand-exchange` redirect to the matching tab.

### Tests for User Story 3

- [x] T017 [P] [US3] Write the Playwright exchange suite in `../artifacts-front/e2e/exchange.spec.ts`: default tab, switch URL sync, filter preservation, no network request on switch, legacy redirects, unknown tab fallback, and axe checks.

### Implementation for User Story 3

- [x] T018 [US3] Create `../artifacts-front/src/components/ExchangeWorkspace.tsx` with the tablist contract, both panels mounted and URL sync via `pushState`/`popstate`, implementing `data-model.md` `ExchangeView.id`, `ExchangeView.label`, `ExchangeView.tabParam`, `ExchangeView.mounted` and `ExchangeView.panelState`.
- [x] T019 [US3] Create `../artifacts-front/src/app/exchange/page.tsx` fetching both data sets in parallel with per-source error isolation and passing them to `ExchangeWorkspace`.
- [x] T020 [P] [US3] Replace `../artifacts-front/src/app/grand-exchange/page.tsx` with a redirect to `/exchange?tab=ge`.
- [x] T021 [P] [US3] Replace `../artifacts-front/src/app/merchant/page.tsx` with a redirect to `/exchange?tab=merchant`.

**Checkpoint**: All exchange capabilities live behind one destination.

---

## Phase 6: User Story 4 - History in a modal (Priority: P2)

**Goal**: Historique opens a modal on Personnages, fetches lazily, handles all states, and supports the legacy address.

**Independent Test**: No history request before opening; the modal opens, closes by button/Escape/backdrop and returns focus; `/history` redirects and opens it; the phone sheet is full-screen.

### Tests for User Story 4

- [x] T022 [P] [US4] Write the Playwright history suite in `../artifacts-front/e2e/history.spec.ts`: no prefetch, open/close focus return, Escape and backdrop, direct `/history`, phone full-screen layout, empty and error states, and axe checks.

### Implementation for User Story 4

- [x] T023 [US4] Create `../artifacts-front/src/components/HistoryDialog.tsx` as a native dialog with lazy fetch, visit cache, loading/empty/error/retry states and focus return, implementing `data-model.md` `HistoryDialogState.status`, `HistoryDialogState.entries`, `HistoryDialogState.error` and `HistoryDialogState.trigger`.
- [x] T024 [US4] Add the Historique button to `../artifacts-front/src/app/page.tsx`, open the dialog for `?history=1` on load, and remove the parameter with `replaceState` on close.
- [x] T025 [P] [US4] Replace `../artifacts-front/src/app/history/page.tsx` with a redirect to `/?history=1`.

**Checkpoint**: All four stories are independently functional and the menu is fully consolidated.

---

## Phase 7: Polish & Cross-Cutting Concerns

**Purpose**: Gates, budgets and final validation across stories

- [x] T026 Run `npm run lint` in `../artifacts-front` and fix all findings.
- [x] T027 Run `npm run build` in `../artifacts-front` and fix type or build errors.
- [x] T028 Run the full `npm run test:e2e` suite in `../artifacts-front` and fix failures across all stories.
- [x] T029 [P] Measure the performance budgets (history open <1s, close <300ms, exchange switch with zero network requests) and record the evidence in `specs/002-compact-mobile-nav/quickstart.md`.
- [x] T030 [P] Run `./mvnw test` in `artifacts-client` to confirm the backend is untouched and green.
- [x] T031 Execute the manual quickstart at 320×568, 390×844 and 1280×800 (keyboard, reduced motion, safe areas, pinch-zoom) and record deviations.
- [x] T032 [P] Update `../artifacts-front/docs/` if navigation is documented there, and refresh `specs/002-compact-mobile-nav/quickstart.md` with any changed commands.

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: No dependencies.
- **Foundational (Phase 2)**: Depends on Setup; blocks every user story.
- **User Stories (Phases 3–6)**: Depend on Foundational. They can run in parallel except where they share files.
- **Polish (Phase 7)**: Depends on all selected stories.

### User Story Dependencies

- **US1 (P1)**: Independent after Foundational.
- **US2 (P1)**: Independent after Foundational, but both US2 and US4 edit `src/app/page.tsx`; sequence US2 before US4 (or coordinate the edits).
- **US3 (P2)**: Independent; touches only exchange files and two legacy pages.
- **US4 (P2)**: Independent after Foundational; depends on `T005` (history proxy) and on US2 for the Personnages page layout.

### Within Each User Story

- The Playwright test is written before the implementation and must fail first.
- Components before page integration.
- Legacy redirects can be done once the canonical page exists.

### Parallel Opportunities

- Foundational: T004, T005 and T006 touch different files.
- US1: T009 and T010 are independent components; T007 is a separate test file.
- US2: T015 is independent of T013/T014.
- US3: T020 and T021 are separate legacy pages.
- US4: T025 is independent of the dialog implementation.
- Polish: T029, T030 and T032 are independent.

---

## Parallel Example: User Story 1

```bash
# Launch the independent US1 pieces together:
Task: "T009 Create ToolsMenu.tsx"
Task: "T010 Create OverflowSheet.tsx"
Task: "T007 Write e2e/navigation.spec.ts"
```

---

## Implementation Strategy

### MVP First (User Stories 1 + 2)

US1 alone would remove Tasks from the menu before US2 relocates it, so the smallest
usable increment is US1 + US2:

1. Complete Setup and Foundational.
2. Deliver US1 (compact nav) and US2 (Tasks inside Personnages).
3. Validate the phone menu and the tasks anchor, then ship.
4. Add US3 (exchange) and US4 (history modal) incrementally.

### Incremental Delivery

1. Setup + Foundational → foundation ready.
2. US1 + US2 → usable compact menu → deploy.
3. US3 → unified trading page → deploy.
4. US4 → history modal → deploy.
5. Polish gates → final validation.

### Parallel Team Strategy

With several developers, US1/US2/US3/US4 can run in parallel after Foundational,
provided US2 and US4 coordinate their shared edits to `src/app/page.tsx`.

---

## Notes

- [P] tasks touch different files and can run concurrently.
- Tests are mandatory here because of the constitution's test gate; keep them deterministic (fixed viewports, fixtures, no sleeps).
- Commit after each task or logical group.
- Stop at every checkpoint to validate the story independently.
- Implementation happens in `../artifacts-front`; `artifacts-client` only gains documentation.
