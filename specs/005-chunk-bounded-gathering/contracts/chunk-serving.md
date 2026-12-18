# Contract: chunk serving and progress reporting

Internal service contracts the implementation must honor. Names are the
planned Kotlin symbols; behavior is what tests pin.

## `InventoryFill.carried(character: Character, itemCode: String): Int`

- **Pre**: none.
- **Post**: the sum of `quantity` over occupied inventory slots whose `code`
  equals `itemCode`; empty listed slots contribute nothing; `0` when absent.

## `WorkChunk` (engine)

- `fun remaining(carried: Int): Int = (quantity - banked - carried).coerceAtLeast(0)`
- `val secured: Int get() = minOf(quantity, banked + carried)`
- **Invariant**: `carried` is display-only. Reconcile keeps
  `inFlight = quantity - banked` and completion keeps `banked >= quantity`.

## `InterCharacterBus.carried(chunkId: Long, units: Int)`

- **Pre**: `units >= 0`; called by the lock holder while it works.
- **Post**: when the chunk is live and `LOCKED`, its `carried` is `units`;
  when the chunk is missing, released or re-locked elsewhere, the call is a
  no-op (never throws).
- **Guarantee**: no effect on completion, expiry, reconcile or the ledger.

## `InterCharacterBus.banked(chunkId: Long, units: Int)`

- **Pre**: the caller reports units it actually delivered, clamped to
  `quantity - banked - reportedSoFar`.
- **Post**: `banked += units`; the need ledger `delivered += units`; the chunk
  is removed iff `banked >= quantity` (lock released); returns whether it
  completed; a missing chunk is a no-op returning `false`.

## `ProductionService.gather(character, position, itemCode, quantity, onProgress: (Character) -> Unit = {})`

- **Pre**: `quantity > 0`.
- **Post**: `carried(itemCode) + unitsBankedDuringTheRun >= quantity`, or a
  loud failure when a full bag holds none of the item; the character ends at
  `position` with the tail in its bag.
- `onProgress` is invoked with the post-action character after **every**
  gather action and after **every** bank trip inside the run.
- `onProgress` cannot alter the run: it is non-suspending and exceptions are
  not expected from it (the implementation must not catch silently; the
  reporter is written not to throw).

## `RoamingCombatService.grind(character, itemCode, quantity, onProgress: (Character) -> Unit = {})`

- **Post**: `quantity` units of `itemCode` were banked or carried; the
  character ends banked.
- `onProgress` is invoked with the post-action character after every fight and
  every bank trip inside the run; same non-interference rule as `gather`.

## `ChunkDelivery` (pilot)

Constructed once per served chunk with the current `WorkChunk` snapshot.

- `observe(character: Character)`:
  - reads `now = InventoryFill.carried(character, itemCode)`;
  - if `now < lastCarried`, computes `drop = lastCarried - now`, reports
    `min(drop, need - reported)` through `bus.banked`, increments `reported`;
  - then `bus.carried(chunkId, now)` and `lastCarried = now`.
- **Invariants**: `reported <= need`; a concurrent withdrawal of the item by
  another character never decreases `reported`; a released/completed chunk
  makes `observe` a silent no-op.

## Bounded serving pass (`ResourceProduction.serveChunk`)

- **Raw-resource chunk**: `remaining = chunk.remaining(carried)`; when
  `remaining == 0`, no gather action fires; otherwise
  `production.gather(..., remaining, delivery::observe)`; the pass ends at the
  bank, reports the final deposit and returns.
- **Crafted-item chunk**: `crafts = min(remaining, (InventoryFill.target - InventoryFill.occupied) / perCraftUnit)`;
  `crafts == 0` banks and ends the pass; otherwise the recipe materials are
  gathered for `crafts`, the crafts are made from the bag, and the products are
  banked and reported through `delivery::observe`.
- **Post**: the pass ends banked; the chunk's `banked` grew by at most the
  units it actually needed; the lock persists unless the chunk completed.
