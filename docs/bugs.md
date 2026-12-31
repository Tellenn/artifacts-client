# Bug log

One entry per bug, newest first. The rule (see AGENTS.md): a bug fix lands
with its entry here **and** a unit or integration test that would have
caught it. Entry format: symptom, root cause, fix, regression test. Entries
marked **OPEN** are captured (the API error log, `api_errors`) but not fixed
yet.

## 2026-12-31 — A frozen snapshot spun "already at the destination" and "monster not found" for days

- **Symptom:** `api_errors` holds **34 × 490 "The character is already at
  the destination."** on `my/Cloud/action/move` since 2026-12-11 — every
  body `{"x":4,"y":1}`, the bank tile of map 334 (one Dec 22 move targeted
  the `flying_snake` tile instead) — and **252 × 598 "Monster not found on
  this map."** on `my/Cloud/action/fight` since 2026-12-10, nearly all
  Cloud (the fighter: the only lane that banks mid-pass then re-fights on
  a specific tile). The 598s come in bursts of exactly 4 fights within
  ~2 s, repeating every ~30 min: Dec 26-27 alone logged 120 fights + 16
  moves in 48 h with no successful action in between (the interleaved
  food withdrawals failed too). The Dec 22 cross-layer 595 and the Dec 30
  stale-layer 596 fixed two other faces of the same drift; these two
  refusals kept failing every pass because no path ever re-read the
  character.
- **Root cause:** one frozen snapshot, two refusals that never heal it.
  The snapshot store only refreshes on **successful** action responses —
  a refused one updates nothing — and `CharactersApi.get` serves the
  cached state without ever re-fetching, so once Cloud's real position
  drifted from it (manual play, a group-up's gear trip parking him at the
  bank while his task pass held "on the monster tile"), every pass
  re-planned from the same lie:
  1. a move to a tile he already stood on (`moveTo`'s already-there
     check compares the **snapshot**) answered 490 — the game's own
     position report, the purest drift signal there is — which
     `reroutedOnDrift` did not know (`MOVE_DRIFT_REFUSALS` was
     {595, 596}), so it failed the pass and refreshed nothing;
  2. a fight on the tile the snapshot claimed answered 598 (the fight
     action carries no monster code — the game fights whatever lives on
     the character's **real** map), and the despawn recovery re-walked
     through `moveToNearest`, a no-op on the same stale state, up to
     `MAX_MONSTER_MISSES` (3) + the final throw: the observed bursts of
     four, then a 10-minute retry reading the same frozen snapshot.
- **Fix:** the refusals are now treated as the position oracle they are,
  at three seams.
  1. `MovementService.reroutedOnDrift` covers **490**: the live re-read
     (which also repairs the store) ends the move when it confirms the
     character stands on the destination; a 490 the re-read contradicts
     re-plans once like 595/596, and one confirmed without drift still
     fails loudly.
  2. `CombatService.fightAt(character, standing)` — the fight seam now
     used by the task cycle, the roam grind (`grindAt`, `fightOnce`) and
     the event lane — answers a 598 with one live re-read: a position
     that drifted is re-walked to the tile and the fight retried; a 598
     confirmed from the tile itself propagates as the genuine despawn the
     task cycle already handles (bounded re-walks) and the grind lane's
     chunk backoff expects. The gathering twin (598 "Resource not found
     on this map") keeps no seam of its own — the TTL below is what
     breaks its freeze.
  3. `CharacterSnapshots.get(name, maxAge)` — the store stamps every
     snapshot, and `CharactersApi.get` re-fetches one older than ten
     minutes. Healthy passes never pay it (their actions keep the store
     seconds-fresh); the frozen state cannot outlive one TTL window.
- **Regression tests:** `MovementServiceTest` "a move refused because
  the character already stands at the destination returns the live
  position" (the mock now mirrors the game's 490 rule); `CombatServiceTest`
  "a fight refused because the snapshot went stale re-reads the
  character, re-walks and refights" and "a fight the live read confirms
  from the tile is a genuine despawn and propagates";
  `CharacterSnapshotStoreTest` "a snapshot past its maximum age reads as
  stale while the state is kept"; the two `fightTask` scenarios re-pinned
  to the `fightAt` seam.

## 2026-12-30 — A same-layer move without a map id landed on a blocked tile of the live layer (596)

- **Symptom:** `api_errors` holds two identical failures — Dec 28 09:14 and
  Dec 30 08:45 UTC — of `POST my/Tellenn/action/move` with body
  `{"x":2,"y":0}` (no `map_id`) answered by `596 "The map is blocked and
  cannot be accessed."`. The intended destination — the nearest
  `copper_rocks` tile, map 277 at (2,0) **overworld** — is standard access
  (verified live via `GET /maps/id/277`); the MINER pass failed on the spot
  and Tellenn then stayed idle for over an hour: every 10-minute retry
  re-planned from the same stale snapshot and no action succeeded after
  08:44:49 (his last recorded cooldown).
- **Root cause:** `MovementService.walk` omitted the destination's `map_id`
  whenever the character snapshot's layer matched the tile's — but the game
  resolves a layer-less move against the character's **live** layer
  (`DestinationSchema {x, y, map_id?}`, verified against the live
  `/openapi.json`). Tellenn had been played manually into the gold mine
  (map 83, (5,-4) **underground**) while the pass held a snapshot fetched
  27 minutes earlier — the app spent 08:18→08:45 wedged in the interrupt-spin
  storm (the "audit refactor dropped the interrupt backoff" entry below). The bare `(2,0)` therefore resolved on the
  underground layer, whose (2,0) is the blocked "Empty" tile map 278 → 596.
  The retry never healed: a refused move refreshes nothing, and the next
  pass reads the same stale snapshot. This is the sibling of the 2026-12-22
  cross-layer 595: that fix taught routes to cross grids through
  transitions but kept the same-layer omission that bit here.
- **Fix:** two parts, both in `MovementService`.
  1. `walk` **always sends `map_id`** — the destination `GameMap` is at
     hand, and pinning it makes the request unambiguous regardless of
     snapshot freshness (a stale snapshot then surfaces as the game's
     truthful 595 "no path", not a silent retarget onto another layer).
  2. `moveTo`/`travelTo` recover from drift: a move refused with 595/596
     re-reads the character live (`CharactersApi.refresh` — a new read that
     bypasses and refreshes the snapshot store) and re-plans once from the
     real position; a refusal from a position that did not drift, or a
     second refusal, fails loudly (a genuinely unreachable destination).
- **Regression tests:** `MovementServiceTest` "a move refused because the
  snapshot went stale re-reads the character and re-routes" — the exact
  production shape: a snapshot claiming overworld, a live state in the
  mine, the blocked underground twin of the destination coordinates in the
  fixture, and the mock mirroring the game's refusal rules (blocked → 596,
  cross-grid from the live position → 595); "a refusal from a position that
  did not drift fails loudly after one re-read" pins the no-drift rethrow;
  "moveToNearest picks the nearest same-layer tile and moves by its map id"
  and the ~30 updated body assertions pin that every move carries its
  `map_id`.

## 2026-12-30 — **OPEN**: a claimed chunk produced no action, no error and no completion for 38 minutes

- **Symptom:** in the Dec 30 08:18 UTC run, Tellenn's passes logged
  `Tellenn works Renoir's chunk: 0/58 ×"iron_ore" banked, 58 left after
  what it carries.` at 09:09:42 and `0/38 ×"iron_ore"` at 09:47:29 — and
  then nothing: no move, no gather, no `api_errors` entry, no pass-failed
  WARN, no chunk completion, while no action at all succeeded on the
  character between 08:44:49 and at least 09:50. The 09:09 pass was still
  inside its chunk work ~38 minutes later (the next claim log is a
  *different*, re-queued chunk).
- **What is known:** the stall sits between PoolServe's "works … chunk" log
  and `ProductionService.gather`'s first move. Candidates: starvation of
  the shared lane evaluations (the storm below was still saturating the
  dispatchers — its fix was not deployed to that container), the
  rate-limit pacer parking reads mid-pass, or a wait that never times out.
  The interrupt-spin fix may already have cured it: the storm is the only
  observed cause of tens-of-minutes stalls in that window.
- **Next step:** redeploy with the current fixes and watch one such pass
  end-to-end (a claimed chunk must either act or fail within a pass); if it
  still stalls, add timing around `nearestTile`/`gather` to catch the park.

## 2026-12-30 — The audit refactor dropped the interrupt backoff delay: a repeating interrupt spun the loop at full speed

- **Symptom:** `./mvnw test` crashed mid-suite — the surefire fork was killed
  (exit 137) inside `JobEngineTest` after `JobEngine` logged "pass interrupted
  (material_request) … times in a row with no progress, waiting 8s before the
  next pass." tens of millions of times: 37.6 M passes in ~17 minutes, a
  9 GB log file, and every test class ordered after `engine` (BankServiceTest
  included) never ran. The same spin is visible in the production logs of the
  08:18 UTC run — the same line repeated dozens of times within the same
  millisecond ("Renoir is ready for the group-up" ×60 in 85 ms, "Event gate"
  ×30 in 40 ms) — and the hammering likely explains that run's 429 on
  `GET my/characters`: every unthrottled pass re-walks the whole ladder,
  quota included.
- **Root cause:** commit 39b5b84 ("Make the implicit lane architecture
  explicit", audit Phase 1) rewrote the interrupt branch's log arguments
  (`interrupted.reason` → `interrupted.reason.wire`) and, in the same hunk,
  accidentally deleted the `delay(wait)` after the "waiting …" log. The
  backoff was still computed and logged, but never awaited.
- **Fix:** restore `delay(wait)` in the interrupt branch of
  `JobEngine.loop`.
- **Regression test:** already pinned — `JobEngineTest` "an interrupt
  repeating without progress backs off instead of spinning" (6 passes by
  t=14s; its own comment warns "an unthrottled loop would have run thousands
  of passes (and of API calls)"). It is the test that hung.

## 2026-12-30 — A 404 "Item not found." withdrawal failed the whole pass instead of re-deciding

- **Symptom:** in the 08:18 UTC run, Cloud (FIGHTER) and Renoir (CRAFTER)
  both dressed for the same "king_slime" group-up and both chose the bank's
  single `mushstaff` (08:18:10 and 08:18:16). Renoir's bank trip completed
  first (08:19:16, "ready for the group-up") and took the last copy; Cloud's
  withdrawal a hundred seconds later answered `HTTP 404 (404): Item not
  found.` on `POST my/Cloud/action/bank/withdraw/item`
  (`[{"code":"mushstaff","quantity":1}]`), the exception failed the pass and
  `JobEngine` idled Cloud for the 10-minute retry — the boss rendezvous
  waited (the fight still won, 10 minutes late). The same signature recurs in
  earlier runs (Dec 27: `mushmush_wizard_hat` ×9 and `cooked_wolf_meat` ×6 on
  Cloud; Dec 28: Aerith's `nettle_leaf`/`egg`/`sap`), each one a lost stock
  race costing a pass plus the retry delay.
- **Root cause:** `BankService.withdrawItems` mapped only 478 ("Missing
  required item(s)." — the bank still holds *some* of the code) to
  `BankStockShortfall`, the signal callers like
  `TaskGearService.equipChoice` use to re-decide once on the resynced stock.
  But when another character takes the **last** copy, the bank holds none of
  the code and the game answers **404 "Item not found."** instead — unmapped,
  it escaped as a raw `GameApiException`, failed the pass and idled the
  character. The 2026-12-14 fix below covered only the 478 half of the race.
- **Fix:** `withdrawItems` maps 404 to `BankStockShortfall` too
  (`ITEM_NOT_FOUND_STATUS` in GameError.kt). Every bank withdrawal derives
  its codes from the bank state, so a 404 there is a vanished stock, never a
  phantom code; the already-resynced state lets each caller recover — the
  gear pass re-ranks on the fresh stock (or keeps what is worn), and the
  best-effort travel-stock top-up swallows it as it already does 478.
- **Regression test:** `BankServiceTest` "a 404 item-not-found withdrawal is
  a bank stock shortfall, not a failed pass" (fixture mirrors the live
  payload).

## 2026-12-28 — Task coins were spent at the tasks trader, buying the very materials the coins exist for

- **Symptom:** the bank's `tasks_coin` stock kept draining while no task-master
  exchange ever ran. The live catalog shows why it hurt twice over: the
  `tasks_trader` merchant sells each task material (`magical_cure` ×8,
  `jasper_crystal` ×8, `astralyte_crystal` ×12, `prime_fabric` ×14 — pinned
  from `/npcs/items?currency=tasks_coin`), and those materials gate the
  crew's level-25+ gear recipes.
- **Root cause:** `MerchantService.offers` treated any listing currency as
  payable, and `stock` counted the bank's task coins, so
  `CraftProgressionService.buyFromMerchant` (the rare-gear material nobody
  gathers) resolved the tasks trader as the cheapest seller and withdrew the
  coins to pay — an automatic path spending the account's rarest currency on
  exactly the items the task-master exchange should hand out for 6 coins.
- **Fix (the owner's doctrine, 2026-12):** task coins are never a merchant
  currency. `MerchantService.offers` drops tasks-coin listings (they stay
  invisible to `offerFor`, `offer`, and every automatic or manual buy path)
  and `buy` hard-refuses one. The coins' only spend is
  `TaskExchangeService.exchangeAfterTask`: Cloud — and only Cloud — right
  after a task he completed, when the bank holds 16+ coins (6 for the
  exchange plus a 10-coin redraw margin), withdraws 6, walks to the monsters
  tasks master, exchanges, uses a gold-shaped reward on the spot (an item
  whose effect is `gold`, e.g. `small_bag_of_gold`/`bag_of_gold`) and banks
  the rare ones — so the rare materials now enter through the exchange, not
  the trader.
- **Regression tests:** `CraftProgressionServiceTest` "a task-coin trader is
  invisible - the rare craft waits for banked task materials" (no `npc/buy`,
  no coin withdrawal; the banked material still feeds the craft),
  `TaskManagementServiceTest` "Cloud trades six banked coins for a random
  reward after a completed task", "the exchange waits for the redraw margin
  before spending coins", "a rare exchange reward is banked, never used", and
  `TaskExchangeServiceTest` (Cloud-only gate, margin gate, withdrawal race).

## 2026-12-28 — Renoir recycled gear that had cost a task material, burning the coins it was paid for

- **Symptom:** banked equipment whose recipe needs `magical_cure` (the
  level-25+ weapons, armor and jewelry — 29 recipes upstream, all
  `recyclable: true`) disappeared from the bank into recycling materials,
  throwing away the task coins the piece cost.
- **Root cause:** every recycling path decided on level alone.
  `CraftProgressionService.recycleObsoleteGear` recycled any crafted
  equipment more than ten levels below the craft level, the craft-and-recycle
  grind (`CraftPlanner.grindChoices`) ranked task-material recipes like any
  other (they even look cheap once the bank holds the material), and
  `AchievementWorker.recycle` picked the lowest-level recyclable bank item —
  none of them asked what the piece had cost.
- **Fix (the owner's doctrine, 2026-12):** an item whose recipe chain needs a
  task-only material (subtype `task`) is equipment for the crew, never
  scrap. `CraftPlanner.requiresRareMaterial` is the single (now public,
  process-memoized) answer: the bank cleanup skips such pieces, the grind
  never ranks them (so they are never crafted for XP and recycled), the
  achievement recycler never picks them, and — same doctrine — the
  temporary-merchant sell lane (`MerchantTradingService.unusedSellableAt`)
  never sells them. They are still crafted for the gear stock (one per pass)
  when the bank already holds the material.
- **Regression tests:** `CraftProgressionServiceTest` "obsolete gear that
  cost a task material is kept, plain obsolete gear is not" and "the grind
  never crafts and recycles a rare recipe, even one the bank can pay for",
  `CraftPlannerTest` "grind choices never rank a task-material recipe",
  `AchievementWorkerTest` "recycling picks a plain leftover, never a piece
  that cost a task material", `WorldEventPriorityTest` "a merchant event
  never sells gear that cost a task material".

## 2026-12-28 — A group-up left a participant marked ready at the bank, so the leader waited forever

- **Symptom:** a group-up call never fought: the leader kept waiting for a
  participant that never came back to the boss tile, and the call expired
  after its 30-minute TTL (first captured 2026-12-08, then OPEN).
- **Root cause:** `GroupUpService.prepare` calls
  `TaskGearService.equipFightGear`, which (when the bank holds an upgrade)
  travels to the nearest bank to withdraw, equip and deposit — and ends the
  trip there. Ready was then marked without re-traveling to the call tile,
  and the leader's map verification could never pass.
- **Fix:** `prepare` returns with `MovementService.moveTo` after gearing and
  marks ready only once actually back on the call tile. `moveTo`, not the
  raid's `travelTo`: a bank on the boss's own map is the same-map case, where
  `travelTo`'s planner sees "already there" and stays put. A return leg still
  mid-way just retries on the participant's next pass.
- **Regression test:** `GroupUpServiceTest` "a participant left at the bank
  by gearing travels back before ready" — gearing parks the participant at
  the bank and the live snapshots follow, so the leader's verification sees
  the truth: the old code never walked back (no move request) and never
  fought.

## 2026-12-28 — The crafter stuck for days in a 483 equip-refusal loop at 1/540 HP

- **Symptom:** Renoir (CRAFTER) had been idle for 5 days at 1/540 HP. Every
  ~10 minutes its pass failed with `POST /my/Renoir/action/equip` body
  `[{"code":"wolf_ears","slot":"helmet"}]` → `483 "The character does not have
  enough HP to unequip this item."` (223 occurrences since 2026-12-23). The
  pass never reached any recovery path: `CrafterJob.pass` →
  `equipWisdomGear` failed first, `JobEngine` published an ERROR objective and
  retried forever — bank the withdrawn hat, withdraw it again, fail to equip.
- **Root cause:** the game refuses to unequip an HP-granting item while
  current HP is at or below the HP that item grants (removing it would drop
  the character to ≤ 0 HP). `TaskGearService.equipChoice` geared up before any
  healing could happen, and had no handling for the 483, so a wounded
  character could never swap gear — the gear-up step itself blocked the only
  path that would have healed it.
- **Fix:** `equipChoice` (the seam behind `equipWisdomGear` /
  `equipCombatGear` / `equipFightGear`) now recovers to full via
  `CombatService.recover` **before the bank trip** whenever the character is
  wounded and a change is planned, and defensively catches a 483 around the
  equip — one recovery, one retry, a second refusal propagates. Full-HP
  characters and empty gear choices are untouched: no extra API calls.
- **Regression tests:** `TaskGearServiceTest` "a wounded character is
  recovered to full before the gear swap bank trip", "a full-HP character
  gears up without any recovery call", "a wounded character with nothing to
  equip does not recover either", "an equip refused for missing HP is
  recovered and retried once", "an equip refused for missing HP twice in a
  row fails the pass".

## 2026-12-28 — The potion-stock restock planned potions the crew could never supply, deadlocking the crew

- **Symptom:** two OPEN work chunks (`maple_sap` ×20 and `glowstem_leaf` ×20,
  goal "antidote") sat in the shared pool that no crew member could serve:
  `maple_sap` needs woodcutting 40 (or a woodcutting-40 craft) with best crew
  28 (Kepo), `glowstem_leaf` drops from `glowstem` (alchemy 40) with best
  alchemy 30 (Aerith), and `strangold_bar`'s own material `strange_ore` only
  drops from `strange_rocks`, an event-only resource with zero tiles in the
  world. Aerith (ALCHEMIST_COOK, alchemy 30 — she meets the antidote's own
  level gate) idled waiting for materials while Kepo idled because those
  chunks were the only open work. The 2026-12-22 rate-limit incident already
  named this root cause; its backoff fixed the spin, not the planning.
- **Root cause:** `ConsumableStockService.restockPotions` (via
  `PotionStockPlanner.next`) selected a restock on the alchemist's craft level
  alone, never asking whether anyone could actually *supply* the recipe's
  materials. The brew then delegated its shortfalls to the crew in chunks
  (`CraftProgressionService`), which stayed OPEN until expiry because no
  gatherer's level covered the resources — a restock nobody can serve,
  re-queued every pass.
- **Fix:** the restock choice is gated on servability.
  `PotionStockPlanner.next` takes a `canAcquire` predicate (asked only of
  kinds under their trigger); `restockPotions` takes the crew (fetched by
  `AlchemistCookJob` like `CrafterJob`) and resolves each craftable kind's
  material closure: a material is servable when the bank pays for at least one
  craft of it, a crew member's gathering level covers its resource on a live
  tile of the local world graph (in-memory scan — an event resource with no
  tiles is not servable), a crew member covers its craft recipe with servable
  sub-materials one level deep, or a monster drops it (the fighter's lane). A
  gated-out kind is logged with the blocking material and reason (e.g.
  `"maple_sap" needs woodcutting 40 (best crew 28) and the bank cannot pay`),
  never attempted, and enters no hysteresis; with every kind gated out the
  alchemist falls through to her leveling flow.
  `MaterialCostEstimator.droppedByMonster` became public for the gate.
- **Regression tests:** `PotionStockPlannerTest` "an unacquirable potion is
  skipped for the next servable one", "canAcquire is only asked of kinds under
  their trigger", "without a canAcquire gate the old selection stands";
  `ConsumableStockServiceTest` "a potion whose materials the crew cannot serve
  is never attempted" (also pins that the skip enters no hysteresis), "a
  potion the crew can serve brews exactly as before the gate", "a material
  the bank fully covers is servable even when nobody can produce it", "a
  resource with no tiles in the world is not servable at any crew level", "a
  monster-dropped material is servable without any gathering level".

## 2026-12-28 — An event-only resource's closed window locked the miner into a fatal retry loop

- **Symptom:** Tellenn (MINER, mining 35) failed every pass (~10 min) with
  `Erreur : The world exposes no tiles (content_code=strange_rocks); cannot
  move.` He held a LOCKED chunk of `strangold_bar` (goal "antidote") whose
  recipe needs `strange_ore` — dropped only by `strange_rocks`, a resource of
  the "Strange Apparition" event (~1-hour windows, the last ended
  2026-12-27T12:18). With zero `strange_rocks` tiles in the world,
  `serveChunk → serveCrafts → nearestTile` threw; the chunk's lock persists
  across passes, so JobEngine published the ERROR objective and retried the
  identical failure forever — no mining, leveling or hunting ever ran.
- **Root cause:** `MovementService.nearestTile` failed with a bare
  `IllegalStateException` on an empty tile list, and `ResourceProduction`
  treated it like any planning bug: the exception escaped the pass, the chunk
  stayed locked, and nothing remembered that the resource was unobtainable —
  so every pass re-attempted the same claim→fail cycle. An event-only
  resource between windows is a *temporary* world fact, not a bug.
- **Fix:** `nearestTile` throws a typed `NoContentTilesException` (same
  message, still an `IllegalStateException`). `ResourceProduction` defers
  chunk work whose needed resource (the item's dropper, or any recipe
  material's dropper for a crafted chunk) has no tiles: it banks what the pass
  already gathered, releases the lock (progress kept, chunk OPEN for its
  TTL), remembers the resource in an in-memory set cleared only by restart,
  and returns false so the pass falls through to its other lanes. Claiming
  skips chunks needing a remembered resource (no claim→release churn), and
  the leveling lane skips recipes needing one, falling back to the default
  gather and the next-best recipe.
- **Regression tests:** `MovementServiceTest` "a content code with no tiles in
  the world fails with the typed no-tiles failure"; `ResourceProductionTest`
  "a locked chunk whose event resource vanished is released and deferred, not
  fatal", "a later pass does not re-claim a deferred chunk while its resource
  is still missing", "a crafted chunk whose materials all have tiles is
  served as before", "a leveling craft whose material's resource has no tiles
  is skipped, not fatal".

## 2026-12-22 — The hourly API quota drained in ~20 minutes from a no-progress cook loop

- **Symptom:** around 13:43 UTC every game call began failing with
  `Rate limit exceeded: 2000 per 1 hour` (429): `/report/characters` answered
  500, `my/characters` and `my/bank/items` were parked for 5 minutes at a time,
  and the same happened again after each reset. Prometheus showed the
  `my/bank` route (which folds `/my/bank` and `/my/bank/items`) at **1,896
  successful calls in the app's first hour**, ~90% of the whole quota, while
  every other route stayed in the tens. `api_errors` logged 228 429s that day
  (887 all-time).
- **Root cause:** two compounding holes.
  1. Aerith's `ALCHEMIST_COOK` pass requested antidote materials
     (`maple_sap`, `glowstem_leaf`) the crew cannot produce (needs
     woodcutting 40, has 3; needs alchemy 40, has 30). `PassInterrupted` is
     deliberately not a failure, so `JobEngine` started the next pass with no
     delay, and the same unsolvable request came back every ~1.6 s (947 passes
     in 25 minutes), forever.
  2. Every one of those passes did live bank reads:
     `CraftProgressionService.expandBankWhenNearlyFull` read `GET my/bank` for
     the bank shape, and `RecyclingService.plan` read it again per recyclable
     candidate. `my/bank` is "free" (no cooldown) but still counts against the
     hourly quota, so the loop burned ~2,000 calls per hour.
- **Fix:** `JobEngine` backs off on repeated identical interrupts: after two
  free ones the wait doubles from 2 s up to a 1-minute cap, and any pass that
  makes progress resets the streak. `BankService.shape()` caches the bank
  shape (slots, expansions, next cost) for 10 minutes instead of reading it
  per pass, and is invalidated right after an expansion purchase;
  `RecyclingService.plan` takes the caller's local `bank.gold()` instead of
  reading the bank.
- **Regression tests:** `JobEngineTest` "an interrupt repeating without
  progress backs off instead of spinning" and "a pass that makes progress
  resets the interrupt backoff"; `BankServiceTest` "the bank shape is cached
  instead of read on every pass" and "buying an expansion invalidates the
  cached bank shape".

## 2026-12-22 — The miner sent one cross-layer move and got 595 every pass

- **Symptom:** Tellenn (MINER, mining 30) failed a pass every ~10 minutes for
  hours with `POST my/Tellenn/action/move {"x":5,"y":-4,"map_id":83}` →
  `595 No path available to the destination map.`, the report showing
  `Erreur : HTTP 595`: he never mined nor levelled.
- **Root cause:** `MovementService.moveTo` executed a raw `walk`: for a
  destination on another layer it sent one move with `map_id`. But a move is
  A*-pathed within one walkable grid, and transitions are the only links
  between grids (official docs). The target, a `gold_rocks` mine (map 83,
  underground), sits in grid 1 while Tellenn stood on the overworld grid 0,
  the two linked only by the mine entrance at (5,-3) (maps 133 ↔ 134). He
  targeted it because mining 30 made `copper_bar` XP-dead, so
  `ResourceProduction` levelled through `gold_bar` (mining 30, 10
  `gold_ore`); `gold_ore` only drops from `gold_rocks`, whose two tiles are
  both underground, so `nearestTile` had no same-layer candidate and returned
  the nearest underground one.
- **Fix:** `moveTo` plans a route (`travelOnFoot`) when both tiles are known
  to the world graph and sit in different grids: walk to the nearest
  entrance, transition, walk the rest. Same-grid moves and tiles unknown to
  the graph keep the direct walk.
- **Regression test:** `MovementServiceTest` "moveTo routes through the
  transition instead of a cross-layer move" (an overworld character reaches
  an underground tile through the entrance: move, transition, move, and no
  move ever carries a `map_id`).

## 2026-12-22 — A fighter kept withdrawing and failing to eat food above its level (496 loop)

- **Symptom:** Renoir's `POST /my/Renoir/action/use` failed with
  `496 "Condition not met (level gt 19)"` 319 times between 2026-12-17 and
  2026-12-22, about once every 11 minutes: the fighter pass never made progress
  and kept retrying.
- **Root cause:** `ConsumableStockService.provisionFood` picked the bank's
  highest-heal food without looking at the item's use conditions, so it
  withdrew `cooked_porkchop` (level 20, `level gt 19`) for a character below
  level 20. `CombatService.recover` then tried to eat it on every pass; the 496
  propagated as a pass failure and the retry loop restarted. A carried unusable
  stack also counted as "has food", so provisioning never fetched anything
  usable.
- **Fix:** item use conditions are evaluated against the character snapshot by
  the shared `conditionsMet` (`level` and `gold` read the character's own
  stats, any other code the carried quantity); provisioning only withdraws
  food it can use and only counts usable carried food; recovery skips unusable
  food and falls back to resting when the game still refuses a use with 496.
- **Regression tests:** `ConsumableStockServiceTest` "food above the fighter's
  level is never withdrawn", "the best food the fighter can use wins over a
  stronger one it cannot", "carrying only food it cannot use, the fighter still
  takes usable food"; `CombatServiceTest` "food above the character's level is
  left in the bag and the rest heals", "a food the game still refuses with 496
  falls back to rest".

## 2026-12-21 — A gate refusal blacklisted a killable monster until restart

- **Symptom:** Cloud never fought `flying_snake` again in the chunk lane even
  though the front-end simulation wins 100% with his gear (and the server's own
  `/simulation/local` returned 200/200 wins). An OPEN `flying_wing` chunk
  (4×, for `mushmush_jacket`) sat in the work queue while Cloud ran pig-task
  passes. The app process had not restarted since 2026-12-18 16:30.
- **Root cause:** three compounding holes.
  1. `CombatChunkWork` kept a permanent in-memory `unservable` set: any
     `IllegalStateException` (the simulation gate's `checkNotNull` included)
     excluded that item for that character **until restart**. One unlucky
     sample was therefore a life sentence.
  2. The gate ran 30 unseeded battles against a 90% threshold
     (`RoamingCombatService`). At a true 90% win rate that sample fails 35% of
     the time (15% at 93%): pure noise. The 12-18 logs show the same snake
     refused at 86.67%, accepted at 93.33%, refused again at 76.67%.
  3. The roam gate ignored equipped utility potions (`potions = emptyList()`),
     unlike `/simulation/local` and the task gate, so the same character and
     loadout could win in the front-end and lose in the runtime.
- **Fix:** the failed-item backoff is now time-based (30 minutes, clock
  injectable for tests) instead of permanent; the roam gate resolves the
  equipped utility potions and runs 200 battles instead of 30. *(The
  200-battle half of this fix was retired on 2026-12-31, when the gate
  doctrine became certain-wins-only — `simulation/SimGate`, 100% over 30
  everywhere: at a 100% threshold the sampling noise below is one-sided and
  can only refuse, which is the doctrine's own answer.)*
- **Regression tests:** `FighterJobTest` "a failed chunk backs off, then is
  retried after the backoff"; `RoamingCombatServiceTest` "the roam gate fights
  with the equipped potions, like the simulation endpoint".

## 2026-12-18 — A failed pass showed "Au repos" for its whole retry wait, hiding the cause

- **Symptom:** a character whose pass failed (e.g. the full-bag 497) showed
  `Au repos` in the report for the entire 10-minute retry; the cause was only
  in the logs and `api_errors`.
- **Root cause:** the objective tracker had no failure entry. The pass cleared
  its `JOB` label in a `finally`, `JobEngine` slept the retry delay, and the
  read side fell back to `IDLE`.
- **Fix:** `ObjectiveKind.ERROR`, a fallback ranked just above `IDLE`: the job
  engine's failed pass and a failed manual order publish `Erreur : <cause>`
  through `causeOf` (an API refusal keeps its HTTP status, code and message),
  and publishing any other objective drops it so a stale error never lingers.
- **Regression tests:** `JobEngineTest` "a failed pass shows its error instead
  of the idle label, and the retry clears it"; `ObjectiveServiceTest` "an
  error replaces the idle fallback until another objective is published";
  `ManualTaskServiceTest` "a failed order publishes its cause instead of
  leaving the character idle".

## 2026-12-18 - Aerith cooked banked piles one unit at a time

- **Symptom:** with big piles in the bank (thousands of units), the cook
  drained a recipe 1 by 1: every unit was its own craft action and its own
  bank → workshop → bank round trip, so a pile never seemed to shrink.
- **Root cause:** `AlchemistCookJob.levelCraft` looped `LEVEL_CYCLES` (5)
  calls of `MaterialCrafter.craft(..., quantity = 1)`; the material ladder
  accepts a quantity but the cook never asked for more than one.
- **Fix:** one batched craft sized by the bank coverage of the recipe (the
  minimum over its materials of stock / per-craft cost) and by what one
  bagful carries at `InventoryFill`'s 80% unload threshold, so a pile drains
  in one round trip. A recipe the bank cannot pay for at all is still
  attempted once (alchemy acquires its materials).
- **Regression test:** `StarterJobsTest` "the alchemist-cook cooks banked
  ingredients only cooking uses before anything else" (3 banked chickens →
  one craft of 3) and "the cook rotates every payable recipe instead of
  repeating the first" (each pile cooked in one bag-sized batch).

## 2026-12-18 - Aerith kept harvesting sunflowers with 7000 in the bank

- **Symptom:** the alchemist looped at the sunflower field although the bank
  held 7000 sunflowers and potions or food could be brewed; piles of fish and
  raw chicken stayed uncooked.
- **Root cause:** three holes in her pass choice. (1)
  `CraftPlanner.grindChoices` priced every material at its acquisition cost
  through `MaterialCostEstimator`, blind to banked stock, so a bank-paid
  recipe could lose the ranking. (2) `AlchemistCookJob`'s last branch was an
  unconditional raw gather (`ResourceProduction` with `product = null` skips
  the refinement and leveling paths), with no bank check. (3) The food
  reserve waited on `FoodStockPlanner.TARGET`, so at target the quick cook
  worked only one recipe.
- **Fix:** `MaterialCostEstimator.secondsPerUnit(code, stock)` prices a
  banked unit as a 1 s withdrawal; `AlchemistLevelPlanner.consumableUnits`
  derives how much her craftable recipes can consume; `ResourceProduction.pass`
  takes a `gatherDefault` guard and reports whether it worked; a blocked pass
  runs one task; the food target is removed and `AlchemistCookJob` rotates
  every bank-paid recipe (`CookRotation`).
- **Regression test:** `StarterJobsTest` "the alchemist does not gather what
  the bank covers - one task pass when she cannot fish", "the alchemist brews a bankable
  potion and never gathers in that pass" and "the cook rotates every payable
  recipe instead of repeating the first"; `CraftPlannerTest` "a recipe the
  bank can pay ranks before one that must be acquired"; `CookRotationTest`.

## 2026-12-18 — Gear scores ranked a losing weapon above the one that wins every fight

- **Symptom:** the gear plan against a wolf kept `iron_dagger` (score 50)
  over `iron_sword` (score 31), yet the battle simulator wins 1000/1000
  fights with the sword and 0/1000 with the dagger.
- **Root cause:** `GearScoring.combatAgainst` added `critical_strike` to the
  score as if each point of crit were one point of damage. Crit is a % chance
  for a ×1.5 hit (official docs, Combat & Stats), i.e. a multiplier on the
  damage actually dealt: 35 crit is worth +17.5 % damage, not +35.
- **Fix:** crit is folded in as the expected-damage multiplier
  (`damage × (1 + crit/200)`) on the resistance-scaled damaging effects;
  defensive and utility effects stay flat.
- **Regression test:** `GearScoringTest` "crit multiplies the damage instead
  of adding to it" (the iron sword now outranks the iron dagger against a
  wolf) and "crit is a multiplier, not a flat bonus".

## 2026-12-18 — Running a simulation crashed the page when the backend predated the loadout echo

- **Symptom:** on `/simulation` (artifacts-front), pressing `Simuler`
  replaced the page with Next.js's "This page couldn't load" error page; the
  console showed `Cannot read properties of undefined (reading 'slots')`.
- **Root cause:** `SimulationResult` rendered `view.loadout.slots`
  unconditionally. `loadout` was added to `POST /simulation/local` by spec 003,
  so a backend instance started before that change answers without it and the
  render throws inside the client component.
- **Fix:** the result guards the optional blocks (`loadout`, `sampleBattle.log`,
  `drops`) and shows an explicit "Stuff simulé indisponible" note instead of
  crashing; restarting the backend restores the full echo.
- **Regression test:** `artifacts-front/e2e/simulation.spec.ts` "une réponse
  sans loadout (backend plus ancien) ne fait pas tomber la page" (the mock
  backend serves the pre-003 shape via `/__control`), plus the normal-run test
  asserting the loadout list.

## 2026-12-18 — The gear plan named one artifact as best in several slots

- **Symptom:** `POST /simulation/gear-plan` with two copies of one artifact in
  the bank listed that artifact as `best` in two (or three) artifact slots: an
  illegal loadout, since the game's three artifact slots must each hold a
  different artifact.
- **Root cause:** `GearPlanService` consumed bank stock greedily
  (`stock - used`) but artifact uniqueness is per character, not per stock: a
  quantity of 2 passed the check twice (and a worn copy could be planned into
  another slot).
- **Fix:** a unique item type (`GearLoadout.isUnique`, artifacts) is claimed at
  most once per plan, and an artifact worn in any artifact slot counts as
  taken.
- **Regression test:** `GearPlanServiceTest` "three artifact slots never reuse
  one artifact even with stock" and "a worn artifact is not planned for another
  slot".

## 2026-12-18 — A 17-unit chunk cost a whole bag and read `0/17` while its ore sat in the bag

- **Symptom:** Renoir showed `Je récolte iron_ore pour Renoir (0/17)` while
  already carrying 41 `iron_ore`, and kept gathering a whole bag for the
  17-unit need.
- **Root cause:** two holes in the chunk-serving path.
  `ResourceProduction.serveChunk` ran a full `ProductionService.work` pass
  (gather to the bag's 80% unload threshold) and never consulted the chunk's
  remaining need; and the objective label read only `chunk.banked`, which
  moves after the bank trip. Progress was also a shared bank delta
  (before/after), which a concurrent withdrawal of the same item can cancel.
- **Fix:** the serving pass is bounded by `quantity − banked − carried`
  (carried units count first; a covered chunk banks without gathering), and
  delivery is reported from the character's own snapshots
  (`ChunkDelivery`): a carried-units drop on a deposit is the delivered
  amount, clamped to the need, and it keeps the chunk's display-only
  `carried` field current. The objective and queue views show
  `min(quantity, banked + carried)/quantity`.
- **Regression tests:** `ResourceProductionTest` "a small chunk gathers only
  its need, not a bag", "carried units count toward the chunk", "a chunk
  already covered by carried units banks without gathering", "a crafted chunk
  caps its crafts at the remaining product units"; `ObjectiveServiceTest` "a
  locked chunk shows carried progress capped at its quantity", "the label
  counts banked and carried together"; `InterCharacterBusTest` "carried units
  are display-only - reconcile and completion still count banked";
  `ProductionServiceTest` "gathering reports every action and every bank trip
  to the caller"; `FighterJobTest` "a monster-drop chunk is ground first and
  its progress reported from the fighter's own snapshots".

## 2026-12-18 — The hunting miner idled 10 minutes per pass on a full bag (fight 497)

- **Symptom:** Tellenn (MINER) hunted to catch up ("9 level(s) behind the
  crafter (character level 5 vs 14)") but the report showed him `Au repos`
  most of the time, stuck at level 5-6: `POST my/Tellenn/action/fight` →
  `497 The character's inventory is full.` every 10 minutes (7 times in one
  hour in `api_errors`).
- **Root cause:** the task cycle fought until the task was done without ever
  unloading the bag during a whole task pass (only the bounded training path
  banked after a fight). Fight loot filled the bag; the next fight was
  refused with 497; the pass failed and `JobEngine` slept its 10-minute retry
  with the bag still full, so every retry failed identically and the hunt
  never progressed.
- **Fix:** `TaskManagementService.fightTask` banks before a fight whenever
  the bag reached the shared unload threshold (`InventoryFill.isNearFull`):
  walk to the nearest bank, `depositAll`, walk back to the task monster, task
  kept. The fighter's task cycle uses the same path.
- **Regression test:** `TaskManagementServiceTest` "a bag that fills mid-task
  is banked before the next fight" (the scripted fight on the full bag is the
  game's 497).

## 2026-12-17 — The crafter looped on a 496 move to the achievement-gated tasks trader, task empty

- **Symptom:** Renoir (CRAFTER) showed an empty task and idled 10 minutes at a
  time for hours, retrying identically: `POST my/Renoir/action/move
  {"x":5,"y":11}` → `496 Condition not met (tasks_farmer achievement_unlocked
  1)` (58 times in a day in `api_errors`). The (5,11) tile is the
  `tasks_trader` NPC, whose access is gated behind the `tasks_farmer`
  achievement.
- **Root cause:** a craft needed a merchant-only material the tasks trader
  sells, and `MerchantService.buy` walked to the NPC tile without considering
  access conditions: the game's 496 refusal propagated as a pass failure.
  `JobEngine` slept 10 minutes and retried the same pass forever, so the
  crafter never reached its task cycle (empty task).
- **Fix:** `MerchantService` resolves the merchant tile and turns a 496
  refusal into "merchant unavailable": the purchase returns null and the
  merchant is remembered as refused for the process (its offers are skipped),
  instead of failing the pass. The craft gives up on that material and the
  pass carries on (other gear, grind, training).
- **Regression test:** `CraftProgressionServiceTest` "a merchant tile the
  game refuses with 496 is skipped, not a failed pass".

## 2026-12-16 — The crafter hunted a task for hours labelled "faute de matériaux" while the work pool was empty

- **Symptom:** Renoir (CRAFTER) showed `Je fais une tâche faute de
  matériaux` for hours while `GET /report/queue` was empty, and the crafting
  cycle never resumed: a 230-kill `red_slime` task monopolized him, resting
  most of the time at ~100/285 HP.
- **Root cause:** two holes around the crafter's task fallback:
  1. `CrafterJob` labelled **every** no-craft pass "faute de matériaux" and
     always fell back to a whole task pass, even with nothing in the pool or
     while the crew was already working the delegated materials. A hunt runs
     for hours, far past the next bank delivery, so the crafter left the
     crafting cycle long after its materials could have arrived.
  2. `CombatChunkWork` **dropped** a monster-drop chunk its character could
     not grind (the cow at 0% for Renoir), destroying the crew's shared need
     instead of leaving it to the fighter who can serve it.
- **Fix:** `CraftPassOutcome` now carries `pendingMaterials` (the crafter's
  live pool chunks). While the pool still holds them the crafter **trains on a
  task one kill at a time** (`HuntFallback.train`, bounded by
  `TaskManagementService`) and labels it `Je m'entraîne en attendant les
  matériaux`: the next pass re-checks the craft first, so a delivery is
  crafted as soon as it lands instead of after a whole task pass. With
  nothing pending it runs a whole task pass with the truthful
  `Je fais une tâche pour m'entraîner` label. `CombatChunkWork` releases an
  unservable chunk back to the pool (banked progress kept) and remembers the
  item as unservable for that character until restart, so someone able still
  serves it and the failed one stops retrying it every pass.
- **Regression tests:** `CrafterJobTest` "a crafter waiting on the crew's
  materials trains instead of a full task pass", "a crafter with nothing
  pending hunts to level up, not for materials"; `TaskManagementServiceTest`
  "a training step fights once and keeps the task";
  `FighterJobTest` "an unservable chunk is released for someone who can
  serve it, and the task cycle runs", "a character never retries a chunk it
  already failed to serve".

## 2026-12-15 — The gear planner re-crafted gear forever while the crew never wore it

- **Symptom:** the bank held **172 `wooden_shield`, 130 `copper_helmet`, 21
  `copper_axe`** while Cloud (level 16) fought with a level-5 `water_bow` and
  lost every simulated cow fight (0% wins over 318 gate runs). Renoir kept
  logging the same `wooden_shield ×3` / `copper_helmet ×3` crafts every pass,
  and no iron-tier gear ever appeared in the bank.
- **Root cause:** three holes in `CraftPlanner.gearNeeds`:
  1. it compared only against what each member **wore**, never against the
     bank, so an item already banked was demanded again every pass;
  2. for non-fighters it ranked gear by wisdom but broke every tie by level,
     so it demanded combat pieces with no wisdom that `equipWisdomGear`
     (which only upgrades on a strictly higher wisdom score) would never
     wear — an endless craft-and-bank loop;
  3. it only looked at the member's 5-level bracket, so Cloud's (15-19)
     had nothing craftable at Renoir's skill 12: the level-10 iron gear he
     could wear and that would have beaten the cow was never planned.
- **Fix:** the gear step is now a **bank stock**: one copy of every
  equipment item craftable in the skill's level window (the five levels
  below the current bracket plus its first level), minus bank + worn copies;
  recipes needing a task-only material are rare, planned last and capped at
  one per pass; ordinary stock is capped at three crafts per pass. The
  fighter's combat set is ranked against the monster's resistances
  (`GearScoring.combatAgainst`), so the cow fight picks an unresisted
  element instead of the raw-stat best.
- **Regression tests:** `CraftPlannerTest` "the level window follows the
  owner's rule", "the stock targets two copies of each plain weapon in the
  level window", "banked and worn copies count against the stock",
  "task-material recipes are marked rare and planned after the plain ones";
  `CraftProgressionServiceTest` "the pass crafts at most five gear pieces,
  then grinds" and "task-material gear is crafted at most once per pass";
  `TaskGearServiceTest` "the fighter ranks combat gear against the monster's
  resistances".

## 2026-12-14 — A bank race idled the woodworker for 10 minutes on a 478 withdrawal

- **Symptom:** right after each restart, Kepo (WOODWORKER) failed its first
  pass with `Game API call failed [status=478, code=478, message='Missing
  required item(s).']` on `POST my/Kepo/action/bank/withdraw/item`
  (`[{"code":"ash_wood","quantity":80}]`), then sat IDLE ("Au repos") for the
  10-minute retry while two OPEN `ash_wood` chunks for Renoir waited in the
  work queue.
- **Root cause:** `ResourceProduction.refineFromBank` read the shared bank
  state, decided a refinement batch was affordable, and
  `ProductionService.craftFromBank` withdrew it later. The crafter withdraws
  from the same bank concurrently, so the stock could disappear between the
  read and the withdrawal: the game answered 478, the exception failed the
  whole pass, and `JobEngine` slept 10 minutes. The bank held 32 `ash_wood`
  when the client had planned a withdrawal of 80.
- **Fix:** `BankService.withdraw` turns a 478 into `BankStockShortfall`
  after the existing resync of the local bank state;
  `ResourceProduction.pass` catches it, refreshes the character snapshot
  (the failed bank trip moved it) and falls through to its default gather
  instead of failing the pass. No retry delay.
- **Regression test:** `ResourceProductionTest` "a withdrawal that lost a
  bank race falls back to gathering instead of failing the pass".

## 2026-12-14 — A finished monster task was never handed in: the bot parked at the wrong tasks master

- **Symptom:** Cloud (FIGHTER) and Renoir (CRAFTER) looped for days on the
  same finished `sheep` task: the sim gate passed (100% wins), then every pass
  died with `598 Tasks Master not found on this map.` and `JobEngine` retried
  10 minutes later, forever. The task was neither completed nor dropped, so no
  new one was ever drawn.
- **Root cause:** `TaskManagementService` resolved the tasks master with
  `movement.moveToNearest(character, MapContentType.TASKS_MASTER)` — the
  nearest master whatever its content code. A task action is only valid at
  the master matching the task: parked at another one, the game answers 598
  and the completed task stays unhanded. The previous client targeted the
  master explicitly (`moveCharacterToMaster("monsters", …)`); that filter was
  lost when the task cycle was extracted.
- **Fix:** `TaskManagementService.moveToTasksMaster` resolves the master with
  `contentCode = "monsters"`; accept, redraw, coin withdrawal and complete all
  go through it.
- **Regression test:** `TaskManagementServiceTest` asserts that every `maps`
  query for a tasks master carries `content_code=monsters` (all scenarios),
  and the coin-withdrawal scenario stubs the monster-master move.

## 2026-12-14 — A bag filled by fishing byproducts stranded the algae demand (Aerith idle for days)

- **Symptom:** Aerith (ALCHEMIST_COOK) stopped working after 2026-12-11
  15:05 and retried the same pass every 10 minutes for days (`pass 390
  failed`): `Cannot craft "fried_eggs": one craft needs 2 material unit(s),
  the bag has 0 free`, preceded each time by `the bag filled before
  gathering 20 ×"algae"` and `"fire_boost_potion" stock 0/100 is under half
  — brewing 20 (materials pending)`. Her bag stayed at 100/100 units (90
  fish and 10 fishing byproducts) and nothing ever emptied it.
- **Root cause:** `CraftProgressionService.gatherMaterials` self-gathers the
  materials no crew member produces (fishing is nobody's role). Its loop
  ran while `freeSlots > 0` and gave up when the bag filled before the
  quota, without ever banking: chasing a rare byproduct (algae) filled the
  bag to the brim with fish. The next stock step then hit
  `ProductionService.craftFromBank`, whose `fitQuantity` fails loudly on a
  full bag **before** any deposit, and `JobEngine` retried the same fatal
  pass every 10 minutes: a deterministic livelock.
- **Fix:** `gatherMaterials` banks at the shared unload threshold
  (`InventoryFill.isNearFull`, 80%), walks back to the resource tile and
  keeps counting the units gathered across trips, so a full bag is emptied
  and the demand completes in several bag-passes. A full bag that yielded
  none of the material since the last bank still gives up (the tile does
  not drop it), and the gathered units stay banked for the following
  bank-first craft.
- **Regression test:** `CraftProgressionServiceTest` "a bag that fills
  while chasing a rare drop is banked and gathering resumes".

## 2026-12-11 — Withdrawals bigger than the bag kept the gatherers idling on 497

- **Symptom:** Kepo, Renoir and Tellenn retried every 10 minutes with
  `497 The character's inventory is full.` on
  `my/{Kepo,Tellenn,Renoir}/action/bank/withdraw/item` — Kepo withdrew 200
  `ash_wood`, Tellenn 110 `copper_ore`, Renoir 130 `ash_wood`, more than
  their entire bag (100/100/110 `inventory_max_items`). They stayed parked
  at the bank, never moving on.
- **Root cause:** the bag capacity is counted in **item units**: a slot
  stacks a quantity, and `inventory_max_items` caps the summed quantities.
  `InventoryFill` counted *occupied slots*, so a bag holding one big stack
  read as nearly empty: the 80% unload never triggered, `BankService.makeRoom`
  thought a multi-stack withdrawal needed a single slot, and the refine/craft
  batches requested whole recipe quantities (20 planks = 200 wood) that can
  never fit.
- **Fix:** `InventoryFill` counts carried units; `BankService.withdraw`
  deposits the bag when the requested units don't fit and fails loudly
  before the API call when they can never fit; `ProductionService.craftFromBank`
  caps the batch to the bag and withdraws only the material shortfall;
  `ResourceProduction.refineFromBank` bounds its batch by the bag too, and
  the remaining capacity checks (`ConsumableStockService`,
  `CraftProgressionService`) use the same unit metric.
- **Regression tests:** `InventoryFillTest` "a stack counts its whole
  quantity against the capacity", `BankServiceTest` "a withdrawal larger than
  the bag fails before the API call", `ProductionServiceTest` "a bank craft
  never withdraws more materials than the bag holds", `ResourceProductionTest`
  "the refine batch never withdraws more than the bag holds",
  `GatheringServiceTest` "a stacked bag counts units, not slots".

## 2026-12-11 — Full bags fed a 497 retry loop across the crew

- **Symptom:** `api_errors` held 379 documents in two days, dominated by
  `497 The character's inventory is full.` on
  `my/{Kepo,Renoir,Tellenn}/action/bank/withdraw/item` and
  `my/{Aerith,Tellenn,Kepo}/action/gathering`, repeating every ~10 minutes per
  character (the job retry delay) with no progress in between.
- **Root cause:** two habits kept the bag full. Gather loops worked up to
  100% of the capacity (the service then exposed `gatherUntilFull`), so the
  pass's next action fired on a full bag; and `BankService.withdraw` never
  checked free slots, so a bank-first craft
  (e.g. Kepo withdrawing 200 `ash_wood`) withdrew materials into a full bag,
  failed with 497, and retried identically after 10 minutes.
- **Fix:** one shared bag policy, `InventoryFill`: every loop unloads at
  **80% of the capacity** instead of 100% (`GatheringService.gatherUntil`
  caps every target at `InventoryFill.target`; the quota gather, the
  roaming-combat loot loop and the achievement gather bank at the threshold;
  the production pass crafts then banks there). `BankService.withdraw`
  deposits the bag first when it lacks a slot per requested item, so a
  withdrawal can no longer die on a full bag.
- **Regression tests:** `InventoryFillTest` (threshold and near-full edges),
  `GatheringServiceTest` "gathering repeats until the bag reaches its unload
  threshold", `BankServiceTest` "withdrawing into a full bag deposits the bag
  first", `ProductionServiceTest` "without a craft goal the pass goes straight
  from gathering to the bank".

## 2026-12-10 — The crafting ladder could not refine banked intermediates

- **Symptom:** Renoir logged `cannot acquire the materials` for
  `copper_axe`, `copper_helmet`, `copper_boots`, `wooden_shield`,
  `copper_ring`, `wooden_staff`… while the bank held hundreds of
  `copper_ore` and `ash_wood`; the crew got no gear and the fighter stayed
  too weak to grind `blue_slimeball`.
- **Root cause:** `CraftProgressionService.craftWithMaterials` compared the
  recipe's **direct** materials against the bank only. A missing
  intermediate (`copper_bar`, `ash_plank`, `wooden_stick`) was treated as
  unacquirable: `producerOf` knows only raw resource and monster drops, and
  `acquireOwn` only gathers or merchant-buys. `MaterialCostEstimator`
  already recursed the recipe chain for ranking; the acquisition path did
  not.
- **Fix:** `refineMissing` runs before delegation/gathering: a missing
  material that is craftable at the crafter's skill level is crafted
  through the same ladder (recursively, cycle-guarded by the `resolving`
  set), then the outer craft re-checks the bank. Only what remains after
  refinement is delegated or gathered.
- **Regression test:** `CraftProgressionServiceTest` "a missing
  intermediate is refined from the bank before anyone gathers".

## 2026-12-10 — Gatherers harvested more raw stock instead of refining the bank

- **Symptom:** the miner/woodworker kept filling their bags at the rocks and
  trees while raw ore/wood sat in the bank; the bank never turned into bars
  and planks.
- **Root cause:** `ResourceProduction.pass` went straight to
  `ProductionService.work` (gather, then craft from the bag) and never
  consulted the bank for a refinement batch.
- **Fix:** `refineFromBank` runs before gathering: when the bank holds the
  product's recipe materials (and the character's skill covers the recipe),
  one bounded batch (`REFINE_BATCH`) is crafted via
  `ProductionService.craftFromBank` and the pass ends.
- **Regression test:** `ResourceProductionTest` "banked raw materials are
  refined before gathering more".

## 2026-12-10 — Task cancel failed 478 with no tasks coin, idling Renoir

- **Symptom:** every Renoir pass failed with
  `status=478, code=478, message='Missing required item(s).'` on
  `POST my/Renoir/action/task/cancel`, then retried in 10 minutes with the
  same unwinnable `sheep` task.
- **Root cause:** a cancel costs one tasks coin. `CrafterJob` banks the whole
  bag at pass start, so Renoir carries none, and the hunt fallback cancels
  without fetching one. The `api_errors` log pinned the failing call.
- **Fix:** `TaskManagementService.cancelTask` catches a 478, withdraws one
  `tasks_coin` from the bank and retries the cancel once; when the bank has
  none it logs and ends the pass with the task kept, instead of failing.
- **Regression test:** `TaskManagementServiceTest` "a cancel missing its
  tasks coin withdraws one from the bank and retries".

## 2026-12-10 — A despawned task monster failed the whole pass

- **Symptom:** Cloud's task pass ended with
  `status=598, code=598, message='Monster not found on this map.'` after a
  rest, then idled for the 10-minute retry delay.
- **Root cause:** `TaskManagementService.fightTask` fought whatever was on
  the tile it had walked to; a monster killed or despawned in between
  propagated as a pass failure.
- **Fix:** catch 598, walk back to the nearest tile hosting the task monster
  and retry, up to `MAX_MONSTER_MISSES` (3) before giving up.
- **Regression test:** `TaskManagementServiceTest` "a despawned task monster
  is re-walked and fought instead of failing the pass".

## 2026-12-10 — The fighter locked himself on an unservable material chunk

- **Symptom:** Cloud retried the same `blue_slimeball` chunk every pass, hit
  the sim gate at 0% wins, failed, and slept 10 minutes; the locked chunk
  monopolized him so the task cycle never ran. A `598 Monster not found on
  this map` also failed a whole pass.
- **Root cause:** `FighterJob` claimed/locked a chunk and had no failure
  path: an exception from `RoamingCombatService` propagated, leaving the
  chunk LOCKED until its 30-minute TTL and failing the pass.
- **Fix:** on a grind failure the fighter drops the chunk and falls through
  to the task cycle instead of failing the pass; cancellation still
  propagates.
- **Regression test:** `FighterJobTest` "an unservable chunk is dropped and
  the task cycle runs instead".

## 2026-12-10 — The manual-wait test raced virtual time against the HTTP dispatcher

- **Symptom:** the pipeline failed intermittently in `ManualTaskServiceTest`
  "a wait returns the order as soon as it ends": expected `DONE` but was
  `RUNNING`.
- **Root cause:** the test started `await` (a 250 ms poll loop under a 60 s
  timeout) on `runTest`'s virtual-time dispatcher while `step` was suspended
  on the HTTP engine's own dispatcher. With the test coroutine parked, the
  scheduler fast-forwarded through the whole poll loop to the 60 s timeout,
  so `await` returned the latest report (`RUNNING`) before the step ended.
- **Fix:** the waiter runs on `Dispatchers.Default`, so its polling and
  timeout use real time like production; the report state is synchronized,
  so this only removes the virtual-time race.
- **Regression test:** the same test, now stable over 20 consecutive runs
  (it failed in the pipeline before the change).

## 2026-12-10 — Gatherers filled the bag to the last slot, then could not craft

- **Symptom:** the gatherer roles (miner, woodworker, alchemist) gathered
  until the inventory was completely full and stopped there: the craft that
  should turn the haul into bars/planks had no room for its output, so the
  pass failed and the next one had nothing left to gather.
- **Root cause:** `ProductionService.work` gathered to 100% of the bag
  (`GatheringService.gatherUntilFull`) before crafting; a craft needs free
  slots for what it produces.
- **Fix:** a gather-then-craft pass now stops gathering at
  `ProductionService.CRAFT_FILL_PERCENT` (80%) of the bag via
  `GatheringService.gatherUntil(target)`, keeping the remaining fifth for the
  crafted output; gather-only passes still fill the bag (they bank right
  after, nothing needs room).
- **Regression test:** `GatheringServiceTest` "gathering stops at the
  requested slot target, not the full bag"; `ProductionServiceTest` "a full
  pass walks, gathers to 80 percent, crafts and banks without calling the
  API itself" (4 gathers of a 5-slot bag, the plain pass still 5).

## 2026-12-10 — 499 cooldown races: retries kept losing, then a blind 10-minute wait

- **Symptom:** after a restart, the boot/passes kept failing with
  `499 The character is in cooldown: 29.76 seconds remaining`, each retry
  seeing a full ~30s cooldown again, then waiting 10 minutes before retrying.
- **Root cause:** the timegate only remembered cooldowns from *successful*
  actions; a 499's pending cooldown was waited but never stored, so the next
  action raced it again. Team fights made it worse: the fight action cools
  down only the leader, while the game cools every participant, whose gates
  never learned it. On top of that the job/boot retry was blind (10 minutes)
  even when a 499 stated the exact remaining time.
- **Fix:** `CharacterTimegate` records the 499 cooldown on the gate (atomic
  max-merge, kept even when the retries are exhausted) and retries up to 5
  times; `CombatService.fightTeam` reads each participant's cooldown back and
  records it; `JobEngine` retries a 499 after the stated cooldown (+1s)
  instead of the 10-minute delay; every retried 429 attempt is now recorded in
  `api_errors` (not just the first).
- **Regression test:** `CharacterTimegateTest` "a 499 cooldown is remembered
  even when the retries are exhausted" and "a cooldown recorded from outside
  the gate delays the next action"; `CombatServiceTest` "a team fight records
  each participant's cooldown on their timegate"; `JobEngineTest` "a 499 pass
  failure retries after the cooldown, not the 10-minute delay";
  `RateLimitRetryTest` "retries are bounded and every 429 attempt is recorded".

## 2026-12-10 — Fight results failed to decode: `character_name` read as `characterName`

- **Symptom:** on the sandbox server, the fighter's combat pass failed with
  `Field 'characterName' is required for type ... CharacterMultiFightResult,
  but it was missing at path: $.data.fight.characters[0]` and retried in 10m.
- **Root cause:** the API field is `character_name` (see
  `CharacterMultiFightResultSchema` in the OpenAPI spec), but the Kotlin
  property `characterName` had no `@SerialName`, so kotlinx-serialization
  looked for a literal `characterName` key.
- **Fix:** `@SerialName("character_name")` on
  `CharacterMultiFightResult.characterName`.
- **Regression test:** `GameApiRealPayloadTest` "fight action payload decodes
  character_name".

## 2026-12-07 — Flaky task test: the sim gate's concurrent fetches raced

- **Symptom:** `TaskManagementServiceTest` failed intermittently on the exact
  call chain: `characters/Cloud` and `monsters/chicken` swapped places.
- **Root cause:** `BattleSimulator.fetchBattleData` fetches the character,
  the monster and the utilities concurrently, so their request order is not
  deterministic; the test asserted one exact order.
- **Fix:** the test canonicalizes the concurrent pair
  (`simFetchOrderCanonical`) before comparing.
- **Regression test:** the same tests, now order-independent.

## 2026-12-07 — Boot failed with 497: starter-stick unequip on a full bag

- **Symptom:** the boot's bank-normalization failed with `497 The
  character's inventory is full` (caught by the API error log:
  `POST my/Kepo/action/unequip {"slot":"weapon"}`), so the crew never started.
- **Root cause:** `JobInitializer` unequipped the creation-only starter stick
  *before* depositing; with every inventory slot occupied the unequip has
  nowhere to put the stick.
- **Fix:** bank first (freeing slots), then unequip the stick, then bank again.
- **Regression test:** `JobInitializerTest` "a full inventory is banked
  before the starter stick is unequipped".

## 2026-12-07 — 429 rate limit on the parallel bank read during boot

- **Symptom:** captured by the new API error log: `GET my/bank/items` →
  `429 Rate limit exceeded: 10 per 1 second` while the boot routine ran the
  crew in parallel.
- **Root cause:** no global rate-limit pacing (roadmap #2 deliberately
  skipped it for 5 characters); the account-wide bank read paginates while
  five characters act at once.
- **Fix:** `RateLimitPacer` (roadmap #13): every call waits on one shared
  gate. A 429 is recorded once in `api_errors` (the alert), all callers are
  parked until the window resets (`Retry-After`, else `X-RateLimit-Reset-*`,
  else exponential backoff) and the call retries up to 3 times; exhausted
  window headers also pace proactively before the next request.
- **Regression test:** `RateLimitRetryTest` "a 429 parks the parallel calls
  too instead of letting them spam" (plus the pacer unit tests in
  `RateLimitPacerTest`).

## 2026-12-07 — Restart during a cooldown hit 499 (no memory across processes)

- **Symptom:** the first action after a restart failed with `499 The
  character is in cooldown` even though the timegate is supposed to pace
  every action.
- **Root cause:** `CharacterTimegate.readyAt` is in-memory; a fresh process
  knows nothing of cooldowns started by the previous one, so the first
  action per character can race a live cooldown (the boot routine then
  retries the whole sequence 10 minutes later).
- **Fix:** `CharacterTimegate` retries a 499 after waiting the remaining
  seconds parsed from the error message (capped at 3 retries, 1s fallback).
- **Regression test:** `CharacterTimegateTest` "a 499 cooldown rejection
  waits the remaining seconds and retries".

## 2026-12-07 — Deployment Mongo env vars used the Boot 3 property names

- **Symptom:** the local app ignored `SPRING_DATA_MONGODB_URI` and wrote to
  Mongo's default `test` database.
- **Root cause:** Spring Boot 4 binds Mongo under `spring.mongodb.*`
  (`MongoProperties` is `@ConfigurationProperties("spring.mongodb")`);
  `spring.data.mongodb.*` no longer binds, and `docker-compose.yml` still
  used the old env names.
- **Fix:** compose sets `SPRING_MONGODB_URI` / `SPRING_MONGODB_DATABASE`.
- **Regression test:** `DeploymentConfigTest` "docker compose uses the
  Spring Boot 4 mongo property names".

## 2026-12-07 — Empty inventory slots sent to the bank (live 422)

- **Symptom:** against the live game, the boot routine's bank-normalization
  failed with `422 invalid payload`; the crew never started.
- **Root cause:** the game lists **every** inventory slot, empty ones with a
  blank code and zero quantity. `BankService.depositAll` checked
  `inventory.isNotEmpty()` (always true) and sent every slot as a deposit
  item.
- **Fix:** `InventorySlot.isOccupied` (blank code / zero quantity = empty)
  and filters in `BankService.depositAll` and `ProductionService` material
  math.
- **Regression test:** `BankServiceTest` "empty inventory slots are never
  sent to the bank".

## 2026-12-07 — Bag-capacity checks counted listed slots (gatherers would never gather)

- **Symptom:** latent (found by the same live payload): `gatherUntilFull`
  and the crafter's gather loop compared `inventory.size` with
  `inventoryMaxItems`; with every slot listed the bag always read as full,
  so they gathered nothing.
- **Root cause:** same API-shape assumption as the entry above.
- **Fix:** count occupied slots (`it.isOccupied`) in `GatheringService` and
  `CraftProgressionService`.
- **Regression test:** `GatheringServiceTest` "listed empty slots are free
  space, not a full bag".

## 2026-12-07 — Roster rename left stale references (suite red at HEAD)

- **Symptom:** after `Gustave` → `Tellenn` (the name was taken in-game), the
  suite failed in five classes still expecting `Gustave`.
- **Root cause:** the rename was committed without a full-suite run and
  without grepping every reference.
- **Fix:** update tests, comments and docs to `Tellenn`.
- **Regression test:** the suite itself pins the roster names
  (`CharacterInitializerTest` roster constants, the report/job tests using
  roster names); the practice is to run `./mvnw test` after any rename.
