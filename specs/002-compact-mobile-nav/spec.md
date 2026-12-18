# Feature Specification: Compact, mobile-first navigation

**Feature Branch**: `n/a` (no branch hook configured; feature directory `specs/002-compact-mobile-nav`)

**Created**: 2026-12-18

**Status**: Draft

**Input**: User description: "I want to update the front end to : Have less items. in the menu : The Tasks should be in the Personnages menu, the History a button that show a modal, the Grand exchange and mechant fused in a page where you can switch between one another. This should also be mobile friendly as 50% of the use of this website is mobile."

## Clarifications

### Session 2026-12-18

- Q: Which four destinations should be the fixed tabs in the phone bottom bar, with everything else in the "Plus" sheet? → A: Personnages, Carte, Banque, Échanges.
- Q: How should the Tasks view appear once it is inside Personnages? → A: Tasks section stacked below the crew cards on the same page.
- Q: Beyond the three requested consolidations, how aggressively should the desktop menu shrink? → A: Group Ops, Ordres, Simulation and Réglages under one "Outils" entry (five entries total).
- Q: When someone opens one of the old addresses (tasks, history, Grand Exchange, merchant), what should happen? → A: Redirect to the new canonical address.
- Q: Where should the Historique button live? → A: Inside the Personnages page only.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - A short menu that fits a phone (Priority: P1)

The crew operator opens the site on a phone. The bottom navigation no longer scrolls sideways: it shows a handful of primary destinations plus a "Plus" control, and every other destination is one tap away in a sheet. On desktop the header shows a shorter list than today.

**Why this priority**: Half of the usage is mobile, and the current eleven-entry bar is horizontally scrollable on a phone. Without this, every other improvement is harder to reach.

**Independent Test**: Load the site at a 390px-wide viewport, count the visible navigation controls, confirm there is no horizontal scrolling, open "Plus", reach a destination, and confirm the sheet closes.

**Acceptance Scenarios**:

1. **Given** a phone-width viewport, **When** the site loads, **Then** the navigation shows at most five controls (at most four destinations plus "Plus") and does not scroll horizontally.
2. **Given** the "Plus" sheet is open, **When** I choose a destination, **Then** I land on that view and the sheet closes.
3. **Given** a desktop-width viewport, **When** the site loads, **Then** at most five primary destinations are shown.
4. **Given** any page, **When** I want to reach any destination that exists today, **Then** it takes at most two interactions.

---

### User Story 2 - Tasks live inside Personnages (Priority: P1)

From the Personnages page I see the crew overview and, below it, the tasks view (work queue plus each character's current game task) on the same page. The Personnages entry stays highlighted while I am in Tasks, and a bookmark to the tasks address still lands me at the tasks section.

**Why this priority**: It removes a top-level entry and puts task information next to the characters it describes, which is the core of the requested reduction.

**Independent Test**: Open the tasks address, confirm the tasks section is on the Personnages page below the crew cards and that Personnages is active, then confirm the same content is reachable by scrolling from the default page.

**Acceptance Scenarios**:

1. **Given** the Personnages page, **When** it loads, **Then** the crew overview appears first and the tasks view is stacked below it.
2. **Given** a bookmark to the tasks address, **When** I open it, **Then** the Personnages page is shown at the tasks section with the Personnages navigation entry active.
3. **Given** the tasks section is below the fold on a phone, **When** I follow the in-page Tasks shortcut, **Then** I reach the section in one interaction.
4. **Given** the navigation, **Then** Tasks is not a top-level destination.

---

### User Story 3 - One exchange page with a switch (Priority: P2)

Grand Exchange and Marchand share a single "Échanges" destination. A switch at the top toggles between them; each view keeps its existing tools (browsing, price history, order submission, merchant buy and sell). The address reflects the selected view so it can be shared or bookmarked.

**Why this priority**: It removes one more entry and makes the two trading surfaces feel like one place, but it can ship independently of the navigation work.

**Independent Test**: Open Échanges (Grand Exchange by default), switch to Marchand, reload the address, and confirm the merchant view is restored; open the old merchant address and confirm it lands on the merchant view.

**Acceptance Scenarios**:

1. **Given** I open Échanges, **Then** the Grand Exchange view is shown by default with the switch visible.
2. **Given** the exchange switch, **When** I choose Marchand, **Then** the merchant view appears without a full page reload and the address reflects the choice.
3. **Given** the old merchant address, **When** I open it, **Then** Échanges opens on the Marchand view.
4. **Given** the old Grand Exchange address, **When** I open it, **Then** Échanges opens on the Grand Exchange view.
5. **Given** an address with an unknown exchange view, **Then** Grand Exchange is shown without an error.
6. **Given** either view, **When** I submit an order or a merchant buy/sell, **Then** it behaves as it does today.

---

### User Story 4 - History in a modal (Priority: P2)

A "Historique" button on the Personnages page opens the recent crew activity in a modal. On a phone the modal is a full-screen sheet. Closing it returns me exactly where I was on the page.

**Why this priority**: It removes the last unrequested top-level entry and makes activity consultable without leaving the crew view.

**Independent Test**: From the Personnages page, open Historique, close it with Escape, confirm focus returns to the button and the page is unchanged; repeat on a phone-width viewport and confirm the sheet fills the screen.

**Acceptance Scenarios**:

1. **Given** the Personnages page, **When** I press Historique, **Then** a modal opens with the activity history while the page behind stays in place.
2. **Given** the modal, **When** I close it with the close control, Escape, or the backdrop on a pointer device, **Then** it closes and focus returns to the trigger.
3. **Given** a phone-width viewport, **When** I open the modal, **Then** it is full-screen, respects safe-area insets, and scrolls its own content.
4. **Given** the history is empty or the backend is unreachable, **When** I open the modal, **Then** an explicit empty or error message is shown and the rest of the app remains usable.
5. **Given** I open the old history address, **Then** the modal opens over the default page and dismissing it leaves me on that page.
6. **Given** a first page load with the modal closed, **Then** history content has not delayed the initial render.

---

### Edge Cases

- Direct loads of the legacy addresses (tasks, history, Grand Exchange, merchant) must resolve to the new structure, never a dead page.
- The tasks address with a long crew list above it: the page lands at the tasks section, and scrolling back up stays natural.
- Character detail addresses keep Personnages active.
- Phone widths from 320px to 430px, landscape orientation, and devices with a notch or home indicator.
- "Plus" sheet open while the route changes or the device rotates: the sheet closes.
- Modal open while realtime activity keeps arriving, or with a very long history list: the list scrolls inside the modal and the page behind is locked.
- Exchange switch with an active filter or search: switching away and back preserves the state while the page stays open; a fresh load starts clean.
- Slow network: the modal and the exchange switch show a loading state instead of an empty screen.
- Keyboard-only and screen-reader use of the modal, the switch, and the overflow sheet.
- Users who prefer reduced motion: opening and switching do not animate.
- Pinch-zoom stays enabled; the layout must not block it.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Navigation MUST expose no more than five primary destinations at desktop width (Personnages, Carte, Banque, Échanges, Outils).
- **FR-002**: At phone width the navigation MUST expose no more than five controls: at most four destinations plus one "Plus" overflow control.
- **FR-003**: Tasks MUST NOT be a primary navigation destination.
- **FR-004**: Tasks MUST be presented on the Personnages page below the crew overview, and the tasks address MUST open that page at the tasks section.
- **FR-005**: The Personnages navigation entry MUST be active while the tasks section is in view.
- **FR-006**: The Personnages page MUST display the crew overview first and the tasks view below it, on the same page.
- **FR-007**: History MUST NOT be a primary navigation destination.
- **FR-008**: A Historique control MUST be available on the Personnages page at every viewport size.
- **FR-009**: Activating Historique MUST open the activity history in a modal without navigating away from the current view.
- **FR-010**: The modal MUST be dismissible by its close control and Escape, and by the backdrop on pointer devices; focus MUST return to the trigger.
- **FR-011**: At phone width the modal MUST present as a full-screen sheet that respects safe-area insets and scrolls its own content.
- **FR-012**: Opening the modal MUST NOT delay the initial render of the page behind it.
- **FR-013**: The modal MUST show explicit loading, empty and error states.
- **FR-014**: The legacy history address MUST redirect to the canonical address that opens the modal over the default page; dismissing it MUST leave the user there.
- **FR-015**: Grand Exchange and Marchand MUST share one primary destination ("Échanges").
- **FR-016**: The Échanges page MUST provide a switch between the Grand Exchange view and the Marchand view.
- **FR-017**: The selected exchange view MUST be reflected in the address, and opening an address MUST restore the matching view.
- **FR-018**: The legacy Grand Exchange and Marchand addresses MUST redirect to Échanges on the matching view.
- **FR-019**: An unrecognized exchange view in the address MUST fall back to Grand Exchange without an error.
- **FR-020**: Both exchange views MUST keep their existing capabilities (browsing, price history, order submission, merchant buy and sell).
- **FR-021**: At widths from 320px upward, neither the page nor the navigation MUST require horizontal scrolling.
- **FR-022**: Every interactive control in the navigation, modal and exchange switch MUST have a touch target of at least 44×44 CSS pixels.
- **FR-023**: The bottom navigation and the full-screen modal MUST respect device safe-area insets.
- **FR-024**: The active navigation state MUST cover nested addresses (for example, a character detail under Personnages).
- **FR-025**: Every destination that exists today MUST remain reachable in at most two interactions from any page.
- **FR-026**: The "Plus" control MUST open a sheet listing every destination not shown as a primary tab (with the Outils group), and MUST close on selection, Escape, or backdrop.
- **FR-027**: The exchange switch, the Outils entry and the modal MUST be keyboard operable and MUST expose their role, name and state to assistive technology.
- **FR-028**: Transitions for the switch, modal and sheet MUST respect the reduced-motion preference.
- **FR-029**: While the Échanges page stays open, each view's in-page state (filters, search) MUST be preserved across switches; a fresh load MUST start clean.
- **FR-030**: No existing report, command or manual-order capability MAY be lost in the reorganisation.
- **FR-031**: The Outils entry MUST reveal Ops, Ordres, Simulation and Réglages, each reachable in one further interaction, both on desktop and in the phone overflow sheet.
- **FR-032**: The Personnages page MUST provide an in-page shortcut to the tasks section.

### Key Entities

- **Navigation destination**: a labeled, icon-bearing target with its address, placement (primary tab, overflow sheet, page action) and the address prefixes that keep it active.
- **Activity history entry**: an existing record of crew activity (character, description, type, timestamp) shown in the history modal.
- **Exchange view**: one of the two trading surfaces (Grand Exchange or Marchand), with its address parameter and its in-page state.
- **Modal/sheet state**: open or closed, the view it was opened from, and the trigger element used to return focus.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Primary navigation entries drop from eleven to five on desktop, and the phone bar never shows more than five controls.
- **SC-002**: At 320, 360, 390 and 430px widths, no page or navigation horizontal scrolling occurs and all content stays readable.
- **SC-003**: 100% of existing destinations are reachable in at most two interactions from any page.
- **SC-004**: The tasks section is reachable from the Personnages page in one interaction, with Personnages highlighted, in 100% of attempts.
- **SC-005**: Switching exchange views completes in under one second and updates the address in the same interaction.
- **SC-006**: The history modal becomes usable in under one second on a typical connection, closes in under 300ms, and returns focus to the trigger in 100% of closes.
- **SC-007**: Every legacy address resolves to the correct view; zero dead links.
- **SC-008**: Automated accessibility checks report no critical or serious violations on Personnages, Échanges, the history modal and the phone navigation.
- **SC-009**: A representative mobile session (open history, switch to Marchand, open Tasks) completes at 390×844 without zooming or horizontal scrolling.
- **SC-010**: No regression in existing capabilities: manual order submission, merchant buy/sell, and history display all remain usable.

## Assumptions

- The work targets the report front-end (the sibling `artifacts-front` project); this spec lives in `artifacts-client` because that is where the specification workflow is set up. Backend endpoints and payloads are unchanged.
- The existing French interface labels are kept ("Personnages", "Carte", "Banque", "Échanges", "Tâches", "Historique", "Marchand", "Réglages").
- Of the eleven current entries, the requested consolidations are: Tasks into Personnages, History into a modal opened from the Personnages page, Grand Exchange + Marchand into Échanges, and Ops, Ordres, Simulation and Réglages grouped under Outils. The Outils group keeps each tool one interaction away and appears as a group in the phone overflow sheet.
- The four phone primary tabs are Personnages, Carte, Banque and Échanges (confirmed during clarification); the overflow sheet holds Ops, Ordres, Simulation and Réglages. The order can change later without changing the guarantees.
- Desktop means roughly 768px and wider; phone means 320px to 430px, portrait first.
- Grand Exchange is the default exchange view.
- The history modal shows the same activity data already available today; it adds no new data source.
- Legacy addresses redirect to the canonical addresses of the new structure.
- Users are the crew operator(s); no new authentication or permissions are introduced.
- If an even smaller menu is wanted later, further grouping (for example Outils and Échanges under one entry) can be layered on without changing this spec's user-facing guarantees.
