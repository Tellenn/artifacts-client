# Contract: items relay

**Feature**: `006-merchant-item-tooltip` | **Date**: 2026-12-18

Same-origin Next route handler in `../artifacts-front`
(`src/app/api/report/items/route.ts`). It exists so the browser can lazy-load
catalog entries without talking to the game API and without blocking the
merchant page's server render.

## `GET /api/report/items?codes=<code>[,<code>…]`

### Request

| Parameter | Required | Rules |
|---|---|---|
| `codes` | no | Comma-separated item codes; trimmed, de-duplicated, empty segments ignored. Absent or empty → the whole catalog (no new use case relies on it, but the backend supports it). |

### Response 200

JSON array of catalog entries, same shape as the backend's `GET /report/items`
(`Item` schema, served from the shared Mongo cache). Only entries whose code was
requested are returned; unknown codes are simply omitted (no error).

```json
[
  {
    "name": "Copper ore",
    "code": "copper_ore",
    "level": 1,
    "type": "resource",
    "subtype": "",
    "description": "…",
    "conditions": [],
    "effects": [],
    "craft": null,
    "tradeable": true,
    "recyclable": false
  }
]
```

Headers: `Content-Type: application/json; charset=utf-8`,
`Cache-Control: private, max-age=3600` (the catalog only changes at backend boot).

### Response 502

Plain-text body `Catalogue des items indisponible (<upstream status>)` when the
backend is unreachable or answers with an error. The client maps this to the
card's `unavailable` state; the merchant page keeps working.

### Rules

- The handler is `dynamic = "force-dynamic"` like the other report relays.
- It performs no computation on the entries: no join, no translation, no defaults beyond what the backend already sends.
- It never exposes the API token or calls the game API directly.
- Client requests are de-duplicated and cached in memory per code for the visit.
