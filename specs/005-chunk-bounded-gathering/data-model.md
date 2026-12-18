# Phase 1 Data Model: Chunk-bounded gathering

## WorkChunk (engine, modified)

One delegated material need, held in the shared pool.

| Field | Type | Notes |
|-------|------|-------|
| `id` | `Long` | unique in the process |
| `requester` | `String` | who needs the material |
| `itemCode` | `String` | the item to deliver |
| `quantity` | `Int` | the chunk's need, `1..80` |
| `goal` | `String?` | the final item served, reconcile key |
| `state` | `OPEN \| LOCKED` | lifecycle |
| `claimedBy` | `String?` | the lock holder |
| `banked` | `Int` | units delivered through the pool |
| `carried` | `Int` | **new** — units of `itemCode` the claimer currently holds, live estimate |
| `createdAt` | `Instant` | expiry base |

**Derived values**

- `secured = min(quantity, banked + carried)` — what the label shows.
- `remaining = max(0, quantity - banked - carried)` — the work cap.

**Invariants**

- `0 <= banked <= quantity`; `0 <= carried`; `secured <= quantity` (FR-004,
  FR-005).
- `carried` is **display-only**: reconcile still computes in-flight as
  `quantity - banked`, and completion still requires `banked >= quantity`
  (never `banked + carried`). Counting carried as banked would under-queue the
  need.
- `carried` is reset to 0 when a chunk is locked, released or opened.

**State transitions**

```text
OPEN --claim(claimer)--> LOCKED (carried = 0)
LOCKED --carried(units)--> LOCKED (display update only)
LOCKED --banked(units)--> LOCKED (banked += units; removed when banked >= quantity)
LOCKED --release--> OPEN (claimedBy = null, carried = 0, banked kept)
any --expiry (30 min)--> removed
```

## WorkChunkView (report contract, modified)

`GET /report/queue` row: `id`, `requester`, `itemCode`, `quantity`, `goal`,
`banked`, `state`, `claimedBy`, and the new `carried`. Additive: existing
fields keep their meaning.

## CharacterObjectiveView (report contract, unchanged shape)

`GET /report/objectives` and the per-loop objective of `/report/status`.
The `WORK` label grammar becomes:

```text
Je récolte <itemCode> pour <requester> (<secured>/<quantity>)
```

with `secured = min(quantity, banked + carried)`. Example: a 17-unit chunk
with 41 units in the claimer's bag reads `Je récolte iron_ore pour Renoir
(17/17)`, never `(0/17)` nor `(41/17)`.

## ChunkDelivery (pilot, new)

Per-pass reporter shared by the gathering and combat serving paths.

| Field | Type | Notes |
|-------|------|-------|
| `bus` | `InterCharacterBus` | the pool |
| `chunkId` | `Long` | the served chunk |
| `itemCode` | `String` | the chunk's item |
| `need` | `Int` | `quantity - banked` at claim |
| `reported` | `Int` | units already reported this pass |
| `lastCarried` | `Int` | last observed carried count |

**Behavior**

- `observe(character)`: reads `InventoryFill.carried(character, itemCode)`;
  when it is below `lastCarried`, reports `lastCarried - now` (clamped to
  `need - reported`) through `bus.banked`; then stores the count and calls
  `bus.carried(chunkId, now)`.
- Delivery is derived only from the serving character's own snapshots, so a
  concurrent bank withdrawal cannot cancel it (FR-006).
- A chunk completed or released elsewhere makes both bus calls no-ops; the
  observer never throws (FR-008).

## InventoryFill (services, extended)

- `carried(character: Character, itemCode: String): Int` — summed quantities of
  the occupied slots whose code is `itemCode`. Replaces the private duplicates
  in `ProductionService` and `RoamingCombatService`.

## Progress-callback contract

`ProductionService.gather(..., onProgress)` and
`RoamingCombatService.grind(..., onProgress)` invoke `onProgress` with the
post-action character after **every** gather/fight action and every bank trip
inside the run. The callback must be cheap, non-suspending and exception-free:
it cannot alter the run.

## Validation mapping

| Spec requirement | Model rule |
|------------------|------------|
| FR-001, FR-002 | `remaining` uses `banked` and `carried` |
| FR-003 | `remaining == 0` ⇒ bank and report, no gather |
| FR-004 | cap checked between actions; `banked` clamped |
| FR-005 | `secured` caps the label |
| FR-006 | `ChunkDelivery` reads own snapshots only |
| FR-007 | `remaining > bag` ⇒ several passes, lock kept |
| FR-008 | bus no-ops on a missing chunk |
| FR-009 | craft branch caps `crafts` at `remaining` |
