# UI Contract: Merchant item tooltip

**Feature**: `006-merchant-item-tooltip` | **Date**: 2026-12-18

Applies to the Marchand view of Échanges (`/exchange?tab=merchant`), both the
Achat and Vente tabs. Phone means 320–430px; desktop means 768px and wider.
French labels are the UI chrome; game terms are shown as the catalog reports
them.

## 1. Trigger

- The item code cell of every listing is a `<button type="button">`.
- Accessible name: `Détails de {name} ({code})`, or `Détails de {code}` while the
  catalog entry is unknown.
- `aria-expanded` reflects the card; `aria-controls` points to it and
  `aria-describedby` points to its concise summary while it is open.
- It is a keyboard stop with a visible focus ring, at least 44×44px on touch.
- It contains no trade control: the quantity input and Acheter/Vendre buttons
  stay separate and keep their behaviour.

## 2. Open / close

| Input | Result |
|---|---|
| Hover on a hover-capable device | Popover opens for that listing; moving to another listing switches it |
| Pointer leaves both the listing trigger and the popover | A hover-opened popover closes; a focus-opened one stays |
| Mouse click | No pinning (a mouse-focused trigger is not `:focus-visible`) |
| Tab to the trigger (`:focus-visible`) | Popover opens (keyboard); Escape closes and returns focus |
| Tap on a phone width or touch device | Bottom sheet opens; a second tap on the trigger, the close button, Escape or a backdrop tap closes it |
| Page change (pagination, filter, tab switch, navigation) | Any open card closes |

- At most one card is open at a time.
- Opening or closing a card never submits, cancels or changes a trade.

## 3. Card content

Both presentations render the same sections, in this order:

1. **Header** — item name as the title, code in mono, level and type/subtype badges.
2. **Description** — the catalog text verbatim; omitted when empty.
3. **Effets** — every effect as `label  value` (`label = description ?? code`); explicit `Aucun effet` when the list is empty.
4. **Conditions** — every condition as `code  operator  value`; explicit `Aucune condition` when the list is empty.
5. **Fabrication** (only when `craft` exists) — an expandable `<details>` whose summary says `Fabrication` and whose body lists the skill, the required level and each material as `code × quantity`.

No field is invented, translated or derived. The card shows no icon in this
version (the catalog carries no image reference).

## 4. States

| State | Body |
|---|---|
| Loading | The code plus `Chargement des détails…` (the card opens immediately) |
| Ready | The sections of §3 |
| Unavailable (unknown code or failed catalog) | The code plus `Détails indisponibles`; no fake values |

The listing and its trade controls keep working in every state.

## 5. Presentation

### Popover (pointer devices, viewport ≥ 768px, not touch-opened)

- Fixed-position card next to the trigger: preferred below-left, flipped above
  when there is no room, clamped horizontally to the viewport with an 8px margin.
- Width 20rem max, `max-width: calc(100vw - 2rem)`; the body scrolls when tall.
- Repositioned on scroll and resize while open.
- `role="dialog"` (non-modal), `aria-labelledby` the item title.
- z-index above the tables; no backdrop.

### Bottom sheet (viewport < 768px or touch-opened)

- Opens from the bottom edge: full width, `max-height: 85dvh`, rounded top
  corners, scrollable body, bottom padding with `env(safe-area-inset-bottom)`.
- Native `<dialog>` opened with `showModal()`: the background is inert and
  Escape works natively.
- A visible close button (44×44px, `aria-label="Fermer"`) plus a backdrop tap.
- Present in both the Achat and Vente tabs, at every phone width from 320px.

### Motion

- Open/close transitions are short and disabled under `prefers-reduced-motion: reduce`.

## 6. Accessibility acceptance

- Axe (`@axe-core/playwright`) reports no critical or serious violation with the popover open, nor with the sheet open.
- A keyboard-only user can open (Tab), read, expand the craft summary, and close (Escape) the card from every listing.
- The sheet traps focus while open and returns it to the trigger on close.
- No horizontal scrolling at 320px with either presentation.
