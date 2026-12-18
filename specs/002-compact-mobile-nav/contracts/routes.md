# Route Contract: Compact, mobile-first navigation

**Feature**: `002-compact-mobile-nav` | **Date**: 2026-12-18

The front-end owns these addresses. Redirects are 307 (temporary) from a server
component; no address below may return 404.

## Canonical addresses

| View | Canonical address | Active navigation entry |
|---|---|---|
| Personnages / crew overview | `/` | Personnages |
| Tasks section | `/?section=taches` (in-page anchor `#taches`) | Personnages |
| Character detail | `/characters/{name}` | Personnages |
| Carte | `/map` | Carte |
| Banque | `/bank` | Banque |
| Échanges — Grand Exchange | `/exchange?tab=ge` (also `/exchange`) | Échanges |
| Échanges — Marchand | `/exchange?tab=merchant` | Échanges |
| Ops | `/ops` | Outils > Ops |
| Ordres | `/commands` | Outils > Ordres |
| Simulation | `/simulation` | Outils > Simulation |
| Réglages | `/settings` | Outils > Réglages |
| Historique | `/?history=1` (modal) | Personnages |

## Legacy redirects

| Incoming address | Redirect target | Intent preserved |
|---|---|---|
| `/tasks` | `/?section=taches` | Land at the tasks section |
| `/history` | `/?history=1` | Open the history modal |
| `/grand-exchange` | `/exchange?tab=ge` | Grand Exchange view |
| `/merchant` | `/exchange?tab=merchant` | Marchand view |

## Query parameter rules

- `tab`: `ge` or `merchant`. Missing or unknown → `ge`, no error page.
- `section`: `taches` is the only recognized value. Missing or unknown → normal top of page.
- `history`: `1` opens the modal. Closing removes the parameter with `replaceState`.
- Parameters combine: `/?section=taches&history=1` opens the modal over the tasks section; closing keeps `section=taches`.
- Switching exchange views uses `pushState`, so Back returns to the previous view; a `popstate` listener updates the visible panel.
- Unrelated parameters are preserved on update.

## Address invariants

1. Every legacy address resolves to its canonical target with one redirect (no chains, no loops).
2. A canonical address reloaded directly restores the same view.
3. `/exchange` with no parameter and `/exchange?tab=unknown` render the same view as `/exchange?tab=ge`.
4. The active navigation entry follows `matchPrefixes`: `/characters/x` keeps Personnages active; `/exchange` with any `tab` keeps Échanges active.
5. Redirects never require the backend to be reachable.
