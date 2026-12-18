# Quickstart: Merchant item tooltip

**Feature**: `006-merchant-item-tooltip` | **Date**: 2026-12-18

How to validate the feature end to end. Implementation lives in
`../artifacts-front`; nothing in this repository's backend changes.

## Prerequisites

- Node.js and npm available for `../artifacts-front`.
- Front dependencies installed: `cd ../artifacts-front && npm ci` (or `npm install`).
- Playwright's Chromium installed: `npx playwright install chromium`.
- A backend to talk to for manual checks (`./mvnw spring-boot:run` here with
  `ARTIFACTS_API_TOKEN` set, or any reachable `API_URL`). The automated tests use
  the mock backend instead and need none.

## Automated gates

```bash
# This repository: nothing changed, the gate must stay green.
./mvnw test

# Front-end static gates.
cd ../artifacts-front
npm run lint
npm run build

# Feature end-to-end suite (starts the mock backend and the dev server).
npx playwright test e2e/merchant-tooltip.spec.ts
```

Expected: all commands exit 0. The Playwright suite covers:

| Scenario | What it proves |
|---|---|
| Hover a listing, move into the card, leave both | Popover opens for the right item, stays while read, closes after (SC-001, SC-003) |
| Hover a gear item | Name, code, level, type, description, effects with values, conditions (SC-002) |
| Expand the craft summary | Skill, level and materials appear on demand |
| Hover a material | Explicit `Aucun effet` / `Aucune condition`, never a blank section |
| Hover an unknown listing | `Détails indisponibles` with the code, listings still usable |
| Catalog failure control | Unavailable card, page and trade controls still working |
| Keyboard Tab → Escape | Card opens on focus, is announced, closes, focus returns (SC-006) |
| Phone viewport tap | Bottom sheet opens, backdrop/close button/Escape close it, no horizontal scroll (SC-005) |
| Measure the open latency once the catalog is loaded | Card appears in under 300 ms (SC-003) |
| Interact with cards then inspect requests | No merchant buy/sell command was sent (SC-004) |
| Axe scan with popover and sheet open | No critical or serious accessibility violation |

## Manual check

1. Start the backend, then `cd ../artifacts-front && npm run dev`.
2. Open `http://localhost:3000/exchange?tab=merchant`.
3. Hover a code in the Achat tab: the card appears with the item's details; move
   into the card and expand `Fabrication`; leave it and it closes.
4. Hover a listing that the catalog does not know, or stop the backend catalog
   route: the card says `Détails indisponibles` and the table still works.
5. Confirm no Acheter/Vendre button was pressed by any of the above.
6. Shrink the window to 320–390px: a tap opens the bottom sheet (even with a
   mouse), which scrolls, closes and never widens the page.
7. Tab through the table: focusing a code opens the card, Escape closes it and
   returns focus.
8. With the catalog already loaded, measure the time between hover and the card
   being visible (Playwright `expect(...).toBeVisible()` timing or the browser
   performance panel); record it under SC-003 in this file.

## Evidence recorded on 2026-12-18

- Viewports exercised by the automated suite: 1280×800 (desktop hover,
  keyboard, axe), 390×844 (sheet, focus trap, axe) and 320×568 (sheet, no
  horizontal overflow).
- SC-003: 6.9 ms from `mouseover` to the card in the DOM, catalog loaded, mock
  backend (mutation-observer measurement, well under the 300 ms budget).
- Gates: `npm run lint`, `npm run build` and `npx playwright test` (37/37) in
  `../artifacts-front`; `./mvnw test` green in `artifacts-client` (backend
  untouched).

## Documentation to update in the same change

- `../artifacts-front/docs/roadmap.md` — the feature entry with its decisions.
- `docs/objects.md` / `docs/roadmap.md` here only if the backend surface changes
  (it does not in this feature).
