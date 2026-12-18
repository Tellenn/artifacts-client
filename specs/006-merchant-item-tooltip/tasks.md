# Tasks: Merchant item tooltip

**Input**: Design documents from `specs/006-merchant-item-tooltip/`

**Prerequisites**: plan.md (required), spec.md (required for user stories), research.md, data-model.md, contracts/, quickstart.md

**Tests**: Included by project convention (Constitution VIII: every new behaviour ships with a test at the seam it adds; Playwright is the front-end gate).

**Organization**: Tasks are grouped by user story to enable independent implementation and testing of each story.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[Story]**: Which user story this task belongs to (e.g., US1, US2, US3)
- Include exact file paths in descriptions

## Path Conventions

- Specification artifacts: `specs/006-merchant-item-tooltip/` in this repository.
- Implementation: the sibling front-end repository `../artifacts-front/` (Next.js App Router). No backend source in `artifacts-client` changes.

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Confirm the framework's current conventions before writing code

- [X] T001 Read the bundled Next.js 16 docs for route handlers, client components and native dialogs in `../artifacts-front/node_modules/next/dist/docs/`, then record any deviation from `specs/006-merchant-item-tooltip/research.md` in that file.

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Shared plumbing every story needs

**⚠️ CRITICAL**: No user story work can begin until this phase is complete

- [X] T002 [P] Extend the mock backend in `../artifacts-front/e2e/support/mock-backend.mjs`: add a gear merchant listing (`copper_helmet`) served by a catalog entry with effects, conditions and a craft recipe, map the existing `iron_ore` listing to a no-effects material entry, add a listing (`mystery_relic`) absent from the catalog, and add a `catalog: "error"` control mode alongside the existing history modes.
- [X] T003 [P] Add the card view-model types in `../artifacts-front/src/types/merchant.ts`: `ItemDetailStatus`, `ItemDetailState` and `CardPresentation`, implementing `data-model.md` `ItemDetailState.status`, `ItemDetailState.entry`, `ItemDetailState.code`, `CardPresentation.mode`, `CardPresentation.openedBy`, `CardPresentation.open`, `CardPresentation.item`, `CardPresentation.craftExpanded` and `CardPresentation.trigger`.
- [X] T004 Create the same-origin catalog relay in `../artifacts-front/src/app/api/report/items/route.ts` per `specs/006-merchant-item-tooltip/contracts/items-relay.md`: parse and de-duplicate `codes`, forward to the backend `/report/items`, 502 with the contract message on upstream failure, `dynamic = "force-dynamic"`.
- [X] T005 Create `../artifacts-front/src/hooks/use-item-catalog.ts` implementing the `data-model.md` `ItemDetailState` transitions (`loading → ready | unavailable`) with de-duplicated requests, a module-level per-visit cache and a post-mount prefetch so the merchant page never waits for the catalog (FR-012).

**Checkpoint**: The relay, the catalog hook and the fixtures are ready; stories can start.

---

## Phase 3: User Story 1 - Know what a merchant item is before trading (Priority: P1) 🎯 MVP

**Goal**: Hovering a listing opens the item card on desktop and tapping it opens the bottom sheet on a phone (or any touch device); it closes on leave, Escape, outside tap or a second tap, and never trades.

**Independent Test**: Open the Marchand view with at least one listing, hover a listing and confirm the card shows that item's details, then move away and confirm it closes; repeat with a tap at a phone-width viewport and confirm the card appears as a bottom sheet.

### Tests for User Story 1

- [X] T006 [P] [US1] Write the first Playwright suite in `../artifacts-front/e2e/merchant-tooltip.spec.ts`: hover opens the matching card, switching listings replaces it, moving into the card keeps it open, leaving both closes it (no pinning on click), a phone-viewport tap opens the sheet and the close button/backdrop/second tap close it, and no `/commands/merchant-*` request is issued.

### Implementation for User Story 1

- [X] T007 [US1] Create `../artifacts-front/src/components/ItemDetailCard.tsx` rendering the card header and description from `data-model.md` `ItemCatalogEntry.name`, `ItemCatalogEntry.code`, `ItemCatalogEntry.level`, `ItemCatalogEntry.type`, `ItemCatalogEntry.subtype` and `ItemCatalogEntry.description`, with the `ItemDetailState.status` loading body.
- [X] T008 [P] [US1] Create `../artifacts-front/src/components/ItemDetailPopover.tsx` per `contracts/ui-contract.md` §5: fixed-position card from the trigger rect, flip above when needed, clamp to the viewport, reposition on scroll/resize, opens on hover and on `:focus-visible`, `role="dialog"` labelled by the item title.
- [X] T009 [P] [US1] Create `../artifacts-front/src/components/ItemDetailSheet.tsx` per `contracts/ui-contract.md` §5: native `<dialog>` opened with `showModal()`, bottom-anchored, scrollable, safe-area padding, close button and backdrop tap.
- [X] T010 [US1] Wire the trigger buttons into both tables of `../artifacts-front/src/components/MerchantCatalog.tsx` (Achat and Vente), keyed by `data-model.md` `MerchantListing.code`, computing `data-model.md` `CardPresentation.mode` (sheet when the viewport is under 768px or the open comes from touch, popover otherwise), recording `data-model.md` `CardPresentation.openedBy` so a hover-opened card closes on pointer leave while a focus-opened one stays, enforcing a single `data-model.md` `CardPresentation.open` for the current `data-model.md` `CardPresentation.item`, and leaving the quantity inputs and Acheter/Vendre buttons untouched (FR-006).

**Checkpoint**: US1 is functional and testable on its own: the card opens, shows the item, and never trades.

---

## Phase 4: User Story 2 - The card tells the whole story, honestly (Priority: P2)

**Goal**: The card shows effects with values, conditions, explicit empty states, an expandable craft summary, and honest unavailable states for unknown codes or a failed catalog.

**Independent Test**: Open cards for a material (no effects), a piece of gear (effects and level requirement) and an unknown code, and confirm each shows the honest content described in the spec.

### Tests for User Story 2

- [X] T011 [P] [US2] Extend `../artifacts-front/e2e/merchant-tooltip.spec.ts`: effects with exact values, conditions, explicit `Aucun effet`/`Aucune condition`, craft summary expansion, unknown code unavailable state, and catalog-failure mode with the listings still usable.

### Implementation for User Story 2

- [X] T012 [US2] Extend `../artifacts-front/src/components/ItemDetailCard.tsx` with the effects and conditions sections from `data-model.md` `ItemCatalogEntry.effects` and `ItemCatalogEntry.conditions`, applying the validation rules (`description ?? code` plus the exact value, operator symbol only when known, explicit empty lines, no translation or derived stat).
- [X] T013 [US2] Add the expandable craft section to `../artifacts-front/src/components/ItemDetailCard.tsx` from `data-model.md` `ItemCatalogEntry.craft` and `CardPresentation.craftExpanded`: `<details>` summary `Fabrication`, skill, required level and `code × quantity` materials; absent when `craft` is `null`.
- [X] T014 [US2] Render the `unavailable` body in `../artifacts-front/src/components/ItemDetailCard.tsx` from `data-model.md` `ItemDetailState.status`, `ItemDetailState.entry` and `ItemDetailState.code` (code plus `Détails indisponibles`), and keep the failure cached per the `ItemDetailState` transitions in `../artifacts-front/src/hooks/use-item-catalog.ts`.

**Checkpoint**: US1 and US2 together deliver the complete, honest card; US2 can be tested independently of US3.

---

## Phase 5: User Story 3 - Usable with keyboard and assistive technology (Priority: P3)

**Goal**: Every listing is reachable by keyboard, focusing it opens the card, Escape closes it with focus management, it is announced correctly, and it works at 320px with reduced motion.

**Independent Test**: Navigate the merchant page using only Tab and Escape, open a card on every listing, read its content, close it; run the page through an accessibility checker.

### Tests for User Story 3

- [X] T015 [P] [US3] Extend `../artifacts-front/e2e/merchant-tooltip.spec.ts`: Tab reaches every trigger and opens its card, Escape closes and returns focus, the focus-opened card survives pointer leave, the sheet contains focus, axe scans with the popover and the sheet open, no horizontal scroll at 320px, and reduced-motion emulation.

### Implementation for User Story 3

- [X] T016 [US3] Implement the ARIA and focus behaviour in `../artifacts-front/src/components/MerchantCatalog.tsx`, `../artifacts-front/src/components/ItemDetailPopover.tsx` and `../artifacts-front/src/components/ItemDetailSheet.tsx`: trigger named `Détails de {name} ({code})` with `aria-expanded`, `aria-controls` and `aria-describedby` while open, Escape returns focus to `data-model.md` `CardPresentation.trigger`, sheet focus containment.
- [X] T017 [US3] Apply the responsive and motion rules from `contracts/ui-contract.md` §5: 44×44px touch targets, 320px layout with no horizontal overflow, `prefers-reduced-motion` transitions disabled, in `../artifacts-front/src/components/ItemDetailPopover.tsx`, `../artifacts-front/src/components/ItemDetailSheet.tsx` and `../artifacts-front/src/app/globals.css`.

**Checkpoint**: All stories are independently functional; the whole feature is accessible.

---

## Phase 6: Polish & Cross-Cutting Concerns

**Purpose**: Gates, documentation and end-to-end validation

- [X] T018 Run `npm run lint` in `../artifacts-front` and fix all findings.
- [X] T019 Run `npm run build` in `../artifacts-front` and fix type or build errors.
- [X] T020 Run the full `npx playwright test` suite in `../artifacts-front` and fix failures across all stories.
- [X] T021 Run `./mvnw test` in `artifacts-client` to confirm the backend is untouched and green.
- [X] T022 Execute the manual quickstart at 320×568, 390×844 and 1280×800 (hover, tap, keyboard, reduced motion, safe areas), measure the card-open latency for SC-003, and record both in `specs/006-merchant-item-tooltip/quickstart.md`.
- [X] T023 [P] Update `../artifacts-front/docs/roadmap.md` with the feature entry and its decisions, and refresh `specs/006-merchant-item-tooltip/quickstart.md` if any command changed.

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: No dependencies.
- **Foundational (Phase 2)**: Depends on Setup; blocks all user stories.
- **User Stories (Phases 3–5)**: US1 depends on Foundational; US2 and US3 depend on US1's card shell and can run in parallel with each other.
- **Polish (Phase 6)**: Depends on every story being complete.

### User Story Dependencies

- **US1 (P1)**: MVP, no story dependency.
- **US2 (P2)**: Extends the `ItemDetailCard` created by US1.
- **US3 (P3)**: Hardens the trigger, popover and sheet from US1; independent of US2's content work.

### Within Each User Story

- Tests first (they define the seam), then the content component, then the presentations, then the wiring.
- A story is complete when its Playwright tests pass and no trade command was issued.

### Parallel Opportunities

- T002 and T003 touch different files.
- T008 and T009 are two separate presentation components.
- US2 (T011–T014) and US3 (T015–T017) can run in parallel once US1 is done, except where both edit `MerchantCatalog.tsx`/`ItemDetailCard.tsx` (sequence those edits).
- T023 runs alongside any remaining manual validation.

## Parallel Example: User Story 1

```bash
# After the foundational phase, launch the two presentations together:
Task: "Create ItemDetailPopover.tsx per contracts/ui-contract.md §5"
Task: "Create ItemDetailSheet.tsx per contracts/ui-contract.md §5"
```

## Implementation Strategy

### MVP First (User Story 1 Only)

1. Complete Phase 1 and Phase 2.
2. Complete US1 (T006–T010): the card opens on hover/focus/tap, shows the item identity, never trades.
3. Stop and validate US1 with `npx playwright test e2e/merchant-tooltip.spec.ts`.

### Incremental Delivery

1. Foundational → relay + hook + fixtures.
2. US1 → the card exists and behaves (MVP).
3. US2 → the card is complete and honest.
4. US3 → the card is accessible everywhere.
5. Polish → lint, build, full suite, `./mvnw test`, manual quickstart, docs.

## Notes

- No dependency is added; no backend file changes.
- Every task cites its file path; constrained fields cite `data-model.md` `Entity.field`.
- Cards must never trade: the existing quantity inputs and Acheter/Vendre buttons are untouched.
- Game terms are rendered exactly as the catalog reports them.
