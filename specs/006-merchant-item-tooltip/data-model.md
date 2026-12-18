# Data Model: Merchant item tooltip

**Feature**: `006-merchant-item-tooltip` | **Date**: 2026-12-18

Scope: client-side view models only. No persistence, no backend entity and no
change to existing report payloads. The catalog entry mirrors the backend's
`Item` schema as already consumed by `src/types/bank.ts`.

## MerchantListing

Existing backend payload (`GET /report/merchant-items`), unchanged.

| Field | Type | Rules |
|---|---|---|
| `code` | `string` | Item code; the card's lookup key |
| `npc` | `string` | Merchant code |
| `currency` | `string` | `gold` or an item code |
| `buyPrice` | `number \| null` | Price the merchant sells at |
| `sellPrice` | `number \| null` | Price the merchant buys at |

**Validation rules**

- A listing with `buyPrice` appears in the Achat tab; one with `sellPrice` appears in the Vente tab.
- The card is keyed by `code` only: the same item under two merchants renders identical content (FR-011).

## ItemCatalogEntry

Existing catalog shape (`GET /report/items`, typed in `src/types/bank.ts`).

| Field | Type | Rules |
|---|---|---|
| `code` | `string` | Unique key |
| `name` | `string` | Displayed as the card title with the code |
| `description` | `string` | Displayed verbatim; empty allowed |
| `type` | `string` | Displayed as reported |
| `subtype` | `string` | Displayed as reported; empty allowed |
| `level` | `number` | Displayed as reported |
| `tradeable` | `boolean` | Not required by the card |
| `recyclable` | `boolean` | Not required by the card |
| `effects` | `ItemEffect[] \| null` | `{code, value, description}`; `null`/empty → explicit "Aucun effet" |
| `conditions` | `ItemCondition[] \| null` | `{code, operator, value}`; `null`/empty → explicit "Aucune condition" |
| `craft` | `ItemCraft \| null` | `{skill, level, items: {code, quantity}[], quantity}`; `null` → no craft section |

**Validation rules**

- Every displayed value comes from this entry; the card never computes a stat, derives a label or translates a game term.
- An effect line is `description ?? code` plus the exact `value`.
- A condition line is the exact `code`, the operator (symbol only when known, else raw) and the exact `value`.
- Craft materials are rendered as `code × quantity`; the full recipe tree is out of scope.

## ItemDetailState

Per-code resolution state owned by `use-item-catalog`.

| Field | Type | Rules |
|---|---|---|
| `status` | `"loading" \| "ready" \| "unavailable"` | `unavailable` covers an unknown code and a failed request |
| `entry` | `ItemCatalogEntry \| null` | Present only in `ready` |
| `code` | `string` | Always echoed so the unavailable state can name the item |

**Transitions**

| From | Event | To | Side effects |
|---|---|---|---|
| absent | Card opened for a code | `loading` | One de-duplicated catalog request for all pending codes |
| `loading` | Request succeeds, code present | `ready` | Cache the entry for the visit |
| `loading` | Request succeeds, code absent | `unavailable` | Cache the miss for the visit |
| `loading` | Request fails | `unavailable` | Cache the failure for the visit; a reload retries |

**Validation rules**

- The merchant page never waits on these transitions to render (FR-012).
- No trade command is issued by any transition (FR-006).

## CardPresentation

The visible card, shared by both presentations.

| Field | Type | Rules |
|---|---|---|
| `mode` | `"popover" \| "sheet"` | Sheet when the viewport is under 768px or the card is opened by touch; popover otherwise |
| `openedBy` | `"hover" \| "focus" \| "touch"` | Provenance of the open card: hover closes on pointer leave, focus closes on Escape/blur/outside click, touch toggles the sheet |
| `open` | `boolean` | At most one card open at a time |
| `item` | `ItemDetailState` | Drives loaded / loading / unavailable bodies |
| `craftExpanded` | `boolean` | Sheet and popover share it; reset when the card changes item |
| `trigger` | `HTMLElement \| null` | Receives focus when a keyboard-opened card closes |

**Validation rules**

- Exactly one card can be open; opening another replaces it.
- Leaving both the trigger and the popover closes a hover-opened popover; a focus-opened popover stays until Escape, blur or an outside click.
- Escape closes either presentation and returns focus to `trigger`.
- The sheet locks background scroll while open and restores the previous position on close.
