# UI Contract: Compact, mobile-first navigation

**Feature**: `002-compact-mobile-nav` | **Date**: 2026-12-18

Applies to every viewport. Phone means 320–430px; desktop means 768px and wider.

## 1. Navigation

### Desktop header

- Shows at most five entries: Personnages, Carte, Banque, Échanges, Outils.
- Outils is a button with `aria-expanded` and `aria-controls`; its panel lists Ops, Ordres, Simulation and Réglages.
- The panel closes on selection, Escape, outside click, or route change.
- The active entry has `aria-current="page"` and a visible selected style.
- A Historique action is present on the Personnages page only.

### Phone bottom bar

- At most five controls: four links (Personnages, Carte, Banque, Échanges) and a "Plus" button.
- No horizontal scrolling at any width; labels stay readable.
- Each control is at least 44×44 CSS pixels.
- Bottom padding includes `env(safe-area-inset-bottom)`.
- "Plus" opens a sheet titled with all remaining destinations, grouped under Outils; the sheet closes on selection, Escape, backdrop, route change, or resize to desktop.
- Focus returns to "Plus" when the sheet closes.

### Active state

- Nested addresses keep their parent active (`/characters/*` → Personnages; any `/exchange` tab → Échanges; every Outils child → Outils).
- Exactly one primary entry is active at a time.

## 2. Personnages page

- Crew overview renders first.
- Tasks section follows, with `id="taches"` and a heading that can receive programmatic focus (`tabIndex="-1"`).
- A "Tâches" shortcut in the page header links to `#taches` (one interaction).
- `?section=taches` scrolls the section into view and focuses its heading on load.
- The Historique button sits in the page header; it is visible at every viewport.
- Tasks content is the existing work-queue and per-character game-task content, unchanged in meaning.

## 3. Historique dialog

- Uses the native `<dialog>` element opened with `showModal()`.
- Accessible name comes from its visible title; a close button carries an explicit label.
- Closes on close button, Escape, and backdrop activation on pointer devices.
- Focus returns to the Historique trigger in every close path.
- Phone: full-screen sheet, safe-area padding top and bottom, body scrolls inside, page behind is inert.
- States, in French:
  - Loading: explicit progress message.
  - Empty: explicit "no activity" message.
  - Error: explicit error message plus a retry action.
- No history request is made before the first open; results are cached for the visit.
- Background updates never steal focus or reorder content under the user's finger.

## 4. Échanges switch

- Two tabs: "Grand Exchange" and "Marchand".
- Semantics: `role="tablist"` with `role="tab"` controls, `aria-selected`, and `aria-controls`; panels use `role="tabpanel"` and `aria-labelledby`.
- Keyboard: Left/Right arrows move between tabs, Home/End jump to first/last, Enter/Space activate.
- Exactly one tab is in the tab order; inactive panel is hidden from assistive technology.
- Switching updates the address (`?tab=`) without a server navigation, and keeps the hidden panel mounted with its filters and search intact.
- On a fresh load the selected tab comes from the address; unknown values fall back to Grand Exchange.
- Each panel keeps its existing actions and error states.

## 5. Responsive and motion rules

- No horizontal page or navigation scroll at 320, 360, 390 and 430px.
- Wide tables and code blocks scroll inside their own container (`overflow-x-auto`) rather than moving the page.
- Touch targets ≥44×44px for navigation, tabs, dialog controls and sheet items.
- Content remains readable without zoom; pinch-zoom is never blocked.
- Under `prefers-reduced-motion: reduce`, no dialog, sheet or tab transition animates.
- Layout supports landscape and devices with a notch or home indicator.

## 6. Failure and loading copy

Every asynchronous area shows one of: loading, empty, error with retry. Messages are in French, concise, and never replace the whole page with a blank screen. A failing exchange source leaves the other panel usable.
