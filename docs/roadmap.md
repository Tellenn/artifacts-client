# Feature roadmap

One stub per planned feature. We detail them **one at a time**; a feature moves
`planned → detailed → in progress → done` and its objects get filled in
[objects.md](objects.md) as part of detailing it.

## 1. Start-up routine

**Status:** done

Runs on application boot. The sequence lives in `boot/BootRoutine`, an
`ApplicationRunner` wired in `EngineConfiguration` behind
`artifacts-client.boot.run-on-startup` (true in the production yaml, so the test
context — no token, no Mongo — stays inert). One pass:

1. **clock alignment + token validation** — one free `GET /` (its
   `server_time` aligns the process clock, #13) and one cheap authenticated
   read (`GET /my/rates`);
2. **world sync** — `MongoWorldGraph.refresh()`, eagerly at boot (decision:
   eager, not lazy bootstrap — anything planning routes may assume the graph
   is fresh);
3. **roster** — `CharacterInitializer.ensureRoster()`, idempotent;
4. **normalize** — `JobInitializer.initializeAll()` in parallel: every
   character fetches its data, strips the creation-only wooden stick from the
   weapon slot (every role but the fighter, which keeps it) and walks to the
   nearest bank to deposit everything, ending in a clean, known state;
5. **loops** — `JobEngine.startAll()`: one control loop per roster character
   whose role has a job (every role runs a starter job today — see #3).

Decisions:
- **Retry policy** — a failed pass waits 10 minutes and retries the *whole*
  sequence, forever. Every step is idempotent, so re-running from the top is
  safe; the app stays up while the game (or Mongo) is down and boot never
  crashes the process. A rejected token (401/403) is logged loudly but still
  only retried — fixing the token means a restart.
- **Fresh start each boot** — the game server is the persistence layer
  (position, inventory, bank, cooldowns all live upstream) and the
  bank-normalization already puts every character in a clean known state, so
  a restart only loses loop *intent* — and the plan concept (#3) is not
  defined yet, there is nothing to resume. **Decided:** no local state is
  persisted across boots — the fighter's task survives server-side (it lives
  on the game server), everything else resets, and the boot routine rebuilds
  the clean state. The one persisted read cache is the bank state (#17): a
  mirror of the game's bank, not loop intent. See #17.

Open questions: none.

## 2. Game API client

**Status:** done (v1 — full gameplay surface)

Typed HTTP client for `https://api.artifactsmmo.com`. Owns auth, serialization of
game objects, and the cooldown-pacing rules so the rest of the code never deals
with raw HTTP.

Decisions:
- **Ktor client (CIO) + kotlinx-serialization** — coroutine-native.
- Structure: common `GameApiHttp` base → `ActionApiBase` (per-character timegate,
  one action at a time per character, safety margin for clock skew) and
  `DocumentationApiBase` (free reads, `fetch`/`fetchPage`/`submit`) → concrete API
  classes grouped by domain under `api/actions/` and `api/documentation/`, wired as
  `GameApi.actions.*` / `GameApi.docs.*`.
- Response rules pinned from the OpenAPI spec: single objects envelope-wrapped
  (`{data}`), paged bodies are the page object itself, all action payloads embed
  the cooldown.
- Skipped for now: account-admin/billing/gems-shop endpoints (documented in
  [game-api.md](game-api.md)).

Open question left: none blocking; `GET /my/rates` is wired for monitoring, and
global rate-limit pacing landed in #13 (the parallel-boot 429 is fixed, see
[bugs.md](bugs.md)).

## 3. Character engine (control loops)

**Status:** done

`CharacterManager` (`engine/`) owns per-character loop lifecycle:
- `start(name, loop)` registers the loop and launches it; re-starting replaces a
  running loop. `stop(name)` cancels it; `relaunch(name)` deterministically waits
  for the old loop then reruns the registered body (works after crash too).
- The per-character "thread" is a coroutine `Job` under a `SupervisorJob` scope:
  one character crashing or being stopped never affects the others; crashes are
  logged via a `CoroutineExceptionHandler`, not propagated.
- Registered loops + running jobs are held in `ConcurrentHashMap`s keyed by name.

Job contract v1: a job (`engine/CharacterJob`) is keyed by its
[CharacterRole] and exposes `pass(name)` — ONE complete, self-contained
activity cycle (fresh data in, ends emptied at the bank). `engine/JobEngine`
runs passes back-to-back per character; a failed pass logs and retries after
10 minutes (the boot routine's forever-policy), so a game hiccup never idles
a character for good. Boot launches the loops as step 5 of #1's sequence.
Every pass starts dressed for the task at hand (`TaskGearService`, #8):
wisdom gear for the non-fighters, sim-arbitrated wisdom-vs-combat for the
fighter.

Starter jobs (upstream codes pinned from the game encyclopedia):
- **Tellenn/MINER** — `copper_rocks` → `copper_bar` (smelted at the mining
  workshop);
- **Kepo/WOODWORKER** — `ash_tree` → `ash_plank` (sawn at the woodcutting
  workshop); past the recipe's teaching window the pass climbs the skill's
  recipe ladder instead (see the gatherer shape below);
- **Aerith/ALCHEMIST_COOK** — potion and food stock first, then leveling the
  lowest of her fishing/cooking/alchemy, `sunflower_field` only when the bank
  cannot cover her recipes, and a fishing pass (a task only when she cannot
  fish) as the fallback;
- **Cloud/FIGHTER** — the task cycle (`services/TaskManagementService`): no
  task → walk to the monsters tasks master and accept one; before any fight
  fires, the local battle simulator (#7) gates the task's monster —
  **100% wins over 30 battles** (`simulation/SimGate`, the crew's one
  engagement gate: only certain wins are fought) or the fight is not
  attempted. Non-monsters
  tasks and unwinnable draws are canceled (1 tasks coin) and redrawn, at
  most 3 draws per pass (the last is kept if none is fightable); then fight
  until the task is done — a 598 "Monster not found" is drift-first: the
  character is re-read live and re-walked to the tile before a real
  despawn is assumed (`CombatService.fightAt`, the crew's one fight
  seam) — **resting first whenever HP falls below 55%** of
  max; complete the task at the master, bank everything. Cloud then runs
  the task-coin doctrine (`TaskExchangeService`, the owner's call 2026-12):
  coins are **never spent at a merchant** — with 16+ banked (6 for the
  exchange plus a 10-coin redraw margin) he trades 6 for one random reward
  at the master, uses a gold-shaped reward on the spot and banks the rare
  ones (the rare materials feed the rare gear recipes, see the crafter
  below). Low-level: `TaskService`
  (new/cancel/complete/exchange, at a tasks master) and `CombatService` (fight/rest).
- **Renoir/CRAFTER** — the progression cycle (`CraftProgressionService` +
  `CraftPlanner`), the crew's gear pipeline:
  0. **bank cleanup** — obsolete banked equipment is recycled first: the
     yardstick is his **craft level** (the lowest of weapon/gear/jewelry
     crafting), and a crafted, recyclable equipment piece more than ten levels
     below it is recycled (up to ten units per pass, lowest level first) at the
     workshop of its craft skill, its materials banked (#16). A piece whose
     recipe chain cost a task-only material is **never** recycled (the
     owner's doctrine, 2026-12: it is equipment for the crew, and recycling
     it burns the task coins it cost);
  1. **gear stock** — every equipment item the crafter can make
     around his craft level (the five levels below his five-level bracket plus
     its first level: skill 12 → item levels 5-10, skill 18 → 10-15), up to
     two copies of each plain combat weapon (a spare is cheap when no rare
     material is involved) and one of everything else, minus
     what the crew owns (bank stock plus worn pieces), **weapons first** (the
     fighter's damage is what unlocks the monster materials the rest of the
     stock waits on), then highest level first.
     Recipes whose chain needs a task-only material (`magical_cure`, …) are
     marked rare and come last, kept at one copy, at most one per pass;
     ordinary pieces are capped at five crafts per pass. The products are
     banked; the crew equips from the bank in equip-for-task, #8;
  2. **cheapest-in-time grind** — every craftable recipe of the three
     skills **except task-material ones** (such a piece is equipment, never
     leveling fodder — see the doctrine above), the **lowest crafting skill
     first** (the crew's bottleneck)
     and ranked by `CraftXp` (the Season 9 formula, ingredient-count
     multiplier included) over estimated seconds within a skill, where each
     material unit costs its acquisition time (`MaterialCostEstimator`: the
     gather cooldown for resource drops, the recipe chain for intermediates, a
     fight estimate for monster drops — a chicken wing is pricier than a
     copper bar, and the ranking knows it).
  Materials are bank-first (`ProductionService.craftFromBank`); a shortfall
  is resolved cheapest-first: refine banked intermediates through the same
  ladder (ore → bar → gear), delegate what the crew gathers, then gather or
  merchant-buy the rest; a demand nobody can supply is skipped loudly. The
  pass grinds the chosen recipe with
  craft-and-recycle (#16) for up to ten cycles, tops up once by gathering,
  then ends — the next pass re-plans (gear done → pure grind).

The shared gatherer shape is `pilot/jobs/ResourceProduction`: before
harvesting, refine a bounded batch of the product from what the bank already
holds (a character with covered materials crafts instead of gathering);
otherwise find the nearest tile hosting the resource (by content code),
then one `ProductionService` pass. The craft quantity auto-sizes to the bag
— a continuous loop with a fixed count would strand materials in the bank,
and a bag with no room for even one batch skips the craft entirely (strict
zero, `InventoryFill.batchesFitting`) and gathers instead. A product that
no longer teaches at the character's level (its recipe more
than ten levels below the skill zeroes the XP) is traded for the best
XP-per-second recipe of the same skill whose every material is a guaranteed
resource drop the character can gather (`CraftPlanner.gatherLevelChoices`):
the pass gathers one quota per material at its own resource tile (banking as
the bag fills), crafts the batch bank-first and banks it. A level-12
woodcutter saws spruce planks instead of looping zero-XP ash ones, and at 21
moves to the birch-and-ash recipe. When nothing better is reachable the
default spec runs as before.

**Pass priority (the crew's work order):** every gatherer pass decides in
this order, and the same rules give the other roles their fallback:

1. **help the crew** — work a chunk of the shared material pool if one is
   open *and* this character's skill level covers the chunk's resource
   (`Character.gatheringLevel` vs the resource level). The pool is free: any
   gatherer able to serve a chunk may take it, but it tries its role's own
   trade first (`CharacterRole.affinity`: a miner ore before wood, the
   alchemist her own brews before fishing) and only then the others — a
   priority, never a restriction. A chunk it cannot gather stays OPEN for
   its expiry instead of being locked or dropped.
2. **hunt when too far behind** — `CraftingBenchmark` is the crafter's
   **lowest** crafting level (weapon/gear/jewelry: the bottleneck of what the
   crew can produce). A character whose **own level** (the combat
   equivalent) is 5+ under it (`HUNT_GAP`) runs one task pass (`HuntFallback`,
   implemented by `TaskManagementService`) to level up instead.
3. **level the job** — otherwise the role's default spec, refining banked
   materials of its product before gathering more, and switching to the
   skill's best teachable recipe when the product is past its teaching
   window.

The fighter does its task, and serves a queued monster-drop material first
when the crafter asked for one (fight-at-nearest, #8). The crafter crafts
(gear then grind) and,
when the pass crafted nothing (`CraftPassOutcome.worked == false` — no
materials, everything delegated, nothing craftable), first asks for a boss
group-up if an uncraftable need is boss-suppliable (#4), then serves the
pool's work (a combat chunk first, his affinity, then any gathering chunk it
can serve through `ResourceProduction.servePool`). While the pool still holds
its material needs (`CraftPassOutcome.pendingMaterials`) it **trains on a task
one kill at a time** (`HuntFallback.train`) instead of leaving the crafting
cycle for a whole task pass: the next pass re-checks the craft first, so a
delivery is crafted as soon as it lands. With nothing pending it runs a whole
task pass to level up. The long-term point:
low-level gatherers stop flooding the bank
with material the crafter cannot use, so the crafter can free bank space
later.

**Delayed:** none — all five roles now run a starter. Effect-quality gear
choice landed in the craft planner (a member's gear need ranks by the
effects they value, level only as tie-break), and material requests now
preempt: queueing a chunk flags the gatherer's one-shot interrupt unless it
already holds a chunk (#4). No deepening left on this chapter's list.

The start-of-job routine `JobInitializer` (per character: fetch, unequip the
creation-only starter stick unless the role is the fighter, walk to the nearest
bank, deposit everything) still normalizes the whole crew at boot, before any
loop runs (`initializeAll()` runs the crew in parallel). The stick is the
`wooden_stick` every new character is created with: not tradeable, not
recyclable, useless to the non-fighters, so it is stored in the bank instead of
being worn (or worse, dropped).

**Interrupt story v1 (decided with #4 group-up):** action-granular, via the
shared `InterruptFlag` (`api/`). The character's timegate checks it before
the next action: a pending interrupt unwinds the pass with
`PassInterrupted` — the running action always completes, so no in-flight
call is abandoned and cooldowns stay known. `JobEngine` treats it as no
failure (no retry delay). The group-up coordinator sets the flag, clears it
when the character starts the group-up pass, and releases the work-chunk
lock the interrupted pass held. World-event reactions (#5) will use the
same seam.

Open questions: none blocking. World-event reactions landed v1
(`WorldEventPriority`, see #5) on the same interrupt seam.

## 4. Inter-character messaging

**Status:** done (v1) — work queue, group-up (call, pass, crafter trigger) landed; raids moved to #9

`engine/WorkPool` + `engine/GroupUpBoard` (split out of the original
`InterCharacterBus` on 2026-12-30) — the cross-character coordination
points, now a **shared work pool** instead of one-shot messages: a material
need becomes free `WorkChunk`s, claimed (locked) by whoever can serve them,
completed by banking. Over-gathering stops by construction:

- **Free pool** — a need is queued for the crew, not for a character: a
  chunk has no recipient. Any crew member able to serve it claims it
  (capability first): a gatherer whose skill level covers the chunk's
  resource, the fighter for monster drops (fight-at-nearest, #8).
- **Role first, never only** — among the chunks it can serve, a character
  tries its own trade first (`CharacterRole.affinity`: the miner ore, the
  woodworker wood, the alchemist alchemy then fishing, the fighter and the
  crafter combat) and falls back to any other servable chunk: a priority,
  not an obligation. The in-flight chunk is always continued.
- **Chunked** 80 units each; the requester *reconciles* every pass: the OPEN
  chunks always mirror its **current** shortfall (computed from the bank),
  so stale open work evaporates, and LOCKED chunks count as covered —
  in-flight supply is bounded by one chunk. Reconcile is per
  (requester, item, **goal**): a chunk carries the final item it serves, so
  two goals needing the same material keep their own shortfalls instead of
  overwriting each other, and the pool reads as *who* asked for *what*.
- **Locked on claim** — a character works one chunk at a time, reporting
  banked units from its own action results (a carried-units drop on a
  deposit), never from a shared bank delta; the pass is bounded by the
  chunk's remaining need (quantity − banked − carried), the bag being only
  the upper bound. The lock persists across passes and
  releases when the quantity is banked. **The lock, the banked progress and
  the live carried estimate are observable** on the chunk.
- **A hint may preempt** — queueing a chunk may name a wake candidate (the
  role best placed to produce it): its one-shot interrupt is flagged (the
  timegate consumes it before the next action) unless it already holds a
  chunk lock, so the current pass unwinds and the next pass checks the pool
  first. The hint owns nothing: the chunk stays free, and a chunk in flight
  is never preempted.
- **No dual supply** — the crafter does NOT self-gather what it delegates:
  a delegatable shortfall queues chunks and the craft waits for the bank.
  Materials no roster member gathers (fishing today) keep the self-gather
  fallback.
- **Expiry** — chunks live 30 minutes, pruned lazily: a requester that
  moved on (or a dead loop) leaves no ghosts.
- **Observable** — `queue()` is a pure read of every live chunk (state,
  owner, progress) and `progress()` the cumulative delivery per need
  (completed chunks included, reset when a fully delivered need is queued
  again, expiring with the chunks): the front shows an advancement
  ("80/240") instead of only the remaining total. Both are exposed by the
  report API (#6).

**Decision (2026-12-18):** a chunk pass is bounded by the chunk's remaining
need; the bag is only the upper bound. The earlier v2 text said "one bag-pass
per job pass" and measured progress as a bank delta before/after. A 17-unit
need then cost a whole bag and read `0/17` while its ore sat in the bag, and a
concurrent withdrawal of the same item could cancel the delta. The serving
pass now counts what it already carries, gathers only up to the need, and
reports from its own snapshots; `carried` is a display-only chunk field, never
part of reconcile or completion.

Consumption: a gatherer's pass (`ResourceProduction`) claims/continues a
chunk it can serve first — the chunk's item is served by the default spec
when it IS the spec's product; a raw drop is gathered at its resource and
banked as-is; a monster drop is left to the fighter. The fighter
(`FighterJob`) claims the monster-drop chunks. `CombatChunkWork` is that
combat lane, shared: the fighter runs it before its task cycle, and the
crafter runs it when nothing was craftable (after the boss trigger). The
crafter then runs the gather lane (`ResourceProduction.servePool`, the same
claim code as a gatherer's pass) and only leaves the crafting cycle for a
whole task pass when the pool has nothing left for it: while its material
needs are still pending it trains one kill at a time instead, and
`CombatChunkWork` releases a chunk it cannot serve back to the pool
(remembering the item per character) instead of dropping the crew's need.

**Group-up v1 (call, pass and the crafter trigger landed).** A boss
monster (`boss`/`raid_boss` upstream) is the only group target: up to 3 of
our characters on the same map, `participants` in the fight body. Trigger:
the crafter's progression finds a gear need it cannot craft but a boss
drops; the 3-member simulation (see #7) must pass the same certain-wins
gate (`SimGate`: 100% over 30 battles) before anyone moves. A manual command
comes later.

- **The call** ([GroupUpCall](objects.md)) is on the bus: boss code, target
  tile, leader, participants (v1: always the fighter + the crafter + the
  woodworker), per-participant readiness, 30-minute expiry. The state
  machine (`REQUESTED → READY → FIGHTING`, then cleared) is unit-tested.
- **Action-granular interrupt, never mid-action.** The call flags the
  participants; the timegate refuses their next action (`PassInterrupted`),
  so a pass unwinds at the next safe point instead of waiting for the
  crafter's whole pass to end. The flag is one-shot.
- **The group-up pass** (`pilot/GroupUpService`, run instead of the job pass
  while a call is live): releases the work-chunk lock the interrupted pass
  held, travels to the boss tile, equips **group-fight gear by role** (not
  wisdom — the doctrine lives in #8's equip-for-task: the fighter tanks,
  the helpers strike, runes included), marks ready; the fighter (leader)
  verifies all three are on the boss map, fights with `participants`, and
  clears the call. Loot banks on the next normal pass.
- **After the fight** every participant's next pass banks its own loot
  (boss rewards are per character, independently). A call expires like a
  chunk (30 minutes) so a stuck boss never freezes the crew.

**The crafter's trigger (landed):** when a gear need cannot be crafted at all
(no recipe, or the crafter's skill is too low) and a boss drops the item, the
crafter asks for a group-up instead of waiting. `CraftPassOutcome.bossOnlyNeeds`
carries those needs; `GroupUpService.requestBossFor` looks up the bosses that
drop the item (`GET /monsters?drop=`), orders them by travel distance from the
crafter, runs the 3-member team simulation on each (100% over 30 battles,
#7 — `SimGate`) and posts the call for the nearest winnable one, flagging all three
participants. No boss passes → the task fallback runs as before. One call at
a time; a manual command comes later.

**The combat lane's trigger (landed, 2026-12-28):** the same ask now covers
**materials**, not just gear. A chunk whose item only boss-type monsters drop
(`king_slimeball`, dropped by King Slime alone) can never be served by the
solo lane — `RoamingCombatService` targets NORMAL/ELITE monsters only — so
before, the fighter claimed it, failed the grind, released it and repeated
every 30 minutes forever. `CombatChunkWork` now classifies those items as
group content (`MaterialCostEstimator.monstersDropping`): the chunk is never
claimed, never counted as servable work (the fighter's task pass is not held
hostage), and `requestGroupFights` posts the same `requestBossFor` call for
the boss that drops it. The chunk stays open, unclaimed, while the trio
fights, loots and banks; the requester's next reconcile completes the need
from the bank — no new completion path.

- **The coverage gate** counts the whole crew before asking for another
  fight: bank stock of the item **plus the units every account character
  still carries**. A group fight loots each participant independently (boss
  rewards are granted per character), so the previous fight's loot in
  transit already counts toward the need — the crew does not queue a second
  boss fight while the first one's drops still cover it.
- **Backoffs** mirror the solo lane: a refused ask (no winnable boss at the
  team gate) backs the item off 30 minutes and retries at that cadence; a
  live call suppresses the ask entirely, and a finished fight may ask again
  while the need still stands (a multi-fight need, e.g. a 1-in-12 drop rate,
  fights on until covered).

**Deferred: raids** moved to their own chapter — see #9.

Open questions: none blocking (the group fight is simulated, see #7; raids are #9).

## 5. World listener (websocket)

**Status:** done

Connects to `wss://realtime.artifactsmmo.com` (**members-only** — the account
is subscribed) and persists world events and account notifications into a
Mongo event store: the log/event store #6 deferred to this feature, source
of its event feed and activity history. Report-only in v1 — the engine does
not react to events yet. Running live: `account_log`, `version`
(`{"version":"9.0.0"}`, pinned) and `event_removed` already stored;
`announcement` not observed yet.

- **Transport** — Ktor websocket client (`ktor-client-websockets-jvm` at the
  pinned `ktor.version`, CIO engine — same stack as the HTTP client). One
  supervised coroutine under the engine scope, same crash-isolation rule as
  the character loops: connect → send `{"token", "subscriptions"}` → receive
  loop. A connect/receive failure logs and reconnects with capped
  exponential backoff, never propagates — the listener being down never
  takes boot or the loops with it.
- **Subscriptions v1** — `event_spawn`, `event_removed` (`ActiveEventSchema`),
  `announcement`, `version`, `account_log` (a `LogSchema` per action by our
  characters — the activity-history source #6 wanted). The list is explicit,
  not "everything": new upstream codes must be reviewed before they leak
  into the store. GE codes land with their feature; raid events are
  deliberately not subscribed (#9 stays ahead of them via the schedule).
- **Envelope** — every message is `{type, data}` (kotlinx-serialization);
  `data` reuses the HTTP API schemas (`ActiveEvent`, `GameLog`, …). Unknown
  types are logged and dropped, never fatal.
- **Reconciliation** — after every (re)connect, one `GET /events/active`
  refetch rebuilds the active-event view, so spawns/expirations missed
  while disconnected never leave it stale. The active-events view is derived
  (spawn/remove deltas + this refetch), never the raw feed alone.
- **Event store** — Mongo `world_events`: every decoded notification
  persisted (`type`, `payload`, `receivedAt`), pruned lazily on write past a
  30-day retention. See the [WorldEventRecord](objects.md) definition.
- **Report surface** — `GET /report/events` (recent feed + active events)
  extending `ReportController`/`ReportViews` (#6 follow-up, same change).
- **Wiring** — `artifacts-client.realtime.base-url|subscriptions|enabled` in
  `application.yaml`, token shared with the game-api config; the boot
  routine starts it best-effort after step 5 (listener down ≠ boot down);
  disabled in the test context like `run-on-startup`.

Decisions:
- **WS over polling** — the account is a member; polling `GET /events/active`
  survives only as the reconnect-reconciliation read, not a transport.
- **Ktor over a second WS stack** (OkHttp/Netty) — one client dependency
  family, and the receive loop is a coroutine in the engine scope like
  everything else.
- **Report first, react second** — v1 only stored events; the reaction pass
  (`WorldEventPriority`) now reads the active view. The store stays the
  history seam.

**Event priority v1 (landed).** The priority is **Manual → Event → crafter
bus → the job's default** (manual orders are #12, so it starts at Event):
`WorldEventPriority.step` runs before the group-up step and the job pass,
so events are rare and always outrank the crew's own work. Matching:
- **crafting/gathering event** (content type `resource`) → the roster member
  whose role gathers that skill (mining → Tellenn, woodcutting → Kepo,
  alchemy → Aerith) goes and gathers at the event tile, provided their level
  covers the resource;
- **fighting event** (content type `monster`) → the fighter, only when the
  battle simulator clears the task gate's 100% wins over 30 battles
  (`SimGate`; resting
  first below 55% HP, combat gear equipped for the monster);
- **merchant event** (content type `npc`) → the crafter, selling the bank
  items the temporary merchant buys that no craft uses (#11); the event is
  skipped when there is nothing to sell.

An assigned character abandons its current work: a locked work chunk is
**released** (unclaimed, banked progress kept) and the pending interrupt is
cleared as the event pass starts. Events that fail to run (unreachable tile,
game error) cool down 10 minutes instead of starving the loop.
Among several simultaneous servable events the **highest content level
wins** (ties keep snapshot order); travel cost is deliberately neglected (an
event is worth going to), and an event with **under a minute left** is
dropped. Nothing is claimed: several characters may serve the same event.
Manual orders stay #12.

Open questions: none. `announcement` is accepted unobserved (rare occurrence; fix it if it ever errors), the subscription list is final, and the rest of the reaction ladder (the **Manual** priority above Event) belongs to #12.

## 6. Report API (front-end endpoints)

**Status:** done (polling v1) — the push channel moved to #18

REST endpoints under `/report` (`report/ReportController`), consumed by the
report front-end — read-only views (`report/ReportViews`) over in-process
state plus fresh free game reads:

- `GET /report/status` — the crew and its loops (roster roles, who runs);
- `GET /report/queue` — **the work pool with its locks and progress** (#4:
  chunk id, requester, item, goal (the final item served), quantity, banked
  units, OPEN/LOCKED, claimer);
- `GET /report/queue/progress` — **cumulative progress per material need**
  (#4: requester, item, goal, delivered units (completed chunks included),
  remaining, total, last move) — the front's advancement bar;
- `GET /report/raids` — **the raid run in progress** (#9), if any: raid and
  boss codes/names, phase, leader, participants, ready/rested sets, fight
  count, arming time, target map and the gate's potion plan; `run` is null
  when the trio is on its normal jobs (in-process state, no game reads);
- `GET /report/characters` — the crew's live data (position, HP, gold,
  wisdom, task, inventory, skill levels — one free read per member);
- `GET /report/characters/{name}` — one crew member's full live data: the
  stream's snapshot if the listener has one, else one game read. Encoded with
  the stream's kotlinx JSON, so it is exactly the snake_case `Character`
  shape the SSE events carry (404 outside the roster);
- `GET /report/items?code=&type=` — the item catalog from the shared Mongo
  cache (no game read), optionally filtered; the front joins it with the bank;
- `GET /report/bank` — the shared bank's contents, biggest stacks first, and
  its gold balance (the local bank state, #17);
- `GET /report/errors` — the persisted API error log (newest first) with the
  full context of every failed call, for fixing issues after the fact;
- `GET /report/history?limit=&character=` — the crew's activity history: the
  `account_log` notifications decoded into readable entries (character, type,
  description, game time), optionally narrowed to one character. The
  artifacts-front `Historique` tab consumes it.

Decisions:
- **Polling v1** — the front-end fetches on its own cadence; the push channel
  (SSE/websocket) is its own chapter now: #18.
- **No auth** — the endpoints sit behind the deployment's reverse proxy
  (docs/deployment.md), same trust as the actuator.
- **History from the event store** — activity history is the `account_log`
  feed the world listener (#5) persists; no separate store. Filtering by
  character happens in-process over the retained feed (500 records max).

Open questions: none blocking.

## 7. Battle simulator

**Status:** done

Local fight engine + dev harness: fetch a character and a monster from the game
API, simulate their battle many times in coroutines (the battle count is a
parameter) and print an aggregate report with a narrated sample fight.

Mechanics pinned from https://docs.artifactsmmo.com/concepts/stats_and_fights/
(initiative turn order, elemental attack → resistance → crit formulas, 100-turn
cap). The upstream `simulation/fight` endpoint (`MetaApi.simulateFight`) is
not used by the simulator at runtime: it is the oracle for generating pinned
unit tests when a detail is under-specified.

Decisions:
- **Local engine** (not the upstream simulator endpoint) — full control and
  per-battle visibility; 1v1 first, shaped for multi-character later.
- **Monster effects ignored in v1** — the report says so when the target has
  effects (Burn, Barrier, … are a follow-up, one keyword at a time).
- **Standalone dev harness** (`simulation/BattleSimulatorMain`), not part of
  the Spring boot app; token from `ARTIFACTS_API_TOKEN`.

Landed: `BattleSimulator.fetchBattleData` (concurrent character, monster and
utility-item fetches), the report (`SimulationReport`/`SampleBattle` +
`renderReport`) and the engine with its batch runner — `BattleEngine.simulateRound`
runs the basic fight (damage bonuses → resistances per element, initiative
order with HP-pool then random tie-breaks, alternating strikes, 100-turn cap)
and `runSimulation` spreads [iterations] battles over parallel coroutines,
seeded per battle, filling the whole report (win rate, HP-left lowest/mean/highest,
consumables, execution time, sample battle) with a progress callback at each
tenth of the batch. Equipped potions are simulated: boost potions
(`boost_dmg_*`, `boost_res_*`, `boost_hp` — one consumed per fight, effects
last the fight) and health potions (`restore` — drunk at the start of the
character's turn when more than half the HP is lost, one per qualifying turn);
effect decoding pinned from the live item catalog. Unit-tested against the
docs' worked example and a mocked thor-vs-chicken pair asserting 100% wins
over 100 battles, plus mid-fight potion tests. Critical strikes landed: the
attacker's crit stat is a % chance rolled **once per action** (every element of the action crits together, as the official logs show), a crit multiplies
the post-resistance damage by 1.5 (round half-up) and is logged as `(CRIT)` —
the thor test now asserts bounds (crits only speed kills up) and a 50%-crit
rat test pins the statistical behavior. Rewards landed on wins: XP via the
upstream formula (level penalty 1.0/0.7/0, monster multiplier normal 1.0 /
elite 1.4 / boss+raid 2.0, wisdom bonus 1 + wisdom × 0.001), gold uniform in
`[min_gold, max_gold]`, and drop rolls at 1-in-`rate` — pinned from the
OpenAPI spec ("Chance rate. (1/rate)") — scaled by the prospecting bonus.
Monster effects landed, decoded from the `/effects` catalog: burn, poison,
healing, reconstitution (every X played turns, per the catalog), lifesteal,
void_drain, berserker_rage, frenzy, greed, barrier, sun_shield,
enchanted_mirror, corrupted, protective_bubble — each unit-tested with a
pinned scenario; `shell`, `guard`, `healing_aura` and `vampiric_strike` are
decoded as hero rune effects (simulated in group fights, see below). Antipoison potions are now live too (drunk while poisoned).
The engine is live at runtime, not just in the harness: the fighter's task
gate (#3) simulates 30 battles before accepting any fight, and the
gear decisions (#8) rank candidate sets by the report's mean turns to win.
Interpretation choices for under-specified upstream details (burn decay
linear, void-drain % of current HP, frenzy until end of the bearer's next
turn, corrupted per element strike) are documented on each effect type.
Not simulated: nothing left. Potions are
simulated in team fights too: per-character stacks like 1v1 (boosts at fight
start, restore and antipoison at the start of the turn) plus splash restore,
pinned from the catalog and the official logs: at the start of the turn it
heals the most-wounded *other* character when that one is below 50% HP, never
the drinker. `PotionResolver` answers the bank question: if the fight
already clears the bar its caller demands it needs nothing, otherwise it
greedily adds bank potions until the rate clears that bar or nothing helps
(the raid asks for certain survival).

**Group fight (simulated; the runtime group-up is #4's):** N of our
characters vs one boss. Pinned upstream: the monster targets the
**highest-threat** character 90% of the time and the **lowest-HP** one 10%
(ties: lowest HP, then random); turn order is initiative across every
combatant; group XP uses the **floored average level** of the participants
for the base formula and the level penalty, with each character's own
wisdom bonus applied on top; gold and drops are rolled per character
independently (raid fights use raid rewards).
Landed: `BattleEngine.monsterTargetIndex` (the targeting rule, unit-tested
statistically), `simulateTeamRound` / `runTeamSimulation` (additive: the 1v1
path and its random stream are untouched), and
`TeamSampleBattle`/`TeamSimulationReport` with
per-character XP. The fighter's boss gate (#4 group-up) reads the team
report's win rate like the task gate reads the 1v1 one.

**Hero rune effects (character-side, group fights):** `shell`, `healing_aura`
and `guard` are now simulated, pinned against the official
`simulation/fight` logs. Shell activates once per combat at the start of the
bearer's turn below 40% HP (boss/raid fights only), granting +40% resistance
to all elements for 3 of the bearer's turns (crit applies before resistance,
as upstream: 14 → 8, crit 21 → 12). Healing aura, at the end of every second
bearer turn, heals each other living ally for 10% of their max HP, clamped to
their missing HP and never the bearer. Guard activates at the start of the
bearer's turn while an ally is below 50% HP, protecting the lowest-HP-percent
ally and redirecting 50% of its damage to the bearer until the bearer's next
turn, at most 3 times per combat (official: 28 of 56 damage redirected, 42
of a 84 crit turn). Vampiric strike, after a crit that dealt HP damage, heals
the lowest-HP ally for 30% of the HP damage dealt that turn (floored;
official 95 → 28, 35 → 10), at most once every 3 turns and never the
bearer.

Engine note (2026-12-28): runes are now **worn** per the #8 group-fight
doctrine, so their keywords show up on the trio's snapshots. The four hero
keywords above are simulated; a rune carrying a **monster-side** keyword
(`burn`, `lifesteal`, `healing`, `frenzy`, `greed`, `enchanted_mirror` —
e.g. the bank's `burn_rune`) is **not** applied to a hero by either engine
path (`MonsterEffect` decoding runs for the foe only). The gates are
therefore pessimistic when such a rune is worn — unseen offense shortens
no survival, and unseen sustain heals nobody — which is the safe direction;
simulating character-side monster keywords is a follow-up if a gate ever
needs the honesty.

Open questions: none.

## 8. High-level services

**Status:** done

Intent-level services between the raw API client and the pilot loops: callers
say what they want ("move to the nearest bank", "move to this tile") and the
service resolves the destination and paces the API calls. They take the
character's current data as given (the caller owns freshness) and return the
post-action character data.

Landed: `services/MovementService` — `moveTo(character, tile)` (exact tile,
no-op when already parked there, **every move pins its destination map id** —
a bare x/y is resolved by the game against the character's live layer, which
a stale snapshot silently retargets, the 596 of 2026-12-30; a move refused
with 595/596 re-reads the character live and re-plans once),
`moveToNearest(character, contentType, code?)` (nearest tile hosting the
content, optionally content-code filtered) and `moveToNearest(character,
contentCode)` (code alone — the game resolves the type, e.g. "chicken";
verified against the live OpenAPI spec that `content_code` filters `/maps`
independently of `content_type`). Nearest-tile lookups prefer the
character's current layer and follow `/maps` pagination; a bare lookup with
no filter is refused (it would fetch the whole world). `JobInitializer`'s
inline nearest-bank logic refactored onto it — all tested against a mock
transport. `transition(character)` executes the transition hosted on the
character's current tile (cave/dungeon entrance), guarding against a tile
without one using live tile data before any action fires.

Routing landed — **exact, over the pre-rendered world graph** (the old
same-layer heuristic is gone): `world/MongoWorldGraph` syncs the whole `/maps`
catalog once into Mongo (`world_tiles`: canonical tile payload + walkable
grid id, connected components computed by `computeGrids` — blocked tiles are
walls, restricted tiles never join standard grids). Boots after the first
sync read the graph from Mongo, never from the game; `refresh()` re-renders.
`travelTo(character, target)` + `planRoute` plan over grids: a walk is only
ever emitted within one walkable grid, transitions are the only cross-grid
edges — `Walk`/`Through` legs. The grid connectivity itself is pre-rendered
in the graph: `gridNeighbours` (the a→b, b→c, c→d edges derived from
transitions) and all-pairs shortest chains (`gridPath`) computed once at
load, so planning a route is a chain lookup plus the nearest entrance per
hop — no per-move searching. `planGridRoute(character, target)` answers the
connectivity question directly: `[a, b, c, d]` = "to go from a to d, pass
through b and c". A planned route cannot hit 595 "No path available" (the
game's A* sees the same obstacles we pre-rendered); blocked/unknown tiles
and unreachable grids fail loudly before any character action. Access
*conditions* on tiles/transitions (gold, items, achievements) are still the
game's to enforce at execution time — 496 "Conditions not met".

Wiring convention decided: classes we own are component-scanned via Spring
stereotypes (`@Service` on `MovementService`, `JobInitializer`,
`CharacterInitializer`); `GameApi` stays a `@Bean` factory method
(`GameApiConfiguration`) as the config-bound boundary, and
`EngineConfiguration` keeps only beans with special lifecycle handling
(`CharacterManager`, destroy method).

Landed: the production services, split by one rule — **a high-level service
never calls the game API, only lower-level services do**:
- low-level (`services/`): `BankService` (at-bank deposits/withdrawals,
  movement-agnostic; a withdrawal that lacks room deposits the bag first),
  `GatheringService` (one harvest; `gatherUntilNearFull` and
  `gatherUntil(target)` capped at the unload threshold — each drop takes its
  own inventory slot, the game stacks only in the bank, so "until near full"
  terminates), `CraftService`
  (recipe from the item catalog,
  per-craft material math, workshop tile code = craft skill, the craft
  call) alongside the existing `MovementService`;
- high-level: `ProductionService.work(character, position, craftGoal?)` —
  walk to the work position, gather up to the unload threshold
  (`InventoryFill.target` — 80% of the bag, leaving room for the crafted
  output and the bank trip), optionally walk
  to the nearest workshop and craft (an explicit quantity must be covered
  by the bag — a shortfall fails loudly before any walk or craft fires; a
  null quantity auto-sizes to what the bag holds, which is what a
  continuous loop wants), then store everything at the nearest bank.
  `JobInitializer`'s inline deposits were refactored onto
  `BankService` — its post-state now comes from the action responses, no
  refresh fetch.

Decided: gathering is the *gatherers'* material source; the crafter works
**bank-first** (`ProductionService.craftFromBank` + `BankService.contents`,
the paginated account read) and gathers only a shortfall himself when the
bank runs dry — the withdraw primitives in `BankService` are what made
Renoir's starter possible (see #3).

Landed since: **equip-for-task** (`TaskGearService` + low-level
`EquipmentService`): every pass starts with a cheap gear re-check against
the shared bank — the non-fighters wear the best **wisdom** gear (crafting
AND gathering XP scale with wisdom), and the fighter's wisdom-vs-combat
choice is arbitrated by the battle simulator against the task monster:
**wisdom only when it still wins 100% of the sample and the mean turns to
win does not increase** (the report's new `turnsToWinMean`) — killing
faster beats
winning marginally more often. The fighter's combat set is ranked **against
that monster's resistances** (`GearScoring.combatAgainst`), so a resisted
element never wins on raw stats. One bank trip per upgrade: withdraw, one
equip call, bank the replaced pieces; a full no-op when nothing beats what
is worn.

Landed since (2026-12-28): **group-fight gearing by role**
(`TaskGearService.equipGroupFightGear` + `GroupFightRole`, wired into the
#4 boss rendezvous and the #9 raid prepare): the crew does not dress
identically for a shared boss. Upstream, the monster strikes the
**highest-threat** character 90% of the time (ties: lowest HP, then
random), so the crew splits by pilot role —
`CharacterRole.groupFightRole`: the fighter (Cloud, the leader) **tanks**,
everyone else **strikes**. The tank wears the bank's best defensive kit
against that boss — each resistance scaled by the share of the boss's
attack carried by its element (`GearScoring.tankAgainst`: resisting what
the boss never swings is dead weight), HP and threat at face value — plus
the bank's best protection rune; its **weapon stays scored for attack** (a
tank that never swings contributes nothing to the ≥90% win gate the
rendezvous is gated on). A striker wears the best attack kit against that
boss plus the best offensive rune (`GearScoring.rune` sums the keywords the
role fights for; sustain keywords count for both roles — the healing aura
never heals its bearer, so on a striker it is pure team value). The rune
slot is dressed by this pass and **only** this pass: a rune is a combat
ability whose keywords matter in group fights, with no out-of-combat
downside, so a worn rune stays on between fights instead of churning the
bank (solo passes never touch the slot). Runes are bank stock like any
gear: when a withdrawal shortfalls — 478, or the 404 "item not found" the
game answers once another character took the last copy between the
decision and the trip, e.g. two strikers racing for one attack rune — the
pass re-decides **once** on the resynced bank state
before failing — the leftover rune gets worn instead of idling the
rendezvous on a stock race.

Landed since: **gather N × item** (`ProductionService.gather(character,
position, itemCode, quantity)`): harvest a quota at the resource tile, and
whenever the bag reaches its unload threshold, walk to the nearest
**available** bank
(`MovementService.moveToNearestAvailableBank`), deposit everything (gold is
kept — a bank's access may cost it) and walk back to keep gathering. Bank
availability is the tile's access conditions evaluated against the
character snapshot where they can be (gold and carried items), and a bank
the game refuses with 496 "Conditions not met" is skipped for the next
candidate. The quota counts the whole run (banked bags included), and a bag
at the threshold holding none of the target fails loudly instead of banking
junk forever.

Landed since: **fight-at-nearest** (`RoamingCombatService`) — grind a material
by fighting the nearest monster that drops it. The drop query resolves the
monsters (`GET /monsters?drop=`), the pre-rendered world graph gives their
tiles (same layer first, then Manhattan distance; bosses are never roam
targets) and the local battle simulator's certain-wins gate (`SimGate`:
100% over 30 battles) gates each
candidate before any travel. The run then travels there, rests under 55% HP,
fights until the requested quantity is carried, banks a full bag and walks
back, and ends emptied at the bank. It is wired as work, not as a lone mode:
the crafter routes a shortfall nobody gathers but a monster drops to the
fighter, and the fighter serves that chunk (banked progress reported) before
its task pass.

Decided: move failures keep their two current sources. Planning failures stay
`IllegalStateException` — they are bugs (stale world graph, wrong caller
filter), not conditions to recover from. Game refusals stay the API client's
`GameApiException`/`GameError`; a caller that cares about a status code
catches it (as `moveToNearestAvailableBank` does for 496 "Conditions not
met"). No typed movement error layer. (The world-sync timing question is
settled too: `refresh()` is pinned at boot by the start-up routine, see #1.)

The stubs below come from the main↔v2 comparison
([feature-comparison.md](feature-comparison.md) §4): capabilities `main`
already runs that `v2` does not. They are detailed one at a time, like every
other feature.

## 9. Raids

**Status:** done (v1)

Scheduled cooperative boss encounters, separate from #4 group-up on
purpose: a raid shares ONE boss HP pool across every player on the server,
follows an upstream schedule, and pays rewards through pending items.

Upstream truth (https://docs.artifactsmmo.com/concepts/raids/):
- Raids open on specific UTC weekdays/hours for a limited duration; the
  catalog (`GET /raids`) carries the schedule, status
  (`upcoming`/`active`/`finished_*`), shared `remaining_hp` and the next
  opening (`GET /raids/{code}`, leaderboard at `GET /raids/{code}/leaderboard`).
- To join, a character stands on a map whose content type is `raid` while
  the raid is active and fights normally (`POST .../action/fight`), with up
  to 3 of our characters on the same raid map.
- A raid fight is won by surviving all 100 turns OR finishing the boss;
  only won fights deduct damage from the shared HP pool.
- Rewards: `damage_rewards` per `damage_per_reward` points (capped by
  `max_rewards`) and a leaderboard share, both delivered to pending items
  after the raid ends. The leaderboard is account-based: all our characters'
  damage counts once.
- Websocket `raid_started` / `raid_ended` notifications exist upstream
  (#5), but we deliberately **do not subscribe**: the schedule keeps us
  ahead of the events.

Live catalog (read 2026-12-08) — two raids on complementary days, both
opening at 21:00 UTC for 12 hours:
- `god_of_the_sun` (boss `sonnengott`) — Mon/Wed/Fri, 2,000,000 shared HP,
  two Lava Underground raid maps;
- `enchanted_fairy` (boss `pixie`) — Tue/Thu/Sat/Sun, 1,200,000 shared HP,
  one Enchanted Forest raid map.

Raid plan v1 (decided):
- **Schedule from the catalog.** On boot, read `GET /raids` (free read) and
  arm one timer per raid opening from its `schedule` (`weekdays`,
  `start_hour_utc`/`start_minute_utc`, `duration_hours`) and `next_start_at`.
- **Five minutes before the opening, simulate.** Run the battle simulator
  on our team against the raid's boss (`monster` on the catalog entry),
  with the bank potions that make the difference. If the team cannot survive
  even with them, ignore that instance. If it survives, prepare (equip
  group-fight gear by role — the fighter tanks, the two helpers strike,
  runes included, see #8 — and the resolved potions from the bank, heal to
  full) and travel so the team stands on a raid map (content code = raid
  code) and fights.
- **Already started → ignore.** A raid whose opening has passed is never
  joined; we wait for the next one.
- **Survive over damage.** The goal is damage, but never at the cost of a
  death: a dead character is returned to spawn. Only fights that survive
  all 100 turns (or kill the boss) count.
- **Team:** the fighter plus two mates, at most 3 of our characters on the
  same raid map (upstream cap).
- **Rewards:** the raid pays into pending items after it ends; the crafter
  claims them at the start of his loop (see below).

Decisions:
- **Team** — the fixed group-up trio: fighter (leader) + crafter +
  woodworker.
- **Survival gate** — 100% or nothing: 30 simulated team battles against
  the raid boss, and any loss at all skips the raid.
- **Gate metric** — survival, not kills: a battle counts when all three are
  alive at the end (the 100-turn cap included), matching a raid fight's
  "survive all turns OR finish the boss" rule.
- **Raid potions** count in the gate: when the naked team is not at 100%,
  `PotionResolver` greedily resolves bank potions on the survival metric,
  and the resolved stacks are withdrawn and equipped into the utility slots
  before the fight. No plan reaches 100% → the raid is skipped.
- **Fight cadence** — rest after every raid fight, then enter again; the
  loop runs while the raid is active.
- **Non-participants** keep their normal jobs during a raid.
- **Overlapping raids** should not happen (complementary schedules), but
  if two are open the higher-level one that passes the gate wins.
- **Reward claiming belongs to the crafter loop**, not the raid run:
  every pass starts by banking his bag and gold, then claiming every
  pending delivery and banking it.

Landed: `pilot/RaidService` (catalog scheduler + per-pass step),
`RaidEncounter`/`RaidPhase`, `survivalRate` on the team simulation report,
`PotionResolver`'s metric parameter, `TaskGearService.equipCombatGear`
(and, since 2026-12-28, the role-split `equipGroupFightGear` for the raid
prepare — #8's doctrine),
`services/PendingItemsService` (pending list + claim), the crafter's
start-of-pass housekeeping, the JobEngine priority (a raid outranks world
events for the trio) and the BootRoutine start-up step.

Follow-ups: no live validation is planned (deliberately not pursued); anything
a live run surfaces is treated as a bug (logged and pinned in
[bugs.md](bugs.md)). The run state is
exposed to the front-end on `GET /report/raids` (#6): raid/boss codes and
names, phase (PREPARING/FIGHTING/RESTING/DONE), leader, participants,
ready/rested sets, fight count, arming time, target map and the gate's
potion plan.

## 10. Grand Exchange

**Status:** done (manual v1)

The GE is **not** part of the autonomous base logic: no job buys or sells on
its own. It is a **manual action** driven from the front-end: a typed REST
endpoint queues a GE task for the alchemist (Aerith), and her loop runs it at
the Manual priority level (#12) ahead of her job pass.

- **Task shapes** — the five GE actions mirrored 1:1 (`buy`, `fill`,
  `create_buy`, `create_sell`, `cancel`): the front-end browses the market,
  the backend executes. Fields per action are validated at submission.
- **The alchemist's pass** — fresh character, release any work-chunk lock the
  interrupted pass held, bank everything, withdraw what the action needs
  (the order's gold for buys, the items for sells), travel to a GE tile, run
  the action, bank the proceeds.
- **Interrupt** — submitting flags the alchemist ([InterruptFlag]); the
  running action completes, the pass unwinds, and the next pass runs the GE
  task before anything else (action-granular, like group-up).
- **Outcome report** — every task is reported (`ManualTaskReport`, the manual
  lane's one report): QUEUED on submission, RUNNING while it executes, then
  DONE with the transaction summary or FAILED with the API's cause.
  `GET /commands/grand-exchange` serves the recent GE tasks, newest first.
- **Fire-and-forget** (#12) — the queue is in memory: a restart drops it.
  A failed task is reported and dropped, never retried (a retry after a
  completed GE action could double it).

Landed: `command/GeAction` (the five actions), `command/ManualCommand` (the GE
fields + validation), `command/CommandController`
(`POST/GET /commands/grand-exchange`), `pilot/ManualTaskService` (the general
manual lane since #12: GE, merchant, gather, fight, grind) and the JobEngine's
Manual-first priority step. Since the audit Phase 2b split, what an order
*does* lives with its family — `pilot/ManualFieldOrders` (gather, fight,
group-up, grind, craft), `pilot/ManualMarketOrders` (merchant buy/sell, bank
use/destroy) and `pilot/ManualExchangeOrders` (the GE round trip) — while the
lane keeps the queue, the reports and the routing.

Decided: no retry policy (a failed task is reported and dropped), no
submission-time pre-checks (a bad command is the caller's mistake, PEBKAC),
and no special handling of a command submitted while another runs. No live run
was made; a failure in real use is treated as a bug.

## 11. Merchant trading

**Status:** done (v1)

NPC merchant trading as an autonomous path: sell the bank items a merchant
wants, buy what only merchants sell, remember one-time purchases, and
resolve fixed merchants for materials. `main` has the trading service, the
purchase registry and REST missions; `v2` now has the buy/sell errands, the
crafting integration, the manual front-end flow and the temporary-merchant
reaction (the purchase registry is dropped, see below).

Two crafting-facing requirements:

- **Merchant-only craft materials are bought autonomously.** When a craft
  needs an item that only a merchant sells, the character buys it herself
  when she holds the prerequisite (the currency, or the materials to trade);
  when she doesn't, she obtains the prerequisite first. This extends the
  cheapest-in-time planner (#8): a need no gatherer can supply becomes a
  merchant errand before it becomes a boss hunt.
- **Everything else is manual for now.** Items purchasable with gold or
  another currency are bought by hand through the front-end: the backend
  exposes the merchant listings and a typed buy command (§12's command
  shape), and the front-end submits it. That is the first front-end write
  path (the report front-end is read-only today); autonomy there waits until
  the manual flow is proven.

**Temporary merchants.** Some merchants only exist during an event. When one
is declared (#5's event stream), the crafter answers it and sells the bank
items that merchant buys and no craft uses (golden egg is the example). One
item code is sold per pass (a bank stack can be big); the event is skipped
when nothing is sellable, so it never starves the job.

Decided:
- A merchant-only material is an autonomous buy while a gatherer-available
  one stays a gather job.
- Non-craft purchases stay manual through the front-end for now.
- A temporary merchant is **sell-only**, and "unused" means unused by any
  item recipe (task/quest items are not considered yet); gear whose recipe
  chain cost a task-only material is never sellable either (the owner's
  doctrine, 2026-12 — equipment, not scrap).
- **Task coins are never a merchant currency** (the owner's doctrine,
  2026-12): the tasks trader's listings are invisible to every buy path,
  automatic and manual — coins are spent at the task master's exchange
  alone (`TaskExchangeService`, see #3's fighter cycle).
- **No one-time purchase memory**: the API exposes no stock or one-time
  signal per listing, so a registry would either block repeatable buys or
  only record failures. A refused purchase is reported and dropped like any
  other task; revisit if the API ever exposes stock.
- **No gold grinding**: a craft whose merchant price the bank cannot pay is
  abandoned (the material is skipped for the rest of the process); retrying
  money we don't have every pass is pointless, and a restart re-evaluates.

Landed:
- `services/MerchantService` — seller lookup, affordability across carried +
  banked currency, and the purchase errand: withdraw the currency, travel to
  the merchant, buy, bank the purchase. Tasks-coin listings never surface
  (see the doctrine above).
- `CraftSourcing.acquireOwn` / `buyFromMerchant` use it in the
  crafter's shortfall path: a material no crew member produces is bought when
  a merchant sells it, and a gatherable currency item is ground first
  (delegated when a crew member produces it, self-gathered otherwise). A gold
  shortfall abandons the material for the process: crafts needing it are
  dropped without a retry until restart.
- `services/MerchantTradingService` — the sell side: bank items a merchant
  buys that no craft uses (the catalog's `craft_material` filter, cached),
  one code per pass withdrawn (at most one unit per inventory slot, so it
  always fits), sold, proceeds banked.
- `WorldEventPriority` answers NPC merchant events with the crafter and that
  sell pass (#5's event lane).
- Manual flow: `GET /report/merchant-items` exposes the NPC listings
  (filters by code, merchant, currency; paginated), and
  `POST /commands/merchant-buy` / `POST /commands/merchant-sell` take
  `{npc, code, quantity}` queued for the alchemist at the Manual priority,
  with `GET /commands/merchant-buy` serving the buy reports filtered from the
  manual lane's feed (`ManualTaskService`: one errand per pass,
  fire-and-forget, no retry). The front-end has its first write path.

Open questions: none.

## 12. Human command & priority

**Status:** done (v1) — the general manual lane (GE, merchant, gather, fight, grind, group-up) with waits, cancel and idempotent submits

A way to steer the bot at runtime instead of only reading it. `main` has a
mission system with `DEFAULT < AUTOMATIC < HUMAN_ORDER` priorities: a human
mission preempts a running job, runs sync or async, and the default
behaviour restarts afterwards. `v2` has the action-granular interrupt seam
(`InterruptFlag`), the **Manual** priority level above the world-event ladder
(#5), and a typed REST command shape; the general mission queue and sync/async
results are still open. This chapter also owns the manual group-up command #4
mentions and decides whether a human order survives a restart (see #17).

Decided:
- A typed REST endpoint is the command shape, and a human order does not
  survive a restart (fire-and-forget like a group-up call) — only the
  server-side task does (see #17).
- **Orders route by role by default**: the front-end says what to do and the
  backend picks the crew member that owns it (gather → the resource skill's
  gatherer; fight/grind → the fighter; merchant → the alchemist). An optional
  `character` field overrides the routing when the human wants one specific
  crew member.
- **One order per pass, fire-and-forget, no retry.** Every order is reported
  (`QUEUED`/`RUNNING`/`DONE`/`FAILED`, the outcome or cause in `detail`) and
  the last 50 are served; a failed order is dropped and the job resumes.

First concrete command landed: the manual GE task (#10) —
`POST /commands/grand-exchange` queues it for the alchemist and interrupts
her pass; the JobEngine's Manual priority level is that step. The manual
merchant purchase (#11) followed the same shape, and both are now order kinds
of the one manual lane below.

**The general manual lane (landed).** `ManualTaskService` holds one in-memory
FIFO of `ManualCommand`s (`code`, `monster`, `npc`, `quantity`, `action`,
`orderId`, `price`, `character`; each order validates only its fields) and runs
at the Manual priority ahead of raids and world events, oldest order first
across every kind. Routes:

- `POST /commands/grand-exchange` `{action, orderId?, code?, quantity?, price?}`
  — one GE action (#10);
- `POST /commands/merchant-buy` / `POST /commands/merchant-sell`
  `{npc, code, quantity}` — one merchant errand (#11);
- `POST /commands/gather` `{code, quantity?}` — gather the item at the
  resource that drops it; no quantity = one full bag;
- `POST /commands/fight` `{monster}` — one fight against that monster;
- `POST /commands/group-up` `{monster}` — assemble the crew on that boss
  (the explicit group-up, no fight order);
- `POST /commands/grind` `{monster, code, quantity}` — fight that monster
  until `quantity` of that drop are banked;
- every order accepts an optional `character` overriding the routing;
- `GET /commands/manual` serves every recent order; `GET /commands/grand-exchange`
  and `GET /commands/merchant-buy` filter it by kind;
- `GET /commands/manual/{id}` serves one order; `?wait=true` (bounded by
  `timeoutSeconds`, default 60, max 300) waits for it to end, so the
  front-end can await an outcome instead of polling;
- `DELETE /commands/manual/{id}` cancels a still-queued order (200 with its
  `CANCELLED` report, 404 unknown, 409 already started or over);
- every POST accepts an `Idempotency-Key` header: a retried submission
  replays the original order's report instead of queuing a second one, and
  reusing a key for a different order is a 400.

Execution decisions:
- **A boss fight is a group-up.** Both `fight` on a `boss` and the explicit
  `group-up` order post a `GroupUpCall` for the fighter + crafter + woodworker
  through `GroupUpService.requestBoss`, gated by the same 3-member simulation
  (100% over 30 battles, `SimGate`). Raid bosses are refused: raids belong to #9.
- **Combat is simulation-gated.** A solo fight or grind only fires when the
  local engine predicts 100% wins over 30 battles (`SimGate`); an unwinnable order fails
  with the reason instead of dying. The grind's quota counts the named drop
  (the monster must drop it), banking full bags on the way.
- **Gather dresses for XP.** The order equips the bank's best wisdom gear
  first (gathering XP scales with wisdom), then works the nearest tile of the
  item's resource and banks the haul; a full bag is deposited and the trip
  resumes until the quota is met.
- **Merchant errands are bank-first.** Buy and sell both bank everything, withdraw what the errand needs (the purchase's currency, the sold items), travel to the merchant and bank the outcome; the listing is re-checked at execution.
- **GE tasks keep their own pass** (#10): bank everything, withdraw what the action needs, travel to an exchange, act, bank the proceeds.
- **Bank item actions are manual orders.** `POST /commands/bank-use` and `/commands/bank-destroy` `{code, quantity, character?}` withdraw the ordered units onto the runner at the bank, run the character `action/use` or `action/delete`, and re-bank the units when it fails. A request larger than the free bag is refused with what would fit (no split, no clamp); a stock shortfall fails with what remains; a use is never retried (it could double-apply) and the report names the units left in the bag when even the re-bank fails. Routing defaults to the alchemist (the odd-job runner), overridable like every order.

Open questions: none (sync results, the explicit group-up order and queue
ergonomics all landed; persistence stays #17's question).

## 13. Rate-limit resilience

**Status:** done (v1)

Global pacing and retry beyond the per-character timegate. The API's buckets
(account, data, action, simulation) are per-IP limits, so the five character
loops and the boot's parallel reads share one process-wide `RateLimitPacer`.

Decisions:
- **Header-driven pacing, not a token bucket** (the old open question): every
  response carries `X-RateLimit-{Limit,Remaining,Reset}-{second,minute,hour}`
  with epoch-second resets (verified live). A window reporting zero remaining
  parks every caller until it resets.
- **429 = alert once, wait, retry.** The first 429 of a call is recorded in
  `api_errors` (and increments `artifacts.client.api.errors{status=429}`), every caller
  is parked for `Retry-After` (when sent) or the furthest exhausted window
  reset or exponential backoff (1s, 2s, 4s…), and the call retries up to
  `rate-limit-retries` (3). Past that it fails and the job loop's 10-minute
  policy takes over.
- **A wait is a shared deadline, never a queue:** parallel callers with the
  same reset wait in parallel; a longer reset arriving mid-wait extends it.
  One wait is capped at `rate-limit-max-wait` (5 min), so an hour-window reset
  is re-checked in chunks instead of parking a loop for an hour.
- **Server clock alignment (landed):** `ServerClock` is the local clock plus
  an offset learned from `GET /`'s `server_time` (the server time minus the
  local midpoint of the call, so the round trip is split evenly; a later read
  adjusts the offset by its residual instead of resetting it). One instance is
  shared by every `CharacterTimegate` and the pacer, so cooldowns and window
  resets are computed on the server's timeline. Boot aligns it as its first
  read (#1), and every later server-status read re-aligns. The 250 ms margin
  stays as a jitter allowance around the aligned clock.

Open questions: none.

## 14. Teleportation

**Status:** done (v1) — movement integration; potion restock stays with #21

Use teleport potions inside movement: pick the destination that saves the
most cells (with a per-transition penalty), use it, and keep recall potions
in stock. `main` integrates it directly into its movement service; `v2`
plans over the world graph on foot only.

**Movement integration (landed).** Every `MovementService.moveTo`/`travelTo`
weighs a carried teleport potion against walking, priced in seconds:

- a walked cell and a transition each cost 5 s (`SECONDS_PER_MAP`) — the
  game's movement cooldown is 5 s per tile, and a transition is 5 s too, so
  a transition is priced as one map travelled, no extra penalty;
- drinking the potion costs the game's default 3 s action cooldown
  (`USE_ITEM_SECONDS`);
- a potion's destination is its item's `teleport` effect value (a map id),
  resolved against the persisted world graph; the walk from the landing tile
  to the target is planned like any route (transitions included), so a potion
  landing on another grid is costed exactly;
- the cheapest carried potion is drunk only when its total strictly beats
  walking; when the target is unreachable on foot, any potion that reaches it
  wins;
- after the potion, the rest of the way is walked on foot (no chaining).

Only the inventory is travel stock: an equipped utility potion is a combat
loadout, not travel supply. Item conditions are checked against the snapshot
when they can be answered locally; the game enforces the rest. The teleport
stock is the `ConsumableCatalog` object (see [objects.md](objects.md)): the
production `GameConsumableCatalog` scans the item catalog once (consumable and
utility types) and caches code → destination, and the inert `Empty` source
keeps movement working (it just walks) where travel isn't the subject.

**Travel stock (landed).** Every bank visit tops the travel stock up:
`BankService` keeps up to 2 teleport potions of each kind in the bag (the
surplus feeds the shared bank reserve) and, after every mutating bank call,
withdraws what is missing back to 2 from the bank (bank stock and free bag
units allowing) — any passage at a bank leaves the character ready to
teleport, not only the task-completion one.
`ConsumableStockService.bankAndRestockTeleports` is the named intent of the
fighter's task cycle, a thin alias for the same deposit.

Decisions:
- **Seconds, not cells** — time is the currency of the trade-off, and 5 s per
  map is the game's own pricing; a potion must strictly save time.
- **Once per travel** — chaining potions could only re-plan an already short
  walk and risks loops.
- **Restock is not movement's job** — keeping recall (and the other teleport)
  potions in stock is alchemist production (#21).

Open questions: none blocking.

## 15. Achievements management

**Status:** done (v1) — endgame policy landed

Achievements are account-wide objectives: progress from every character counts
for the same account. Each achievement holds one or more objectives of a type
(`combat_kill`, `combat_drop`, `combat_level`, `gathering`, `crafting`,
`recycling`, `task`, `use`, `npc_buy`, `npc_sell`, `favor`) with an optional
target and a total; the achievement completes when every objective does, and
its rewards arrive in pending items. Reads: `GET /achievements` (catalog) and
`GET /accounts/{account}/achievements` (live progress).

**Endgame policy (landed).** Once the crafter reaches the server's max
character level (`GET /` `max_level`, 50 today), the crew switches to clearing
the achievements:

- the **crafter keeps his own job**: crafting the crew's high-end gear for the
  final bosses stays his priority;
- **material work for the crafter pre-empts achievements**: a character with a
  queued or locked chunk runs its normal job pass and serves it, then goes back
  to grinding;
- everyone else works one claimed objective per pass;
- when every achievement is complete, the crew is **notified** (one log line)
  and **stopped** (`CharacterManager.stopAll`). The application stays up; the
  character loops do not.

**How one objective is worked.**

- `AchievementTracker` reads the account list once per TTL (60 s) and is
  invalidated after every worked step; it flattens the open objectives.
- `AchievementPlanner` resolves each objective against the catalogs and the
  character's own levels (gathering level vs the resource's, craft level vs the
  recipe's, soloable vs boss vs raid boss), ranks the role's own objective
  types first and then the smallest remaining count, and claims the chosen
  objective for the pass (released when the pass ends).
- `AchievementWorker` routes the step to the service that already owns the
  activity: gather → nearest resource tile + one harvest; kill/drop →
  `RoamingCombatService` for solo monsters, `GroupUpService` for bosses; craft
  → `MaterialCrafter.craft` (`CraftSourcing`, the same material ladder as
  gear); use →
  withdraw (or craft) one, use it, bank; buy/sell → the NPC merchant errand;
  task / combat level → the task cycle; recycling → recycle one banked
  equipment; favor → the seasonal altar (accept or complete an offering the
  bank can pay).

Decisions:
- **Endgame is a priority step, not a job** (like the raid and group-up
  passes): it runs before the character's job in `JobEngine` and says whether
  it owned the pass, so the loop, retry and interrupt semantics are untouched.
- **The crafter is never diverted**: achievements are the *others'* default;
  his progression is the endgame's main line.
- **Help wins over grinding**: pending material work for the crafter always
  falls through to the normal job.
- **No more stock by default**: a character with no plannable objective idles
  15 s and retries, instead of falling back to its production job.
- **Only the server's own cap**: the trigger is the crafter's character level
  against `max_level` from the server status (cached; 50 when the read fails).
- **An empty achievement read is not completion**: the live catalog is never
  empty, so an empty answer is a bad read and never stops the crew.

Open questions: none blocking.

## 16. Recycle for leveling

**Status:** done (v1) — craft-and-recycle in the crafter's grind

Leveling crafts are recycled straight away: the grind crafts the
cheapest-in-time recipe from the bank, then recycles each product at the same
workshop so its materials come back and pay for the next craft
(`ProductionService.craftFromBank(..., recycle = true)`, `RecyclingService`).
Gear crafts are never recycled — the crew keeps what it wears.

- **What a recycle returns** (official recycling page): `floor((recipe units
  − 1) / 5) + 1` materials, minimum 1, chosen randomly from the recipe.
- **Enhanced mode** recovers 30% more (rounded, capped at the recipe's units)
  for `recipe units × quantity × gold per ingredient`, priced by the item's
  level bracket (5/10/15/20/25 gold at levels 1-20/21-30/31-40/41-45/46+). The
  gold is withdrawn from the bank before the craft; leftovers are
  deposited after.
- **Enhanced whenever the bank can pay** (owner's call, 2026-12): the
  enhanced gold is paid even when the 30% rounds away on a small recipe
  (1.3 → 1) — every extra material matters more than the gold, which the
  crew's stock of it covers. The gold is withdrawn **before the craft**, so
  each cycle goes pocket-the-gold → craft → enhanced recycle. A bank (plus
  carried gold) that cannot pay falls back to plain: the action would fail
  on unpaid gold, and a plain recycle still returns the materials.
- **The pass is capped**: recycling can feed a recipe forever (a one-material
  recipe exactly does), so a grind pass runs `GRIND_CYCLES` (10)
  craft-and-recycle cycles and ends; the next pass re-plans and continues.
  When the bank runs out of materials, the one-shot self-gathered top-up still
  ends the grind (also recycled).

**Loop-start cleanup (landed).** Before the gear stock and the grind, a
crafter pass recycles the bank's obsolete equipment. The yardstick is his
**craft level** — the lowest of weapon/gear/jewelry crafting, the same
bottleneck #3 watches: a crafted, recyclable equipment piece (a gear-slot item
with a recipe of those three skills) more than ten levels below it can no
longer be worn usefully, so up to ten units per pass are recycled at the
workshop of their craft skill (lowest level first, enhanced when the bank
can pay) and the materials are banked. The bank stops
silting up with gear nobody needs, and the recovered materials feed the same
pass.

Decided: recycling stays in the grind (a leveling mode), not the
cheapest-in-time planner, and the planner deliberately does not price the
recycle action's cooldown (it would only reorder the ranking). Open
questions: none.

## 17. Persistent bank state

**Status:** done (v1) — the bank cache persists; reservations stay open

The bank is the crew's shared cupboard and a pass reads it many times (banked
progress before/after, gear checks, crafting shortfalls): re-reading
`/my/bank/items` every time drained the data quota. The bank is now cached
locally in Mongo, one document per account.

- **The collection** — `bank_state` (`bank/BankStateRecord`): `items` (item
  code → quantity), `gold`, `syncedAt`. One document, id `account`, replaced
  atomically on a full sync. Served by `bank/MongoBankState`; `BankService`
  exposes it as `contents()` / `gold()`, so every caller (the report API
  included) reads locally.
- **One sync per process** — the first bank interaction of a process reads the
  whole bank once (all `/my/bank/items` pages + `/my/bank` for gold), persists
  it and flips the in-process flag; afterwards Mongo alone answers. A restart
  pays one free read, never a per-read cost (`main` syncs unconditionally
  every boot; the lazy first touch is the same read without a boot hook).
- **Kept exact by the actions themselves** — every successful deposit or
  withdrawal applies its server-confirmed delta to the local state under one
  mutex: the moved `items` of the response and the gold amount. Deltas are
  order-independent, unlike the response snapshots (parallel characters can
  get responses out of order).
- **Resync is the repair path** — any failed bank call resyncs the collection
  from the game before rethrowing the original error (a failure is the signal
  the cache may have drifted: GE fills, pending items delivered to the bank,
  an out-of-process change). A resync failure is logged, never masking the
  bank error, and a state-write failure is logged and leaves the next read to
  resync. It should not happen, but the game is authoritative.
- **The bank shape is cached too** — `BankService.shape()` (slots, expansions,
  next expansion cost) keeps its `GET /my/bank` answer for 10 minutes and drops
  it right after an expansion purchase; reading it on every pass was pure
  quota burn (docs/bugs.md, 2026-12-22).
- **No reservations yet** — two characters can still race for the same stack;
  the cache only makes the reads free and exact. The work queue stays
  in-memory: only the bank cache survives a restart (a cache, not source of
  truth).

Decided: **withdraw reservations do not persist** through an app reset (in
memory, with an expiry, is enough) and **neither does the work queue** — a
restart rebuilds it from the live state (the requester reconciles its chunks
every pass). Only the bank cache is persisted.

Open questions: none.

## 18. Front-end push channel

**Status:** done (v1)

Server-sent events (SSE) from the report API to the front-end: the browser
subscribes once and receives state as it changes, instead of polling. The
channel is one-way (server → browser); everything the front sends stays
plain HTTP on the existing REST endpoints (#10–#12).

Decisions:
- **SSE, not WebSocket** (the stub's first question). The front only needs
  push; its writes are already REST. SSE is native in the browser
  (`EventSource`), reconnects on its own, rides plain HTTP (no protocol
  upgrade, so the deployment's reverse proxy needs no special route), and
  Spring MVC serves it with `SseEmitter` (the app is servlet-based, not
  reactive). A WebSocket/STOMP channel would add a dependency and a
  bidirectional channel nothing uses.
- **Snapshots, never deltas** (the second question). Every event carries a
  complete state the client replaces wholesale: for a character, the entire
  character object the backend already receives from the game websocket
  (`account_log`'s `content.character` — the shape `artifacts-front`'s
  `ArtifactsCharacter` already mirrors). Everything about a character is in
  one object, a few KB per event. The client keeps no merge logic, applies
  one assignment, and a missed or late event can never leave it out of sync
  (the next snapshot heals it). No diffing code on either side. Deliberately
  not the reduced `CharacterStatus` view: the stream is a transport swap for
  the live UI, not a UI rewrite; the polled pages keep their display DTOs.
- **One-way stream, HTTP writes.** Commands (GE, merchant, gather, fight,
  grind, group-up) keep their typed REST endpoints (#10–#12); nothing is
  ever sent up the stream.
- **The stream adds no game reads.** The snapshot state is fed by what the
  world listener (#5) already receives: every `account_log` carries the
  character's full state, so the stream re-publishes it. On subscribe (or
  after a restart, before any log arrived) the initial snapshot falls back
  to one fresh free read per missing member through the normal rate-limit
  pacer (#13).
- **Endpoint and events.** `GET /report/stream` (`text/event-stream`):
  `event: character` with the full character JSON as `data:` — one event per
  roster member on connect, then one per later `account_log` of that member.
  A heartbeat comment every 30 s and a `retry:` hint keep proxies from
  closing an idle stream. Other report surfaces (queue, raids, history, …)
  keep polling in v1 and may join later as new event names, each carrying
  the same JSON as its REST endpoint.
- **Reconnect is the client's job.** `EventSource` retries by itself; since
  every event is a full snapshot, no `Last-Event-ID` replay buffer is
  needed. A dead stream degrades to the existing polling (#6).
- **Slow clients are dropped, not buffered for everyone.** A failed or
  timed-out emitter is removed; the browser reconnects and gets a fresh
  snapshot. Skipping intermediate snapshots is always safe, which is what
  makes this policy trivial.
- **No auth**, like the rest of the report API (#6): behind the deployment's
  reverse proxy.

Landed: `realtime/CharacterSnapshotStore` (the full character per member, fed
by the world listener's `account_log`), `report/ReportStreamService` (the
subscriber registry, the shared heartbeat that drops dead clients, the
payload encoder keeping defaults and nulls for the front's shape) with its
`SseSubscriber`, and `GET /report/stream` on `ReportController`. Pinned by
`CharacterSnapshotStoreTest`, `ReportStreamServiceTest` (initial snapshot,
full replacement, dead-client drop, payload shape, SSE wire format) and the
world-listener test that an `account_log` feeds the store. The front-end half
lives in the artifacts-front repo's roadmap (`docs/roadmap.md`): its SSE client,
snapshot store and UI wiring are in place and considered done.

Open questions: none blocking.

## 19. Simulation endpoint

**Status:** done

`POST /simulation/local` (`simulation/SimulationController` → `SimulationService`)
exposes the battle simulator over HTTP. The body is a `SimulationRequest`:
`character` and `monster` codes, `runs` (default 100, max 10 000), an optional
`seed` for a reproducible batch, `includeLogs` to keep the sample battle's
narration, an optional `gear` overlay (equipment slot → item code, applied on
top of the live snapshot by `GearEffects.withGear`) and an optional `potions`
utility loadout replacing the equipped one. The response is the flattened
aggregate report (`SimulationView`: win rate, HP left, turns to win,
consumables, XP/gold/drops and the sample battle). It makes only free game
reads and no game action, so the front can fire as many runs as it wants.

The upstream `simulation/fight` relay is not exposed: the front launches local
batches. The front-end's own simulation launcher lives in its repository's
roadmap.

## 20. Metrics coverage

**Status:** done

Metrics beyond the API-error counter, in one facade
(`observability/ArtifactsClientMetrics`) so every call site names a metric the same
way and every tag stays bounded (roster names, order kinds, outcomes, chunk
states). Timers publish a percentile histogram, so Grafana reads p95s with
`histogram_quantile`, not just means. A no-op instance keeps plain-Kotlin
callers (tests, the simulation harness) inert; recording is best-effort and
never fails the call it measures.

- **API latency/rate** — `artifacts.client.api.calls` (timer, `method` + `outcome`:
  `success`/`error`/`rate_limited`/`network`) per attempt in `GameApiHttp`;
  `artifacts.client.api.errors` stays the error counter.
- **Pass durations** — `artifacts.client.pass.duration` (timer, `character`, `kind` =
  `manual`/`raid`/`event`/`group_up`/`endgame`/`job`, `outcome` =
  `done`/`interrupted`/`cancelled`/`failed`) around the one priority step
  that ran, in `JobEngine`; a failure never inherits the label of a step
  never reached.
- **Mission durations** — `artifacts.client.manual.order.duration` (timer, `order`,
  `outcome`) per manual order run in `ManualTaskService`.
- **Combat outcomes** — `artifacts.client.combat.fights` (counter, `result`
  `win`/`loss`, `mode` `solo`/`group`/`raid`), counted where the fight result
  is seen (`CombatService`, plus the group-up and raid call sites).
- **World-event counters** — `artifacts.client.world.events` (counter, `type`, plus
  `undecoded`) and `artifacts.client.world.reconnects`, in `WorldListener`.
- **Loop/thread gauges** (`observability/EngineMetrics`, read live at scrape
  time): `artifacts.client.loops.running`, `artifacts.client.loop.running{character}`,
  `artifacts.client.manual.queue.depth`, `artifacts.client.world.events.active`,
  `artifacts.client.world.listener.running`, `artifacts.client.workqueue.chunks{state}`.

The Grafana dashboard (`monitoring/grafana/dashboards/artifacts-client-overview.json`)
carries the panels that read all of it: API rate/latency/errors, passes by
kind/outcome/p95, loops per character, combat outcomes, world events and
reconnects, manual orders (rate and p95), queue depth, active events,
listener state and work-queue chunks. Alerting stays a deployment concern
(docs/deployment.md).

## 21. Alchemist production & potion stock

**Status:** done (stock v2) — potion and food reserves maintained; the leveling planner landed

From starter gatherer to the crew's consumables supplier. Aerith
(`ALCHEMIST_COOK`) kept filling bags at `sunflower_field` and banking them
raw (`AlchemistCookJob`, `product = null`); this chapter added the crafting
side of the role, the "alchemist product" backlog line.

The stock policy (v1, the crew's reserve in the bank):
- **Every potion is stocked**, whatever its item type: the catalog scan reads
  both `consumable` (teleport potions) and `utility` (combat potions) and
  keeps every `potion` subtype entry.
- **Targets per kind, not one global level**: 400 for healing potions
  (`restore` / `splash_restore`), 200 for teleport potions, 100 for every
  other potion (boosts, antidotes, …). A potion with several effects takes
  the first matching kind, healing first.
- **Half is the trigger**: a kind enters restock only when its stock is
  *strictly below* 50% of its target, and the refill then runs to the target
  (no over-craft: the missing count is capped by the target). The in-memory
  hysteresis keeps a started refill going past half; a restart resumes from
  the half trigger, and a kind that cannot brew 3 times in a row is released.
- **Most depleted first, one kind per pass**: a started refill goes before a
  new trigger, and the next pass continues, so the loop stays responsive and
  every brew is a bounded action.
- **At most 20 units per pass** (`MAX_CRAFTS_PER_PASS`) and never more than the
  bank can pay for right now; when the bank holds none of a material, the full
  batch is requested so the material ladder acquires it ahead.
- **Only what she can brew**: a potion with no recipe or above her alchemy /
  cooking level is skipped (the recipe-less `diabolic_elixir` waits for
  another source).
- **Materials go through the crafter's ladder** (`MaterialCrafter`, the
  `CraftSourcing.craft` seam): bank first, delegate what the crew
  gathers, gather or merchant-buy the rest. A delegated alchemy material is a
  chunk for Aerith herself; the pass then falls through to the starter
  gathering, which serves the chunk, and the next pass brews.
- **Cooking only consumes the bank, alchemy acquires**: a cooking recipe (and
  every intermediate that serves it) never delegates, gathers or merchant-buys
  — it cooks only from ingredients already banked (eggs, meat, fish), so the
  cook never queues work on the bus or wakes a gatherer; a missing ingredient
  is simply retried next pass. Alchemy keeps the shared chunks and the
  gather/buy fallback. The split lives in the ladder, keyed on the recipe's
  skill, so the food stock and the cooking leveling both follow it; the job
  hands the pass to the starter gathering when a leveling cook lands nothing.
- **A shared ingredient is left alone**: when another, non-cooking recipe also
  uses an ingredient of a cooking recipe (eggs that an alchemy potion needs
  too), cooking ignores that recipe instead of consuming the material
  (`CraftPlanner.usedOutside`). Ingredients only cooking uses are cooked
  normally.
- **Banked ingredients are cooked first**: at the start of her pass, Aerith
  cooks the simplest cooking recipe the bank can fully pay for and whose
  ingredients no other trade uses (`CraftPlanner.bankCookChoices`), even with
  the food stock already at its target: it is quick XP and free food. The
  stock policy above then runs as usual on the rest.

Landed: `ConsumableCatalog.potions` (+ `Potion` / `PotionKind`),
`PotionStockPlanner` (the pure policy), `ConsumableStockService.restockPotions`
and the `AlchemistCookJob` pass order (stock first, starter gathering after).
`MaterialCrafter` is also the seam the achievement worker could reuse.

**Food stock and leveling (landed).** `FoodStockPlanner` extends the reserve
policy to food: every cookable food is kept at 100 in the bank (half trigger,
hysteresis, one food per pass) and `ConsumableStockService.restockFood` cooks it
through the material ladder. Banked ingredients decide the order first (wolf
meat already in the bank is cooked before a fish still to be caught), then
heal, then depletion. `AlchemistLevelPlanner` levels her three trades when no
stock needs her: the lowest of fishing / cooking / alchemy (level plus XP
fraction) is trained next — fishing at the best spot her level unlocks,
cooking/alchemy via the cheapest-in-time recipe of that skill (the crafter's
grind ranking, generalized to any skill list). One character holds all three
trades, so "fisher, cook and alchemist" stay level with each other. Gatherers
level through their normal gather pass (it already gathers and crafts the skill
they train); `CraftPlanner.grindChoices(character, skills)` is the seam if they
ever want a separate craft-leveling step.

**Food target removed, bank-aware pass (009, 2026-12-18).** The 100-unit food
reserve and its half trigger are gone (`FoodStockPlanner` and
`ConsumableStockService.restockFood` deleted): the operator wants the cook to
cook what the bank offers, not wait for a number.
`CraftPlanner.bankCookChoices` keeps every bank-paid recipe (zero-XP food
included, shared ingredients still excluded) and `AlchemistCookJob` works them
in rotation (`CookRotation`); the potion reserve policy is unchanged. Cooking
is batched: one craft action of as many units as the bank pays for and the bag
carries at the 80% unload threshold, instead of repeated one-unit crafts. The
same
change makes her leveling ranking bank-aware
(`MaterialCostEstimator.secondsPerUnit(code, stock)`: a banked unit costs a
withdrawal, not a gather), stops the raw sunflower harvest when the bank covers
what her recipes consume (no fixed cap; `AlchemistLevelPlanner.consumableUnits`),
and runs a fishing pass - a task only when she cannot fish yet - when the pass has nothing else to do.

## 22. Consuming food instead of resting

**Status:** landed (recovery); cooking supply is #21

Every rest stop now recovers through `CombatService.recover`: carried food is
eaten first, and rest only heals what it could not cover. The planner eats the
smallest total heal that still covers the missing HP (an exact combination
beats overshooting with a stronger food); when the bag cannot cover it, every
useful unit is eaten and one rest heals the remainder. Food that heals to full
skips the rest (and its HP-proportional cooldown) entirely; a character at
0 HP rests directly. Callers: the fighter's task cycle (#3), fight-at-nearest
(#8), raid prep and post-fight rest (#9), world-event fights.

**Provisioning v1 (landed).** The fighter takes food for a fighting task:
after equipping its gear, when it carries none, `ConsumableStockService`
withdraws one stack of the bank's highest-heal food (up to 10 units), walking
to a bank only when the bank actually has food. Leftover food is banked at
task end like the rest of the loot.

Decided: **carried stock only** — when the food bag runs out, the character
rests for the remainder instead of tripping to a bank; revisit if that ever
hurts.

Decided: **eat before rest, and both are actions.** Eating is always a 3s
cooldown, however many units one action consumes (the recovery plan is batched
per item code, one action each); resting is the game's missing-health cooldown,
1s per 1% of missing HP. The landed preference stays (eat first, rest the
remainder), and the timegate enforces both.

Decided: **no food model** in the simulator's gates — only potions are priced
(rest is the game's own cooldown, not a gate input).

## 23. Character objectives (front-end)

**Status:** done

What each crew member is working toward, exposed to the report front-end. The
old backend served `GET /characters/objectives` (`{name: label}`); v2 has no
equivalent, so the dashboard and the detail page lost their objective line.
This chapter creates the concept in the backend and its read endpoint.

Objective v1 is **derived, not stored**: one short label per character,
resolved at read time from state the engine already holds, in priority order:

1. a running manual order (`ManualTaskService`) → `"Ordre manuel : <order> <detail>"`;
2. a locked work chunk → `"Je récolte <item> pour <requester> (<banked>/<quantity>)"`;
3. an armed raid participant → `"Raid <raidName> (<phase>)"`;
4. a world event being served → `"Événement <name>"`;
5. the job's current pass → its live first-person objective (`"Je fais une
   tâche"`, `"Je récolte ash_wood pour fabriquer ash_plank"`), each job saying
   what it actually does as the pass picks a branch;
6. the last failure → `"Erreur : <cause>"` (replaces the idle fallback during
   a retry wait, dropped by the next activity);
7. idle → `"Au repos"`.

Shape:

- `report/ObjectiveService` resolves the label; jobs, the manual lane, raids and
  the event lane publish through a small `ObjectiveTracker` seam (one entry per
  character and activity kind, cleared at pass end so a stale label never
  lingers).
- `GET /report/objectives` serves `List<CharacterObjectiveView>`
  (`character`, `kind`, `label`, `updatedAt`); `/report/status` embeds the same
  label per loop so the front can read it in one call.
- The front rebuilds its `{name: label}` map from it and keeps the current
  display.

Decisions:

- **Derived, not stored** — no new Mongo collection: the objective is a view of
  live state, rebuilt with the loops after a restart.
- **Pass-granular** — the label changes at pass boundaries, not per action:
  enough for a dashboard, no per-action bookkeeping. Within a pass it may
  still be refined: the job says what branch it runs (one label, last wins).
- **One endpoint for all characters** — the front renders the whole crew
  together, and the status endpoint already returns per-loop state.

Landed: `pilot/ObjectiveTracker` is the seam (one entry per character and
`ObjectiveKind`, priority = declaration order `MANUAL → WORK → RAID → EVENT →
JOB → ERROR → IDLE`, each publisher clearing its entry in a `finally` so no
label outlives its pass). `ERROR` is a fallback, not a lane: a failed pass
(the job engine's retry wait) or a failed manual order publishes
`Erreur : <cause>`, and publishing any other kind drops it, so the cause shows
instead of `Au repos` only while nothing newer runs. `report/ObjectiveService`
resolves the view: the tracker's highest entry, or a locked work chunk read
straight off the bus (item, requester, banked progress, its `createdAt` as the
timestamp), or `Au repos` (null timestamp). `GET /report/objectives` serves the five
`CharacterObjectiveView`s in roster order and `GET /report/status` embeds the
same label per loop. Publishers: the manual lane (`Ordre manuel : <order>
<detail>` while an order runs), the raid run (`Raid <name> (<phase>)`), the
event lane (`Événement <name>`), and the job engine around the job pass and the
group-up/endgame steps that replace it (`Je rassemble l'équipe`, `Je vise la
fin de partie`).

Job objectives are **live, first person and branch-precise**: the engine hands
each pass a `PassObjective` reporter, starts it on the job's `passLabel`
(`Je mine`, `Je bûcheronne`, `Je combats`, `Je fabrique`, `Je prépare`,
`Je travaille` by default) and the job calls `say(...)` whenever it picks a
branch — `"Je fais une tâche"`, `"Je chasse <item> pour <requester>"`,
`"Je récolte <resource> pour fabriquer <product>"`, `"Je fabrique <product>
depuis la banque"`, `"Je pêche à <spot>"`, `"Je prépare <recipe>"`. The last
label wins and is cleared at pass end.

Open questions: none blocking. Jobs report their branch through
`PassObjective`; a deeper service (the task cycle's fight/rest steps, the
crafter's recipe choice) can refine its label further by saying more.




## 24. Combat craft advisor

**Status:** done (v1)

An on-demand advisor answering "what could I craft to beat this monster?":
`POST /advisor/crafts` takes `{monster, character?, maxSetSize?, craftableNow?,
seed?}` and returns the ranked craftable loadout(s) that beat the monster in a
solo fight, with win rate, mean turns and material availability. The full
specification lives in `specs/001-combat-craft-advisor/`.

Decisions:
- **The simulator is the verdict, at a 100% gate** (all 30 battles won),
  stricter than the crew's runtime ≥90%: a recommendation must be a sure thing.
  The report shows wins/battles so the sample is never mistaken for proof.
- **Smallest set first**, then fewest mean turns, then material availability: a
  single item beats a pair that clears the same gate.
- **Equipment + potions**, never food: the simulator does not model food (#22).
- **Solo 1v1 only**: bosses and raids are reported unsupported (they need a
  group). Group-up and raids keep their own chapters.
- **Advisory only**: it never crafts, equips, buys, moves or fights; the crew's
  manual lane (#12) executes.
- **Bounded search**: top 8 per slot group after
  `GearScoring.combatAgainst`, set size default 2 (max 3), 5,000 simulated
  loadouts per query; the reported bounds say what was covered.
- **The bank annotates, it does not plan**: "craftable now" or the missing
  materials; acquisition stays the crafter's ladder (#3/#8).

Landed: the `advisor/` package (`AdvisorController`, `AdvisorQuery`,
`AdvisorReportView`, `CraftAdvisorService`, `CandidatePool`, `LoadoutSearch`,
`AdvisorRanking`, `SimulatedBattleEvaluator`) with its tests.

Revision (2026-12-18): the pool spans the whole usable item catalog, not only
what the crew can craft. Every equipment piece the character can wear (level
permitting) and every modelled combat potion the character does not already
own is a candidate; each slot group is sampled across its power ladder (both
ends kept) instead of keeping only its best few. Craftability is an annotation
(`craftableNow`, `craftSkill`, `recipe`, `missingMaterials`), so the advisor can
name the item that wins even when the crew cannot make it yet. Winners rank
weakest first (smallest set, then lowest total item level, then fewest turns,
then availability), answering "what is the cheapest thing that wins?" rather
than "what is the strongest?". `AdvisorItemView` gains `level`. This
supersedes FR-003's craftable-only pool in `specs/001-combat-craft-advisor/`.

## 25. Advisor-driven loadout and craft loop

**Status:** done (v1)

Closes the loop from a losing simulation to real crew work:
`POST /simulation/local` now echoes the loadout it actually fought with (all 13
equipment slots with their worn/overlay source and the potion stacks);
`POST /simulation/gear-plan` ranks the bank's equippable items per slot against
the monster (the same `GearScoring.combatAgainst` the crew uses) so the front
can edit the loadout slot by slot or take the best set in one click;
`POST /advisor/crafts` accepts the same gear overlay, answers for the loadout
just simulated and returns every recommended item's recipe (materials with
required / banked / missing units) for the "you could win if you got that"
hover window; and `POST /commands/craft` is a new manual order that tells the
crafter to build an item. The full specification lives in
`specs/003-advisor-craft-loop/`.

Decisions:
- **The loadout comes from the backend**, never reconstructed by the front: it
  is the only place that knows the resolved overlay, the empty slots and the
  potion substitution. Names resolve from the catalog cache (no extra reads).
- **One slot list, one score, in Kotlin** (`simulation/GearLoadout` +
  `GearScoring`): the front's TypeScript mirror is deleted, so a resistant
  monster is ranked correctly and the two sides cannot drift.
- **The plan is read-only**: bank and catalog reads plus scoring, no equip,
  withdrawal or move; stock is consumed greedily across the ring and artifact
  slots so one bank unit never serves two slots.
- **The advisor is an explicit action after a loss** (`losses > 0`), never
  automatic: a pair search can take minutes, the operator chooses to spend it.
- **The advisor answers for the same loadout**: its query carries the gear
  overlay (potions stay candidate-based, out of scope).
- **The recipe rides the advisor answer** instead of a second catalog call;
  `missingMaterials` stays as the 001 summary.
- **The craft is a manual order, not a new queue**: `ManualOrder.CRAFT` reuses
  the lane's interrupt, report, idempotency, cancellation and Manual priority.
  A craft that delegated materials reports `WAITING` and returns to the lane's
  back (so the job keeps running), retrying until the materials land or the
  operator cancels.
- **Bank-first, no dual supply**: the order runs the existing
  `MaterialCrafter.craft` ladder (refine, delegate to the shared pool, only
  then merchant-buy or self-gather what nobody supplies).
- **Cancel releases the goal's open chunks** (`WorkPool.releaseGoal`)
  and never touches a locked one: the in-flight action finishes and banks.
- **In memory**: the craft order queue drops on restart, like every manual
  order; the pool's chunks expire on their own.

Landed: `simulation/GearLoadout`, the loadout block of `SimulationView`,
`simulation/GearPlanService` + `POST /simulation/gear-plan`,
`AdvisorQuery.gear`, `AdvisorItemView.craftSkill/recipe`,
`ManualOrder.CRAFT` + `ManualTaskState.WAITING`, the craft path in
`pilot/ManualTaskService` and `engine/WorkPool.releaseGoal`, and the
front's `GearEditor` / `AdvisorPanel` / `RecipeTooltip` wired into
`SimulationForm`.

## 26. Artifact-aware gearer

**Status:** done

The gearer now dresses the three artifact slots like any other gear slot:
wisdom passes wear the bank's best wisdom artifacts (crafting and gathering XP
scale with wisdom), and the fighter's wisdom/combat sets include them, still
arbitrated by the simulator. Artifacts are unique per character: the same
artifact never fills two slots, however many copies the bank holds. The full
specification lives in `specs/004-artifact-aware-gearer/`.

Decisions:
- **Uniqueness is a per-character cap of one, not a stock count**: the game
  allows three artifact slots, each a different artifact; bank quantity is
  availability, not permission.
- **A worn artifact is taken for the whole pass**: the game rejects a second
  equip, so the pass never withdraws a duplicate.
- **The slot table comes from `GearLoadout`**: one declaration of the artifact
  triad, shared with the simulation and the plan.
- **The wisdom-vs-combat rule is unchanged**: artifacts are just more gear for
  the existing gate (≥90% and no slower).
- **The plan obeys the same cap**: an artifact is never `best` in two slots
  (logged in `docs/bugs.md`), and the advisor keeps its one-artifact slot group.

Landed: `TaskGearService` artifact slots and unique-aware assignment,
`GearLoadout.isUnique`, `GearPlanService`'s cap, with their tests.

## 27. Rate-limit indicator in the header

**Status:** done (v1)

The front-end header shows the crew's remaining game-API allowance, refreshed
at most once a minute. The numbers are free: every game response already
carries the `X-RateLimit-*` headers the pacer reads, so `RateLimitTracker`
keeps the newest complete snapshot in memory and `GET /report/rate-limit`
serves it. A dedicated `GET /my/rates` read happens only while nothing has
ever been observed, at most once per minute and shared by every viewer. The
full specification lives in `specs/007-rate-limit-header/`.

Decisions:
- **Display only, never a second pacer**: the tracker reads the same headers
  through the same parser (`RateLimitHeaders`) as `RateLimitPacer`; pacing
  behaviour is unchanged.
- **Whole snapshots, never per-window merges**: windows reset independently,
  so a merge would show a combination that never existed upstream.
- **The fallback never loops**: one `/my/rates` read per minute at most, only
  when the tracker is empty, coalesced by a mutex and a last-attempt stamp; a
  stale-but-real snapshot is displayed as stale instead of re-read.
- **Server-clock countdowns**: the view sends `resetInSeconds` computed from
  the shared `ServerClock`, clamped at zero, so a skewed browser clock cannot
  produce a wrong or negative countdown.
- **Honest states**: unknown (never observed), stale (older than the refresh
  interval, value kept with its age) and unavailable (the front cannot reach
  the backend) are distinct; the backend never turns an upstream problem into
  a 5xx and never invents a number.
- **One chip per window, always visible**: second / minute / hour, no hover or
  click needed (the operator's choice over an expandable badge).
- **The front-end half lives in `artifacts-front`**: the header chips, the
  minute poll and the hidden-tab handling are built against
  `specs/007-rate-limit-header/contracts/rate-limit-endpoint.md`.

Landed: `RateLimitHeaders`, `RateLimitTracker` (fed by `GameApiHttp`),
`RateLimitReportService` + `RateLimitConfig`, `GET /report/rate-limit` on
`ReportController`, with their tests.

## 28. Fighter helps the crew mid-task

**Status:** done (v1)

The fighter used to look at the shared work pool only at pass boundaries: a
monster-drop material queued while Cloud ground a task waited for the whole
task, and the crafter stayed blocked. Now a **standing yield guard** sits on
the shared interrupt seam for the duration of his task cycle: the timegate
asks before every action whether an open combat chunk he can serve exists,
and refuses the next action when it does. The running action completes, the
pass unwinds, the next pass serves the chunk, and the task resumes - kept
upstream, no coin, no redraw. A task whose kills are already done is
collected before any help. The full specification lives in
`specs/010-fighter-crew-help/`.

Decisions:
- **Standing, not one-shot** - `InterruptFlag.requestStanding` is a predicate
  the gate re-asks before every action and never consumes; the owning pass
  clears it in a finally. The one-shot wake hint from
  `WorkPool.queueWork` stays as a fast path: the guard is the
  guarantee, not a replacement (a hint can be consumed by another activity,
  or never be set).
- **Cheap capability predicate** - `CombatChunkWork.canServe` reads the
  in-memory pool, a cached monster-drop classification per item code, the
  unservable memory and the fighter's own lock; the winnability gate, travel
  and simulation stay in the serve pass.
- **No livelock** - a failed serve does not re-arm the guard for that task
  pass (the next pass retries at the normal cadence), and a permanent
  failure marks the item unservable until restart.
- **Reward first** - `TaskManagementService.work(character, beforeReward)`
  pauses the guard just before `finishTask`, so a completed task is never
  dropped for help.
- **No new priority** - the help runs inside the fighter's job pass under the
  existing ladder; the in-flight action is never abandoned (constitution IV).

Landed: the standing requests on `InterruptFlag`, their evaluation in
`CharacterTimegate`, `CombatChunkWork.canServe` with its cached classification,
`CrewHelpGuard` + `FighterJob` registration, and the `beforeReward` hook of
`TaskManagementService`, with their tests.
