# Quickstart Validation: Compact, mobile-first navigation

**Feature**: `002-compact-mobile-nav` | **Date**: 2026-12-18

Validation guide for the front-end change. It assumes the sibling repository
`../artifacts-front` and a running `artifacts-client` backend. It contains no
implementation code; the route and UI contracts are the reference:
[routes.md](./contracts/routes.md), [ui-contracts.md](./contracts/ui-contracts.md),
[data-model.md](./data-model.md).

## Prerequisites

- Node.js and npm available.
- Backend `artifacts-client` reachable at `API_BASE` (default `http://localhost:8880`), with a running crew so character, merchant and history data exist.
- Ports 3000 (front) and 8880 (backend) free.
- A Chromium browser for Playwright (`npx playwright install chromium`).

## Setup

```bash
cd ../artifacts-front
npm install
npm run dev            # http://localhost:3000
```

Some panels tolerate a missing backend (they show an error state); history and merchant checks need it.

## Static gates

```bash
cd ../artifacts-front
npm run lint
npm run build
```

Both must exit 0. `./mvnw test` in `artifacts-client` must also stay green, since this feature must not touch the backend.

## Automated end-to-end validation

Once the Playwright harness is part of the change:

```bash
cd ../artifacts-front
npx playwright install chromium
npm run test:e2e
```

Expected: navigation, exchange and history suites pass at 320×568, 390×844 and 1280×800, including the axe checks.

## Manual scenarios

### 1. Phone navigation (390×844 and 320×568)

1. Open `/`.
2. Count the bottom-bar controls: four links plus "Plus" (five).
3. Confirm the page and bar do not scroll sideways (no horizontal scrollbar).
4. Tap "Plus": the sheet lists Ops, Ordres, Simulation and Réglages under Outils.
5. Choose Réglages: the sheet closes and `/settings` loads.
6. Confirm every control is comfortably tappable (≥44px) and the bar clears the home indicator.

Expected: SC-001, SC-002, SC-003.

### 2. Desktop navigation (1280×800)

1. Open `/`.
2. Confirm exactly five entries: Personnages, Carte, Banque, Échanges, Outils.
3. Open Outils: four children are listed; Escape and outside click close it.
4. Confirm only one entry is highlighted, including on `/characters/<name>`.

Expected: FR-001, FR-024, FR-031.

### 3. Tasks inside Personnages

1. Open `/`.
2. Confirm the crew cards come first and the tasks section follows.
3. Use the "Tâches" shortcut: the section scrolls into view in one interaction.
4. Open `/tasks` directly: the address redirects to `/?section=taches`, the page lands on the section, and Personnages is highlighted.

Expected: FR-004–006, FR-032, SC-004.

### 4. Échanges

1. Open `/exchange`: Grand Exchange is shown, with the switch visible.
2. Switch to Marchand: the panel changes instantly, the address shows `?tab=merchant`, and no network request fires for the switch.
3. Type a filter in Marchand, switch to Grand Exchange and back: the filter is preserved.
4. Open `/merchant`: it redirects to `/exchange?tab=merchant`. Open `/grand-exchange`: it redirects to `/exchange?tab=ge`.
5. Open `/exchange?tab=unknown`: Grand Exchange is shown without an error.
6. Submit one GE order and one merchant buy/sell: behavior matches the old pages.

Expected: FR-015–020, FR-029, SC-005, SC-010.

### 5. Historique

1. From `/`, open the browser network panel and load the page: no `/api/report/history` request yet.
2. Press Historique: the dialog opens with a loading state, then entries grouped by character.
3. Close with the button, then reopen and close with Escape, then with the backdrop: focus returns to the button each time.
4. Open `/history` directly: it redirects to `/?history=1` and the dialog opens; closing leaves you on `/`.
5. At 390×844: the dialog is full-screen, scrolls internally, and clears the safe areas.
6. Simulate an empty or failing backend: an explicit empty/error message with retry appears and the page stays usable.

Expected: FR-008–014, SC-006.

### 6. Keyboard and reduced motion

1. Traverse the page with Tab only: the navigation, Outils, exchange tabs and dialog controls are reachable in a logical order with a visible focus ring.
2. On the exchange switch, use Left/Right/Home/End: the selection follows.
3. Enable "reduce motion" in the OS: opening the dialog, the sheet and switching tabs do not animate.
4. Pinch-zoom remains possible on a phone.

Expected: FR-022, FR-027, FR-028, SC-008.

## Performance evidence

The `budgets d'ouverture et de fermeture tenus` Playwright test measures, in the
page, the time from activating Historique to the activity content being rendered
(budget < 1000ms) and from closing to the dialog disappearing (budget < 300ms).
It passes locally; the whole test (including page load) runs in about 250ms.
Switching exchange views is covered by the no-network assertion in
`exchange.spec.ts`.

## Troubleshooting

- Backend unreachable: pages show their error state; history and merchant checks need it running.
- A redirect loops: verify the legacy page only calls `redirect()` once and the canonical page never redirects back ([routes.md](./contracts/routes.md)).
- Horizontal overflow on a phone: inspect the widest child; tables must scroll inside their own container, never the page.
- Playwright cannot launch: run `npx playwright install chromium` and retry.
