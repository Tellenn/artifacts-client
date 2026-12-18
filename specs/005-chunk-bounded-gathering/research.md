# Phase 0 Research: Chunk-bounded gathering

## R1. Where the over-gathering comes from

- **Finding**: `ResourceProduction.serveChunk` claims a chunk, then runs
  `ProductionService.work`, which calls `GatheringService.gatherUntil(current,
  InventoryFill.target(current))` — the bag's 80% unload threshold. Nothing
  in the path knows the chunk's remaining need, so a 17-unit chunk gathers a
  whole bag.
- **Decision**: bound the work in `serveChunk` by the chunk's remaining need
  (quantity − banked − carried), at the serving layer, not in
  `GatheringService`.
- **Rationale**: the pool is a `pilot` concern; the gatherer must stay
  usable by passes with no chunk (the default trade pass fills its bag).
- **Alternatives considered**: teaching `GatheringService` about the bus
  (rejected: layering inversion and an implicit global); gathering a bag and
  ignoring the excess (rejected: the operator's report is exactly that waste).

## R2. Why the label shows `0/17` while 41 units are in the bag

- **Finding**: `ObjectiveService` renders `chunk.banked/chunk.quantity`;
  `banked` only moves when `InterCharacterBus.banked` is called after the
  pass's bank trip. Carried units are invisible to the label.
- **Decision**: add a display-only `carried` field to `WorkChunk`, kept
  current by the serving pass, and render
  `min(quantity, banked + carried)/quantity`.
- **Rationale**: read-time accuracy without a game call per report poll;
  survives across passes for a chunk that spans them.
- **Alternatives considered**: fetching the character in `ObjectiveService`
  (rejected: up to five live game reads per poll); counting carried as
  `banked` (rejected: reconcile computes in-flight as `quantity - banked`, so
  it would under-queue the need and duplicate work); publishing a live label
  through `ObjectiveTracker` (rejected: it dies at pass end while the chunk
  stays locked).

## R3. Reusing the existing quota gather

- **Finding**: `ProductionService.gather(character, position, itemCode,
  quantity)` already loops on `banked + carried(itemCode) < quantity`, banks
  when the bag fills, and walks back. It is exactly the bounded primitive
  needed, except it reports nothing.
- **Decision**: keep it and add an `onProgress: (Character) -> Unit`
  callback invoked after every gather action and every bank trip inside it.
- **Rationale**: one tested primitive serves both the serving pass and
  `craftForLevel`; the callback keeps progress observable without teaching the
  service about chunks.
- **Alternatives considered**: a parallel gather loop in `serveChunk`
  (rejected: duplicates the bank-and-return logic); returning a count at the
  end only (rejected: a pass that banks mid-run would under-report, as the
  mid-run deposits would be lost).

## R4. Attributing delivery without the shared bank

- **Finding**: `serveChunk` and `CombatChunkWork` measure progress as
  `bank(item) after − before`. `BankState` is exact but shared: a concurrent
  withdrawal of the same item by the crafter can cancel the delta and keep a
  chunk at 0 while its gatherer delivers.
- **Decision**: a shared `ChunkDelivery` reporter observes the serving
  character's snapshots: a drop in carried units of the chunk's item is a
  deposit by this character; it reports the drop (clamped to the need) and
  keeps the chunk's `carried` current.
- **Rationale**: a character's own inventory snapshot cannot be changed by
  another character; it is the smallest unit of truth the game gives us.
- **Alternatives consulted**: the API error log confirms concurrent bank
  traffic is normal (withdrawals during gathering passes); no upstream
  "deposited items" field is needed because the snapshot delta carries it.

## R5. Crafted-item chunks

- **Finding**: when the chunk's item is the pass's product, the pass gathers
  raw materials and auto-sizes the craft to the bag (`ProductionService.work`
  with `CraftSpec`).
- **Decision**: cap the crafts at the chunk's remaining product units, and
  size one batch so the materials stay under the unload threshold
  (`crafts = min(remaining, (target − occupied) / perCraft)`); craft from the
  bag, then bank. When the bag leaves no room for one craft, bank and end the
  pass (the next pass starts on an empty bag).
- **Rationale**: the materials never trigger a mid-run bank, so the batch is
  craftable and exactly attributable; a chunk needing more than a batch spans
  passes, as today.
- **Alternatives considered**: `ProductionService.craftFromBank` (rejected:
  it withdraws and deposits internally, so the crafted count is not
  observable for progress); capping only the raw gather (rejected in the
  clarification: the produced item is the chunk's item).

## R6. Completion and ledger semantics

- **Finding**: `InterCharacterBus.banked` completes a chunk when
  `banked >= quantity` and adds the reported units to the need ledger.
- **Decision**: report clamped units (`min(delivered, remaining)`); the ledger
  never counts more than the need. Over-delivered units from the final action
  stay in the bank as shared stock and are picked up by the requester's next
  reconcile.
- **Rationale**: keeps `banked <= quantity`, the label capped, and the
  `progress()` advancement truthful.
