# Feature roadmap

One stub per planned feature. We detail them **one at a time**; a feature moves
`planned → detailed → in progress → done` and its objects get filled in
[objects.md](objects.md) as part of detailing it.

## 1. Start-up routine

**Status:** done

Runs on application boot. The sequence lives in `boot/BootRoutine`, an
`ApplicationRunner` wired in `EngineConfiguration` behind
`artifa.boot.run-on-startup` (true in the production yaml, so the test
context — no token, no Mongo — stays inert). One pass:

1. **token validation** — one cheap authenticated read (`GET /my/rates`);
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
  the clean state. See #17.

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
global rate-limit pacing is tracked in #13 (the parallel-boot 429 is an open bug
in [bugs.md](bugs.md)).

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

Job contract v1: a job (`pilot/jobs/CharacterJob`) is keyed by its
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
  workshop);
- **Aerith/ALCHEMIST_COOK** — `sunflower_field`, gathered and banked as-is;
- **Cloud/FIGHTER** — the task cycle (`services/TaskManagementService`): no
  task → walk to the nearest tasks master and accept one; before any fight
  fires, the local battle simulator (#7) gates the task's monster —
  **≥90% wins over 30 battles** or the fight is not attempted. Non-monsters
  tasks and unwinnable draws are canceled (1 tasks coin) and redrawn, at
  most 3 draws per pass (the last is kept if none is fightable); then fight
  until the task is done, **resting first whenever HP falls below 55%** of
  max; complete the task at the master, bank everything. Low-level: `TaskService`
  (new/cancel/complete, at a tasks master) and `CombatService` (fight/rest).
- **Renoir/CRAFTER** — the progression cycle (`CraftProgressionService` +
  `CraftPlanner`), the crew's gear pipeline:
  1. **current-tier gear** — for every crew member and slot, the best
     craftable item of their level bracket (1-4, 5-9, 10-14, …) that beats
     what they wear, ranked by the member's effects (combat for the fighter,
     wisdom for everyone else, level as tie-break) and crafted highest level
     first (banked; the crew equips from the bank in equip-for-task, #8);
  2. **cheapest-in-time grind** — every craftable recipe of the three
     skills ranked by `CraftXp` (the Season 9 formula, ingredient-count
     multiplier included) over estimated seconds, where each material unit
     costs its acquisition time (`MaterialCostEstimator`: the gather
     cooldown for resource drops, the recipe chain for intermediates, a
     fight estimate for monster drops — a chicken wing is pricier than a
     copper bar, and the ranking knows it).
  Materials are bank-first (`ProductionService.craftFromBank`); a shortfall
  is gathered by Renoir himself when his skill suffices, otherwise the
  demand is skipped loudly. The pass grinds the chosen recipe until the
  bank runs dry, tops up once by gathering, then ends — the next pass
  re-plans (gear done → pure grind).

The shared gatherer shape is `pilot/jobs/ResourceProduction`: find the
nearest tile hosting the resource (by content code), then one
`ProductionService` pass. The craft quantity auto-sizes to the bag — a
continuous loop with a fixed count would strand materials in the bank
(bank-first material sourcing, a #8 follow-up, will revisit).

**Pass priority (the crew's work order):** every gatherer pass decides in
this order, and the same rules give the other roles their fallback:

1. **help the crew** — work a chunk of the material queue if one is open for
   this character *and* its skill level covers the chunk's resource
   (`Character.gatheringLevel` vs the resource level). A chunk it cannot
   gather stays OPEN for its expiry instead of being locked or dropped.
2. **hunt when too far behind** — `CraftingBenchmark` is the crafter's
   **lowest** crafting level (weapon/gear/jewelry: the bottleneck of what the
   crew can produce). A character 5+ levels under it (`HUNT_GAP`) gathers
   material nobody can use yet, so it runs one task pass (`HuntFallback`,
   implemented by `TaskManagementService`) to level up instead.
3. **level the job** — otherwise the role's default spec.

The fighter always does a task. The crafter crafts (gear then grind) and,
when the pass crafted nothing (`CraftPassOutcome.worked == false` — no
materials, everything delegated, nothing craftable), first asks for a boss
group-up if an uncraftable need is boss-suppliable (#4), and hunts a task
otherwise. The long-term point: low-level gatherers stop flooding the bank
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

`engine/InterCharacterBus` — the only cross-character coordination point,
now a **chunked work queue** instead of one-shot messages: a material need
becomes `WorkChunk`s of ≤80 units, claimed (locked) by a gatherer, completed
by banking. Over-gathering stops by construction:

- **Chunked** — a need of N units becomes chunks of ≤80 (several bags'
  worth, split finely); the requester *reconciles* every pass: the OPEN
  chunks always mirror its **current** shortfall (computed from the bank),
  so stale open work evaporates, and LOCKED chunks count as covered —
  in-flight supply is bounded by one chunk.
- **Directed** — the requester resolves a missing material's resource to
  the roster role that gathers it (mining → Tellenn, woodcutting → Kepo,
  alchemy → Aerith).
- **Locked on claim** — a gatherer works one chunk at a time, one bag-pass
  per job pass, reporting banked units (a bank read before and after the
  pass — the delta is its work); the lock persists across passes and
  releases when the quantity is banked. **The lock and the banked progress
  are observable** on the chunk.
- **Request preempts** — queueing a chunk flags the recipient's one-shot
  interrupt (the timegate consumes it before the next action) unless it
  already holds a chunk lock: the current pass unwinds and the next pass
  serves the queue first. A chunk in flight is never preempted.
- **No dual supply** — the crafter does NOT self-gather what it delegates:
  a delegatable shortfall queues chunks and the craft waits for the bank.
  Materials no roster member gathers (fishing today) keep the self-gather
  fallback.
- **Expiry** — chunks live 30 minutes, pruned lazily: a requester that
  moved on (or a dead loop) leaves no ghosts.
- **Observable** — `queue()` is a pure read of every live chunk (state,
  owner, progress), what the report API (#6) will expose to the front-end.

Consumption: a gatherer's pass (`ResourceProduction`) claims/continues its
chunk first — the chunk's item is served by the default spec when it IS
the spec's product; a raw drop is gathered at its resource and banked
as-is; anything else is dropped, logged, and answered with the default
pass.

**Group-up v1 (call, pass and the crafter trigger landed).** A boss
monster (`boss`/`raid_boss` upstream) is the only group target: up to 3 of
our characters on the same map, `participants` in the fight body. Trigger:
the crafter's progression finds a gear need it cannot craft but a boss
drops; the 3-member simulation (see #7) must pass the same ≥90% gate before
anyone moves. A manual command comes later.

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
  held, travels to the boss tile, equips **combat** gear (not wisdom),
  marks ready; the fighter (leader) verifies all three are on the boss map,
  fights with `participants`, and clears the call. Loot banks on the next
  normal pass.
- **After the fight** every participant's next pass banks its own loot
  (boss rewards are per character, independently). A call expires like a
  chunk (30 minutes) so a stuck boss never freezes the crew.

**The crafter's trigger (landed):** when a gear need cannot be crafted at all
(no recipe, or the crafter's skill is too low) and a boss drops the item, the
crafter asks for a group-up instead of waiting. `CraftPassOutcome.bossOnlyNeeds`
carries those needs; `GroupUpService.requestBossFor` looks up the bosses that
drop the item (`GET /monsters?drop=`), orders them by travel distance from the
crafter, runs the 3-member team simulation on each (≥90% over 30 battles,
#7) and posts the call for the nearest winnable one, flagging all three
participants. No boss passes → the task fallback runs as before. One call at
a time; a manual command comes later.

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
  into the store. GE/raid codes land with their features (#4 group-up).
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
- **Wiring** — `artifa.realtime.base-url|subscriptions|enabled` in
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
  battle simulator clears the task gate's ≥90% wins over 30 battles (resting
  first below 55% HP, combat gear equipped for the monster).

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
- `GET /report/queue` — **the work queue with its locks and progress** (#4:
  chunk id, recipient/requester, item, quantity, banked units, OPEN/LOCKED,
  claimer);
- `GET /report/characters` — the crew's live data (position, HP, gold,
  wisdom, task, inventory, skill levels — one free read per member);
- `GET /report/bank` — the shared bank's contents, biggest stacks first;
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

**Status:** in progress — 1v1 engine, group fights and the first hero rune effects landed

Local fight engine + dev harness: fetch a character and a monster from the game
API, simulate their battle many times in coroutines (the battle count is a
parameter) and print an aggregate report with a narrated sample fight.

Mechanics pinned from https://docs.artifactsmmo.com/concepts/stats_and_fights/
(initiative turn order, elemental attack → resistance → crit formulas, 100-turn
cap). The upstream `simulation/fight` endpoint (`MetaApi.simulateFight`) can
cross-check our winrate later.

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
pinned scenario; `shell`, `guard`, `healing_aura`, `vampiric_strike` and
`christmas_magic` are decoded as known-but-unsimulated (multi-character /
niche). Antipoison potions are now live too (drunk while poisoned).
The engine is live at runtime, not just in the harness: the fighter's task
gate (#3) simulates 30 battles before accepting any fight, and the
gear decisions (#8) rank candidate sets by the report's mean turns to win.
Interpretation choices for under-specified upstream details (burn decay
linear, void-drain % of current HP, frenzy until end of the bearer's next
turn, corrupted per element strike) are documented on each effect type.
Not simulated: nothing left except `christmas_magic` (seasonal) and the
upstream `simulation/fight` cross-check (deliberately postponed). Potions are
simulated in team fights too: per-character stacks like 1v1 (boosts at fight
start, restore and antipoison at the start of the turn) plus splash restore,
pinned from the catalog and the official logs: at the start of the turn it
heals the most-wounded *other* character when that one is below 50% HP, never
the drinker. `PotionResolver` answers the bank question: if the fight
already clears the gate it needs nothing, otherwise it greedily adds bank
potions until the win rate clears 90% or nothing helps.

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
path and its random stream are untouched; potions are not simulated in
group fights yet), and `TeamSampleBattle`/`TeamSimulationReport` with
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
bearer. `christmas_magic` is seasonal (the cane and its carrier are out of
the catalog) and is deliberately ignored for now.

Open questions: none blocking the fetch step; effect keywords are a follow-up.

## 8. High-level services

**Status:** in progress — movement, routing, production, task cycle, crafter progression and equip-for-task landed

Intent-level services between the raw API client and the pilot loops: callers
say what they want ("move to the nearest bank", "move to this tile") and the
service resolves the destination and paces the API calls. They take the
character's current data as given (the caller owns freshness) and return the
post-action character data.

Landed: `services/MovementService` — `moveTo(character, tile)` (exact tile,
no-op when already parked there, cross-layer moves go by map id),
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
  movement-agnostic), `GatheringService` (one harvest; `gatherUntilFull` —
  each drop takes its own inventory slot, the game stacks only in the bank,
  so "until full" terminates), `CraftService` (recipe from the item catalog,
  per-craft material math, workshop tile code = craft skill, the craft
  call) alongside the existing `MovementService`;
- high-level: `ProductionService.work(character, position, craftGoal?)` —
  walk to the work position, gather until the bag is full, optionally walk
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
**wisdom only when it still wins ≥90% and the mean turns to win does not
increase** (the report's new `turnsToWinMean`) — killing faster beats
winning marginally more often. One bank trip per upgrade: withdraw, one
equip call, bank the replaced pieces; a full no-op when nothing beats what
is worn.

Follow-up candidates (stubs, detailed one by one): gather N × item,
fight-at-nearest (the fighter fights its task, not roaming monsters, for
now).

Open questions: should a failed/blocked move surface as a typed error
instead of the API client's `GameError`? (The world-sync timing question is
settled: `refresh()` is pinned at boot by the start-up routine, see #1.)

The stubs below come from the main↔v2 comparison
([feature-comparison.md](feature-comparison.md) §4): capabilities `main`
already runs that `v2` does not. They are detailed one at a time, like every
other feature.

## 9. Raids

**Status:** planned (stub)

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
- Websocket `raid_started` / `raid_ended` notifications (#5) announce
  instances.

To detail: when to join (schedule + sim gate), who goes (the group-up trio
reuses #4's call?), how much damage is worth banking, reward claiming via
pending items, and how the raid map is reached (routing).

## 10. Grand Exchange

**Status:** planned (stub)

Autonomous use of the Grand Exchange, not just the client actions. Two
shapes from `main`: ROI-driven auto-buy inside gathering/crafting (buy when
the unit price beats gold-per-second × the estimated seconds to
self-produce the item), and order management (buy/sell/cancel) with
stock/gold pre-checks behind REST missions. `v2` already has the GE actions
and the material cost estimator the price side of the decision needs.

Open questions: which decisions prefer the GE over delegating/gathering?
Buy-only, or also sell surplus? How much of the API budget may market
reads take?

## 11. Merchant trading

**Status:** planned (stub)

NPC merchant trading as an autonomous path: sell the bank items a merchant
wants, buy what only merchants sell, remember one-time purchases, and
resolve fixed merchants for materials. `main` has the trading service, the
purchase registry and REST missions; `v2` has the NPC actions in the client
only. The merchant-spawn reaction rides on #5's event priority logic (delayed)
once event reactions exist.

## 12. Human command & priority

**Status:** planned (stub)

A way to steer the bot at runtime instead of only reading it. `main` has a
mission system with `DEFAULT < AUTOMATIC < HUMAN_ORDER` priorities: a human
mission preempts a running job, runs sync or async, and the default
behaviour restarts afterwards. `v2` has the action-granular interrupt seam
(`InterruptFlag`) but no command source; the report API is read-only. This
chapter also owns the manual group-up command #4 mentions, the **Manual**
priority level above the world-event ladder (#5), and decides whether a human
order survives a restart (see #17).

Decided: a typed REST endpoint is the command shape, and a human order does
not survive a restart (fire-and-forget like a group-up call) — only the
server-side task does (see #17).

## 13. Rate-limit resilience

**Status:** planned (stub)

Global pacing and retry beyond the per-character timegate: proactive
rate-limit-header pacing, 429 retry with backoff, and the open 429 bug on
parallel boot bank reads (a fix needs its `docs/bugs.md` entry and a
regression test). `main` paces from headers and retries 429s; `v2` retries
499 only and uses a fixed clock-skew margin. This chapter owns the rate-limit
work: the OPEN 429 entry in [bugs.md](bugs.md) is its first tracked instance.

Open questions: per-process token bucket vs header-driven pacing? Server
clock alignment instead of the fixed margin?

## 14. Teleportation

**Status:** planned (stub)

Use teleport potions inside movement: pick the destination that saves the
most cells (with a per-transition penalty), use it, and keep recall potions
in stock. `main` integrates it directly into its movement service; `v2`
plans over the world graph on foot only.

## 15. Achievements management

**Status:** planned (stub)

Track achievements and execute their objectives once a character reaches
max level, selected by role. `main` keeps a TTL-cached achievement list and
runs objectives from the job loop; `v2` can read the achievement catalog
but has no autonomy around it.

## 16. Recycle for leveling

**Status:** planned (stub)

Craft-and-recycle leveling: craft for XP, recycle the results for
materials, back off when the bag fills; optionally "enhanced" recycling
above level 20 with a gold threshold. `main` has the full loop; `v2` has
the recycle action in the client and a production-oriented craft planner.

Open questions: does recycling belong in the cheapest-in-time planner or in
a separate leveling mode?

## 17. Persistent bank state

**Status:** planned (stub)

Persist what survives a restart: bank quantities in Mongo (so the
`/my/bank/items` quota is not drained on every read) and reservations so
two characters never withdraw the same stack. `main` persists the bank cache
and reserves in memory; `v2` re-reads the bank live and keeps the work queue
in memory. Overlaps #4's in-memory queue design and #12's restart-survival
question.

Decided so far: nothing local survives a restart except what the game server
keeps (the fighter's task) — reservations and the work queue reset.
Open questions: are in-memory reservations with an expiry enough, or must
they persist too? Does work-queue persistence ride along or stay separate?

## 18. Front-end push channel

**Status:** planned (stub)

Push instead of poll for the front-end: SSE or a WebSocket (STOMP on
`main`) once the report API's polling gets heavy. `v2` is polling-only
today and names this as a follow-up in the report API (#6).

Open questions: SSE vs WebSocket? Push every snapshot or only deltas?

## 19. Simulation endpoint

**Status:** planned (stub)

Expose the battle simulator over HTTP as `main` does: a remote (upstream)
simulation with an optional bank-gear overlay, and a local Monte-Carlo with
`runs` and `includeLogs` parameters. `v2` has the simulator and the
standalone harness but no controller.

## 20. Metrics coverage

**Status:** planned (stub)

Metrics beyond the API-error counter: API latency/rate, pass and mission
durations, loop/thread gauges, combat outcomes, world-event counters, with
the Grafana panels that read them. `main` exposes all of these; `v2` only
exposes `artifa.api.errors`.

