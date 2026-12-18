# Research: Merchant item tooltip

Decisions taken while designing the item detail card. Everything is front-end
only (`../artifacts-front`); the backend keeps its existing report endpoints.

## 1. Where the card content comes from

- **Decision**: The client fetches catalog entries for the codes it needs
  through a new same-origin Next route handler (`GET /api/report/items?codes=…`)
  that wraps the backend's `GET /report/items`. The request is fired lazily
  after the merchant page has rendered (prefetch on mount, card shows a loading
  state until it lands) and cached in memory for the visit.
- **Rationale**: FR-012 forbids the catalog from blocking the merchant page's
  first render. A server-side join would make the page wait for the catalog and
  would ship every entry to the browser. The same-origin relay matches the
  existing `/api/report/history` pattern (production has no `/api` rewrite, so
  a route handler is required) and keeps the browser away from the game API.
  Filtering by codes keeps the payload to the handful of entries the listings
  need.
- **Alternatives considered**:
  - *Server-side join in `MerchantView`*: simplest code, but the page blocks on
    the catalog fetch and sends the whole catalog; rejected by FR-012.
  - *Browser calls the backend directly*: no auth/proxy guarantee in
    production and a cross-origin dependency; rejected.
  - *Enrich `/report/merchant-items` in the backend*: a backend change for a
    presentation concern, and it would still block the page; rejected (the spec
    is scoped front-end-only).

## 2. Popover or bottom sheet

- **Decision**: One shared content component (`ItemDetailCard`) with two
  presentations: an anchored popover on pointer devices, and a bottom sheet
  whenever the viewport is under 768px **or** the card is opened by touch. The
  sheet is a native `<dialog>` opened with `showModal()` and styled
  bottom-anchored; the popover is a fixed-position card inside the trigger's
  wrapper.
- **Rationale**: The clarification settled both behaviours. A width-or-touch
  rule makes Playwright's phone-viewport tests deterministic on desktop
  Chromium while still giving real touch devices the sheet. A native dialog
  gives the sheet free focus containment, Escape handling and an inert
  background (the `HistoryDialog` precedent); the popover must not steal focus
  while hovering. Sharing the content component guarantees the same fields and
  states everywhere (FR-011).
- **Alternatives considered**: pointer-type-only selection (a narrow desktop
  window keeps a cramped popover and the phone tests would need touch
  emulation); width-only selection (a large touch tablet gets a popover under
  the finger); a single responsive popover (unusable with a thumb); a
  full-screen modal on phones (hides the listing the user is deciding on); a
  third-party popover library (new dependency for one widget).

## 3. Escaping the table's horizontal scroll container

- **Decision**: The popover renders inside the trigger wrapper but with
  `position: fixed` and coordinates computed from the trigger's bounding rect
  (clamped to the viewport, flipped above when there is no room below,
  repositioned on scroll/resize). The wrapper owns the hover zone.
- **Rationale**: The merchant tables sit in `overflow-x-auto` containers, which
  clip absolutely positioned children. `position: fixed` is not clipped by
  overflow (no ancestor applies a transform), and keeping the card in the
  wrapper's DOM subtree makes "stays open while the pointer is over the card"
  natural, with no close delay timer to race in tests.
- **Alternatives considered**: an absolutely positioned card inside the cell
  (clipped); a portal to `document.body` (escapes clipping but needs a
  grace-period timer to avoid closing while crossing the gap); CSS anchor
  positioning (not broadly supported enough); Floating UI (dependency).

## 4. Open / close interaction

- **Decision**: Hover opens the popover on hover-capable devices and leaving the
  wrapper closes it; a mouse click does not pin it (the clarification).
  Keyboard focus that is visible (`:focus-visible`, i.e. Tab) opens the popover;
  Escape closes it and returns focus to the trigger. A keyboard-opened popover
  stays open when the pointer leaves (closing on Escape, blur or an outside
  click), while a hover-opened one closes on pointer leave. A tap toggles the
  bottom sheet on touch; the close button, a backdrop tap, Escape and a second
  tap close it.
- **Rationale**: It reconciles the two clarifications: hover has no pinning,
  yet tabbing must open the card. `:focus-visible` keeps a mouse click from
  pinning (a mouse-focused button is not focus-visible), which is exactly the
  clarified split; touch never opens a popover.
- **Alternatives considered**: opening on any focus (a mouse click would pin,
  contradicting hover-only); opening on Enter/Space only (rejected by the focus
  clarification); a close delay timer to cross the trigger-card gap (races in
  tests, unnecessary with the in-wrapper fixed card).

## 5. Card semantics and accessibility

- **Decision**: The trigger is a `<button>` named "Détails de {name} ({code})"
  with `aria-expanded` and `aria-controls`; while the card is open it also gets
  `aria-describedby` pointing at a concise summary inside the card (name,
  level, type). The popover is a non-modal `role="dialog"` labelled by the item
  title; the sheet is a modal dialog (`<dialog>` + `aria-labelledby`). Both use
  the same heading and section labels in French. Escape closes, focus returns to
  the trigger, and the card honours `prefers-reduced-motion`.
- **Rationale**: The card contains an interactive control (the expandable
  craft summary), and `role="tooltip"` must not contain interactive content.
  A labelled non-modal dialog is honest about what it is while still being
  announced in relation to the trigger.
- **Alternatives considered**: `role="tooltip"` with a non-interactive card
  (contradicts FR-013's expandable summary); `aria-describedby` only (loses the
  item name as a landmark).

## 6. Rendering the catalog fields without inventing data

- **Decision**: Effects show `description` when the catalog provides one,
  otherwise the raw effect `code`, always with the exact `value`. Conditions
  show the raw `code`, the operator (mapped to a symbol only when it is a known
  one) and the exact `value`. Empty lists render explicit "Aucun effet" /
  "Aucune condition" lines. Craft materials are listed as `code × quantity`.
  A type/subtype is shown as reported; no French translation of game terms is
  invented.
- **Rationale**: Constitution I (the game is the oracle) and FR-007: a missing
  translation must never become a guessed label. Section labels are French UI
  chrome, the data stays the game's.
- **Alternatives considered**: translating effect/condition codes with a local
  dictionary (a maintenance trap and a source of wrong stats); hiding unknown
  effects (dishonest).

## 7. States and caching

- **Decision**: A code resolves to `loading → ready | unavailable`. Unavailable
  covers both "the catalog has no such code" and "the catalog request failed";
  the card shows the code plus "Détails indisponibles" and the merchant listing
  keeps working. Entries and failures are cached for the session in a
  module-level map; a page reload retries. Concurrent requests for the same
  codes are de-duplicated.
- **Rationale**: FR-008 requires an explicit state that never blocks the page;
  caching avoids hammering the backend on every hover. Keeping failure cached
  is acceptable because the catalog only changes at boot and a reload is the
  natural retry.

## 8. Testing strategy

- **Decision**: Playwright end-to-end tests against the existing mock backend,
  extended with catalog fixtures: the existing ore listings get catalog entries
  (one with effects, conditions and a craft recipe, one material with no
  effects), a new gear listing is added for the rich entry, one listing's code
  is absent from the catalog, and a control makes the catalog fail. Tests cover
  hover open / move into card / leave close, keyboard focus open, Escape and
  focus return, the phone bottom sheet (open, backdrop, close, no horizontal
  scroll), the unavailable states, the card-open timing budget, axe scans, and
  that no trade command is issued while opening cards. `npm run lint`,
  `npm run build` and `./mvnw test` (unchanged backend) are the other gates.
- **Rationale**: The front repository has no unit-test runner; Playwright is
  its established gate and exercises exactly the user-visible behaviours of
  this feature. Fixed viewports and the deterministic mock keep it stable
  (Constitution VIII).
