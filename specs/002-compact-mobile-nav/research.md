# Research: Compact, mobile-first navigation

**Feature**: `002-compact-mobile-nav` | **Date**: 2026-12-18 | **Plan**: [plan.md](./plan.md)

All unknowns from the Technical Context are resolved here. The target is the sibling
Next.js front-end (`../artifacts-front`); the `artifacts-client` backend is unchanged.

## 1. Navigation information architecture

- **Decision**: Five desktop entries — Personnages, Carte, Banque, Échanges, Outils. Phone keeps four tabs (Personnages, Carte, Banque, Échanges) plus a "Plus" control. Historique is a page action on Personnages, not a destination.
- **Rationale**: Drops eleven entries to five without losing any view; the phone bar fits without sideways scrolling; Outils keeps the four secondary tools one interaction away.
- **Alternatives considered**: Keeping eight distinct entries (rejected: still crowded); a three-entry menu with everything overflowed (rejected: hides daily surfaces); a horizontally scrollable phone bar (rejected: the current problem).

## 2. Tasks inside Personnages

- **Decision**: The Personnages page renders the crew overview first and the tasks body stacked below, anchored at `#taches`. A "Tâches" shortcut in the page header jumps to the section. The legacy tasks address redirects to `/?section=taches`; the page scrolls to and focuses the section when that parameter is present.
- **Rationale**: Matches the chosen UX, keeps the address bookmarkable, and avoids a second page while the Personnages entry stays active.
- **Alternatives considered**: A segmented sub-view (rejected by the user); a dropdown entry (rejected: hidden on mobile); embedding tasks without an anchor (rejected: unreachable in one interaction on a long page).

## 3. Unified exchange workspace

- **Decision**: One canonical route `/exchange` with `?tab=ge` (default) or `?tab=merchant`. Both panels are rendered and stay mounted; the inactive one is hidden. Switching updates the URL through the browser History API (`pushState` plus `popstate` handling) instead of a Next navigation, so each panel keeps its filters and search. Legacy addresses redirect to the matching tab.
- **Rationale**: Meets the under-one-second switch and state-preservation requirements without extra backend calls; an unknown or missing `tab` falls back to Grand Exchange.
- **Alternatives considered**: Two route segments (rejected: remounts the panel and loses state); server navigation per switch (rejected: slower, loses state); lazy client fetching per tab (rejected: requires refactoring every data source for little gain).
- **Trade-off**: The unified page fetches both data sets in parallel on load. This is accepted because the existing fetch calls are already cached with 60s revalidation and the added cost is one parallel source, not a serial one.

## 4. History modal

- **Decision**: A native `<dialog>` client component on the Personnages page. It fetches `${API_BASE}/report/history?limit=200` through a new same-origin route handler on first open, caches the result for the visit, and renders loading, empty and error states. `/?history=1` opens it; `/history` redirects there; closing removes the query parameter with `replaceState` and returns focus to the trigger.
- **Rationale**: Native dialog provides modal semantics, focus trapping and Escape handling; lazy fetching satisfies the "no initial render delay" requirement; a route handler follows the existing `api/report/stream` proxy pattern.
- **Alternatives considered**: Server-prefetching history into the page (rejected: delays initial render); an intercepted/parallel route modal (rejected: more machinery than this feature needs); a hand-built div dialog (rejected: reimplements focus management).

## 5. Redirect strategy

- **Decision**: Legacy pages are tiny server components calling Next's `redirect()` (307) to the canonical address. No `permanentRedirect` and no static `next.config` redirect table.
- **Rationale**: 307 is reversible while the structure settles, and the redirect lives next to the page it replaces. The bundled Next docs (`01-app/02-guides/redirecting.md`) confirm 307 for `redirect()` in server components.
- **Alternatives considered**: 308 permanent redirects (rejected: sticky in browsers); `next.config` redirects (rejected: less discoverable, no per-route logic).

## 6. Phone layout and touch ergonomics

- **Decision**: Fixed bottom bar with four links plus "Plus", `env(safe-area-inset-bottom)` padding, minimum 44×44px targets, and an overflow sheet for the remaining destinations. Nothing is horizontally scrollable; long tables scroll inside their own containers.
- **Rationale**: Directly addresses the 50% mobile usage and the spec's 320px requirement.
- **Alternatives considered**: Hamburger-only navigation (rejected: daily tabs should stay visible); icon-only bar without labels (rejected: less legible).

## 7. Accessibility contract

- **Decision**: Navigation links use `aria-current="page"`; the exchange switch uses `tablist`/`tab`/`tabpanel` with arrow-key support; Outils uses `aria-expanded`/`aria-controls`; the history modal uses native dialog semantics with `aria-labelledby`; all motion is suppressed under `prefers-reduced-motion`.
- **Rationale**: Provides roles, names and states without a new dependency, and matches what automated checks can verify.
- **Alternatives considered**: Plain links with `aria-pressed` for the switch (rejected: weaker semantics for two sibling panels).

## 8. Testing strategy

- **Decision**: Add Playwright (`@playwright/test`) and `@axe-core/playwright` as devDependencies of `artifacts-front`. Fixed viewports: 320×568, 390×844, 1280×800. Tests cover entry counts, overflow sheet, Outils, tasks anchor and redirect, exchange switch/URL/state/redirects, history modal open/close/focus/direct link, horizontal-overflow assertions, and axe checks on the four key surfaces.
- **Rationale**: The front-end has no test runner today, and the risky outcomes (layout overflow, redirects, focus, URL state) are only observable end-to-end. Determinism is kept with fixed viewports, seeded backend fixtures and auto-waiting assertions.
- **Alternatives considered**: Vitest + React Testing Library only (rejected: cannot see layout or redirects); manual QA only (rejected: violates the deterministic-test gate and mobile regressions would slip through).
- **Scope note**: New devDependencies are confined to `artifacts-front`; the frozen `artifacts-client` stack and `pom.xml` are untouched.
- **Determinism note**: the public Artifacts API base in `src/lib/api.ts` is overridable through `ARTIFACTS_PUBLIC_API` so E2E runs hit the local mock instead of the network; the default stays the official API.

## 9. Next.js 16 constraints

- **Decision**: Before writing code, read the bundled docs in `node_modules/next/dist/docs/`, especially routing, linking/navigating, `redirect`, and `searchParams`. Treat `searchParams` as asynchronous in page props, use `next/link` for internal navigation, and verify History API interoperability with the App Router client router.
- **Rationale**: The front-end AGENTS.md explicitly warns that this Next.js version differs from older conventions.

## 10. Exchange data loading and state

- **Decision**: The `/exchange` server component fetches both sources in parallel with per-source error isolation and passes them to the client workspace. Each panel mounts on first activation and stays mounted for the life of the page; switching only toggles visibility.
- **Rationale**: Instant switching, preserved in-page state, and a single server round-trip; a failing source never blanks the other panel.
- **Alternatives**: Route segments (state loss), client-side refetch on each switch (extra API surface), eager mounting of heavy hidden content (accepted: the panels are already client components and the data is small enough for an internal tool).

## 11. Performance validation

- **Decision**: Measure modal open/close with Playwright timing assertions (generous ceilings from the spec: 1s open, 300ms close) and confirm that switching tabs triggers no network request. Initial page load is checked with the history route absent from the first-load request log.
- **Rationale**: The spec's performance criteria are user-facing and testable without a profiling stack.
- **Alternatives**: Lighthouse budgets (rejected: noisier, environment-dependent).
