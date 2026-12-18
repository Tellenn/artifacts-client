# Feature Specification: Merchant item tooltip

**Feature Branch**: `n/a` (no branch hook configured; feature directory `specs/006-merchant-item-tooltip`)

**Created**: 2026-12-18

**Status**: Draft

**Input**: User description: "Je souhaites avoir un tooltip qui me montre l'objet dans les marchands histoire de savoir a quoi correspond l'objet (niveau descriptions stats etc ...)"

## Clarifications

### Session 2026-12-18

- Q: Sur téléphone, comment la fiche d'objet doit-elle s'afficher quand on tape une annonce de marchand ? → A: Feuille en bas de l'écran (panneau pleine largeur, contenu défilable, fermeture par tap extérieur ou bouton).
- Q: Sur ordinateur, comment doit-on pouvoir garder la fiche ouverte pour la lire ? → A: Survol uniquement (pas d'épinglage au clic).
- Q: Pour un objet fabricable, quelles informations de fabrication la fiche doit-elle montrer ? → A: Résumé compact repliable (métier, niveau requis, matériaux).
- Q: Quand la fiche d'objet doit-elle s'afficher en feuille en bas de l'écran plutôt qu'en popover ? → A: Feuille si la largeur est < 768 px ou si l'ouverture vient d'un toucher ; popover sinon.
- Q: Au clavier, qu'est-ce qui doit ouvrir la fiche d'objet ? → A: L'ouverture au focus (Tab sur le déclencheur ouvre la fiche).

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Know what a merchant item is before trading (Priority: P1)

I browse the Marchand view and see listings that only show an item code, a merchant, a currency and prices. When I hover a listing with a mouse, an item card opens next to the listing with what the item is: its name, level, type, description and stats. On a phone, tapping the listing opens the same card as a bottom sheet. It closes when I move away, press Escape, tap outside, or tap the listing again.

**Why this priority**: This is the whole request. Without it, the merchant page forces me to guess what a code means before I spend currency on it.

**Independent Test**: Open the Marchand view with at least one listing, hover a listing and confirm the card shows that item's details, then move away and confirm it closes; repeat with a tap at a phone-width viewport and confirm the card appears as a bottom sheet.

**Acceptance Scenarios**:

1. **Given** at least one merchant listing, **When** I hover its item code with a pointer, **Then** an item card for that exact item opens and no other listing's card is shown.
2. **Given** a phone-width viewport or a touch device, **When** I tap a listing, **Then** the item card opens as a bottom sheet; **When** I tap outside it, use its close control or tap the same listing again, **Then** it closes.
3. **Given** an open item card, **When** I press Escape, **Then** it closes and focus returns to the listing that opened it.
4. **Given** an open item card, **When** I move the pointer from the listing into the card, **Then** the card stays open; **When** I hover another listing, **Then** it switches to that item instead of stacking a second card.
5. **Given** any listing, **When** I open its card and then use its buy or sell control, **Then** the trade behaves exactly as before: opening or closing the card never submits anything.

---

### User Story 2 - The card tells the whole story, honestly (Priority: P2)

The item card shows everything I need to judge a purchase: name and code, level, type and subtype, the description, the effects (with their values), the conditions or requirements and, when the item is craftable, a compact craft summary (skill, required level and materials) that I can expand. When an item has no effect or no requirement, the card says so explicitly. When the item is unknown or the catalog cannot be reached, the card says the details are unavailable instead of showing a blank or made-up entry.

**Why this priority**: A card that silently omits stats, or invents them, is worse than no card: I would make a purchase decision on incomplete information.

**Independent Test**: Open cards for a material (no effects), a piece of gear (effects and level requirement) and an unknown code, and confirm each shows the honest content described above.

**Acceptance Scenarios**:

1. **Given** a known item, **When** its card opens, **Then** it shows the name, code, level, type and subtype, description, effects with values and conditions.
2. **Given** an item with no effects, **Then** the card explicitly states there are none instead of leaving the section empty.
3. **Given** an item with no conditions, **Then** the card explicitly states none are required.
4. **Given** a craftable item, **Then** the card shows a compact craft summary (skill, required level, materials) that can be expanded on demand.
5. **Given** a listing whose code is missing from the catalog, **Then** the card shows an explicit "details unavailable" state with the code.
6. **Given** the catalog cannot be loaded, **Then** cards show the unavailable state and the listings (and their trade controls) keep working.
7. **Given** the same item listed by two different merchants, **Then** both listings show the same card content.

---

### User Story 3 - Usable with keyboard and assistive technology (Priority: P3)

I navigate the merchant page without a mouse. Each listing can receive focus, and focusing it opens the card; Escape closes it. A screen reader announces the card and what it describes, and I can reach all of its content.

**Why this priority**: The feature must not be pointer-only, but it is less critical than the card existing and being correct.

**Independent Test**: Navigate the merchant page using only Tab and Escape, open a card on every listing, read its content, and close it; run the page through an accessibility checker.

**Acceptance Scenarios**:

1. **Given** a listing, **When** it receives keyboard focus, **Then** the card opens and is announced as related to that listing.
2. **Given** an open card, **When** I press Escape, **Then** it closes and focus stays on the listing.
3. **Given** an open card, **Then** its content is reachable (readable, scrollable) without a pointer.
4. **Given** a user who asks for reduced motion, **Then** the card opens and closes without animation.

---

### Edge Cases

- A listing sits near the viewport edge: the card stays fully visible (repositioned or clamped) and never causes horizontal scrolling.
- An item has a very long description or many effects/conditions: the card content is scrollable and every line stays reachable.
- The catalog request is slow: the card opens immediately with a loading indication, then fills in or falls back to the unavailable state.
- The catalog request fails for one code: only that card shows the unavailable state; the page and other cards keep working.
- Rapid pointer movement across many listings: only one card exists at a time and it always matches the latest listing.
- The pointer leaves the listing to reach the card (to expand the craft summary): the card stays open while the pointer is over either the listing or the card, and closes only once it leaves both.
- A card opened by keyboard focus while the pointer leaves the listing: it stays open until Escape, blur or an outside click; the pointer-leave close rule applies to a hover-opened card.
- The bottom sheet is open on a phone: the page behind it is not scrolled or traded by accident, and closing it returns exactly where the user was.
- The page changes (pagination, filter, view switch) while a card is open: the card closes.
- A merchant buys an item instead of selling it: the card is identical (the item is the item), only the price lines differ.
- A touch device fires both a hover-like and a tap event: the card must not flicker or toggle twice.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Every merchant listing MUST expose an item card trigger on its item code, for both pointer (hover) and touch (tap) input.
- **FR-002**: The item card MUST show the item's name and code, level, type, subtype and description.
- **FR-003**: The item card MUST show every effect of the item with its value, and every condition/requirement, labelled so their meaning is clear.
- **FR-004**: The card MUST state explicitly when an item has no effects or no conditions, rather than showing an empty section.
- **FR-005**: The card MUST close on pointer leave (leaving both the listing and the card), Escape, an outside tap/click, or a second tap on its trigger, and only one card may be open at a time; on pointer devices it MUST NOT be pinned open by a click.
- **FR-006**: Opening or closing the card MUST NOT submit, cancel or alter any trade; the listing's buy and sell controls MUST keep their current behaviour.
- **FR-007**: Card content MUST come from the shared item catalog served by the backend; the interface MUST never invent, estimate or derive stats on its own.
- **FR-008**: When a code is unknown or the catalog is unreachable, the card MUST show an explicit unavailable state containing the code, and the rest of the page MUST keep working.
- **FR-009**: The card MUST be keyboard-operable (it opens when the trigger receives focus, closes on Escape, and focus returns to the trigger) and announced to assistive technologies in relation to its listing.
- **FR-010**: The card MUST open as a bottom sheet (full-width panel, scrollable content, explicit close control, no horizontal overflow, touch targets large enough to dismiss it) when the viewport is narrower than 768px or when it is opened by touch, and as an anchored popover kept within the viewport otherwise.
- **FR-011**: The same item code MUST render the same card content wherever it appears (merchant, currency, page or buy/sell side).
- **FR-012**: The card MUST open without a perceptible delay when the catalog is already loaded, and MUST NOT block the initial rendering of the merchant page while the catalog loads.
- **FR-013**: For a craftable item, the card MUST show a compact craft summary (skill, required level and materials) in an expandable secondary section; for a non-craftable item that section MUST be absent.

### Key Entities *(include if feature involves data)*

- **Merchant listing**: one NPC offer for an item: item code, merchant, currency, buy price and sell price. It is the trigger of the card.
- **Item catalog entry**: the game's description of an item: code, name, level, type, subtype, description, effects (with values), conditions, craft information, tradeable and recyclable flags. It is the only source of card content.
- **Item card**: the presented subset of a catalog entry (identity, level, type, description, effects, conditions, expandable craft summary) plus its states: loaded, no effects/conditions, unavailable/unknown. It is a bottom sheet when the viewport is narrower than 768px or when opened by touch, an anchored popover otherwise.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: For 10 consecutive merchant listings, the operator can state the item's level and main effect within 5 seconds of opening its card.
- **SC-002**: 100% of listings whose code exists in the catalog show a populated card, and 0% of cards display a value that is not in the catalog.
- **SC-003**: With the catalog loaded, a card appears in under 300 ms after hover or tap.
- **SC-004**: 0 trades are submitted, cancelled or modified by opening, reading or dismissing a card.
- **SC-005**: The merchant page and its cards remain usable at 320px width with no horizontal scrolling, and every card line is reachable.
- **SC-006**: A keyboard-only user can open, read and close a card for every listing on the page.

## Assumptions

- The merchant surface is the Marchand view of Échanges (the manual merchant flow of roadmap #11), fed by the backend's merchant listings.
- The backend already serves the shared item catalog, so this feature is expected to be front-end-only in the sibling `artifacts-front` application; if planning finds a missing field, that gap is scoped there rather than invented in the interface.
- The interface keeps French labels, matching the rest of the report front-end; the game's own item terms (effects, conditions) are displayed as the backend reports them.
- The report front-end is a single-operator internal dashboard: no authentication or permission change is involved.
- Item icons are out of scope unless the catalog already provides an image reference; the card identifies the item by its name and code.
- Craft details are limited to a compact, expandable summary (skill, required level, materials); the full recursive recipe tree is out of scope.
- One card is open at a time; there is no pinning or comparison mode in this version (desktop is hover-only with the popover, while the bottom sheet covers phone widths and touch).
