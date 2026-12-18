# Data Model: Compact, mobile-first navigation

**Feature**: `002-compact-mobile-nav` | **Date**: 2026-12-18

Scope: client-side view models only. There is no persistence, no new backend
entity and no change to existing report payloads. All identifiers are stable
strings used by the navigation configuration and the Playwright tests.

## NavDestination

One entry of the information architecture.

| Field | Type | Rules |
|---|---|---|
| `id` | `string` | Unique: `personnages`, `carte`, `banque`, `echanges`, `outils`, `ops`, `ordres`, `simulation`, `reglages` |
| `label` | `string` | French label shown to the user |
| `icon` | `string` | Emoji or glyph, decorative (`aria-hidden`) |
| `href` | `string \| undefined` | Canonical address; absent for the Outils disclosure, which navigates nowhere itself |
| `placements` | `NavPlacement[]` | Where the entry appears: `"desktop-primary"`, `"mobile-tab"`, `"overflow"`, `"tools-child"`, `"page-action"` |
| `matchPrefixes` | `string[]` | Address prefixes that keep it active; `/` matches exactly |
| `children` | `NavDestination[]` | Empty except Outils (four children) |

**Validation rules**

- `placements` includes `"desktop-primary"` for at most five entries.
- `placements` includes `"mobile-tab"` for at most four entries.
- Phone tabs plus the overflow sheet cover every destination except page actions.
- Outils has exactly four children and no grandchildren.
- Historique is a page action on Personnages, never a destination.
- Every navigable `href` is a canonical address from `contracts/routes.md`; Outils has no `href`.

## ExchangeView

One of the two trading surfaces on `/exchange`.

| Field | Type | Rules |
|---|---|---|
| `id` | `"ge" \| "merchant"` | Unique within the page |
| `label` | `string` | `Grand Exchange` or `Marchand` |
| `tabParam` | `string` | Value of `?tab=`; default `ge` |
| `mounted` | `boolean` | Becomes true on first activation, then stays true |
| `panelState` | `unknown` | Owned by the panel; never reset by a switch while the page is open |

**Validation rules**

- Exactly one view is visible at a time.
- Missing or unknown `tab` resolves to `ge`.
- Switching updates the address with the History API and performs no server navigation or data fetch.
- A fresh page load starts both panels from their initial state.

## HistoryDialogState

State of the activity-history modal on the Personnages page.

| Field | Type | Rules |
|---|---|---|
| `status` | `"closed" \| "loading" \| "ready" \| "empty" \| "error"` | Drives the rendered body |
| `entries` | `ActivityEntry[]` | Present only in `ready` |
| `error` | `string \| null` | Present only in `error` |
| `trigger` | `HTMLElement \| null` | Element that receives focus on close |

**Transitions**

| From | Event | To | Side effects |
|---|---|---|---|
| `closed` | Historique activated, no cached data | `loading` | Set `?history=1` |
| `loading` | Request resolves with entries | `ready` | Render grouped list |
| `loading` | Request resolves with no entries | `empty` | Render empty message |
| `loading` | Request rejects | `error` | Render error message, retry available |
| `ready` / `empty` / `error` | Close (button, Escape, backdrop) | `closed` | Remove `?history=1`, return focus to `trigger` |
| `ready` | Historique activated again | `ready` | Cached entries, no new request |

**Validation rules**

- No request is issued before the first open.
- Closing never navigates away from the Personnages page.
- `/?history=1` opens the dialog on load; closing it leaves the user on `/`.

## OverflowSheetState

State of the phone "Plus" sheet.

| Field | Type | Rules |
|---|---|---|
| `open` | `boolean` | One sheet at a time |
| `returnFocus` | `HTMLElement \| null` | The Plus control |

**Transitions**: `closed → open` on Plus; `open → closed` on selection, Escape, backdrop, route change or viewport change to desktop.

## TasksSection

View model of the tasks block stacked on Personnages.

| Field | Type | Rules |
|---|---|---|
| `anchorId` | `string` | `taches` |
| `canonicalAddress` | `string` | `/?section=taches` |
| `shortcutHref` | `string` | `#taches` |
| `position` | `"after-crew-overview"` | Fixed by FR-006 |

**Validation rules**: The section renders after the crew cards; opening `?section=taches` scrolls it into view and gives it focus; the Personnages entry is active throughout.

## ActivityEntry (existing, reused)

| Field | Type | Source |
|---|---|---|
| `character` | `string` | Backend `/report/history` |
| `description` | `string` | Backend |
| `type` | `string` | Backend |
| `createdAt` | ISO date string | Backend |
| `receivedAt` | ISO date string | Backend |

No field is added or reinterpreted; the modal groups entries by character exactly like the current history page.

## Relationships

- A `NavDestination` may own `children` (only Outils, 1–4).
- Two `ExchangeView` instances belong to one exchange workspace; exactly one is visible.
- One `HistoryDialogState` exists per Personnages page.
- One `OverflowSheetState` exists per navigation shell.

## Derived invariants

1. Visible navigation controls never exceed five at any viewport.
2. Every address that existed before maps to exactly one canonical address.
3. No UI state survives a reload except what is encoded in the address.
4. The history request never starts before the dialog is opened.
5. Switching exchange views performs zero network requests.
