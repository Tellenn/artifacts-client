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
   character fetches its data, walks to the nearest bank and deposits
   everything, ending in a clean, known state;
5. **loops** — `JobEngine.startAll()`: one control loop per roster character
   whose role has a job (the fighter and crafter stay idle, logged — see #3).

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
  defined yet, there is nothing to resume. Resume is a follow-up once jobs
  have multi-boot goals (a small per-character job-state document).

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

Open question left: none blocking; global rate-limit pacing (beyond per-character
cooldowns) is not needed for 5 characters, `GET /my/rates` is wired for monitoring.

## 3. Character engine (control loops)

**Status:** in progress — job contract v1 + starter loops landed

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
- **Gustave/MINER** — `copper_rocks` → `copper_bar` (smelted at the mining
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
     what they wear, crafted highest level first (banked; the crew
     equipping from the bank is a later feature — "equip-for-task");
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

**Delayed:** none — all five roles now run a starter. The natural deepenings:
"equip-for-task" (the crew withdrawing and equipping Renoir's crafts),
effect-quality gear choice (best-of-tier is by level only today), and
reacting to material requests over the #4 bus.

The start-of-job routine `JobInitializer` (per character: fetch, walk to the
nearest bank, deposit everything) still normalizes the whole crew at boot,
before any loop runs (`initializeAll()` runs the crew in parallel).

Open questions: how do loops react to inter-character messages (#4) and
world events (#5) — the pass contract may need a cancellation/interrupt
story when a plan gets pre-empted.

## 4. Inter-character messaging

**Status:** in progress — chunked work queue landed; group-up deferred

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
  the roster role that gathers it (mining → Gustave, woodcutting → Kepo,
  alchemy → Aerith).
- **Locked on claim** — a gatherer works one chunk at a time, one bag-pass
  per job pass, reporting banked units (a bank read before and after the
  pass — the delta is its work); the lock persists across passes and
  releases when the quantity is banked. **The lock and the banked progress
  are observable** on the chunk.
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

**Deferred: group-up logic** — calling characters to a meeting tile for
boss/raid fights needs the multi-character fight mechanics first.

Open questions: none blocking; group-up's call semantics wait on
multi-character combat.

## 5. World listener (websocket)

**Status:** in progress

Connects to `wss://realtime.artifactsmmo.com` (**members-only** — the account
is subscribed) and persists world events and account notifications into a
Mongo event store: the log/event store #6 deferred to this feature, source
of its event feed and activity history. Report-only in v1 — the engine does
not react to events yet.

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
- **Report-only v1** — engine reactions (the fighter diverting to an event
  monster, group-up on `raid_started`) stay stubs until #3's
  pass-interrupt story exists; the store is the seam they will read from.

**Delayed: world-event priority logic** — with engine reactions (#3's
interrupt story) comes the ranking pass over active events: which events
are worth reacting to at all (value vs crew capability — monster level
against the fighter's gate, resource against the gatherers), travel time
from whoever is free, and remaining duration before expiration — deciding
who reacts to which event, in what order, and when an event is not worth
diverting a pass. Needs the event store's data (spawn/expiry history) to
have anything to rank against; that is what v1 accumulates.

Open questions: none blocking implementation. Event-reaction semantics
(who may interrupt a pass, for which event) wait on #3's interrupt story —
the delayed priority logic above is its first consumer.

## 6. Report API (front-end endpoints)

**Status:** in progress — v1 polling endpoints landed

REST endpoints under `/report` (`report/ReportController`), consumed by the
report front-end — read-only views (`report/ReportViews`) over in-process
state plus fresh free game reads:

- `GET /report/status` — the crew and its loops (roster roles, who runs);
- `GET /report/queue` — **the work queue with its locks and progress** (#4:
  chunk id, recipient/requester, item, quantity, banked units, OPEN/LOCKED,
  claimer);
- `GET /report/characters` — the crew's live data (position, HP, gold,
  wisdom, task, inventory, skill levels — one free read per member);
- `GET /report/bank` — the shared bank's contents, biggest stacks first.

Decisions:
- **Polling v1** — the front-end fetches on its own cadence; SSE/websocket
  is a follow-up if polling gets heavy (the queue and loops change slowly).
- **No auth** — the endpoints sit behind the deployment's reverse proxy
  (docs/deployment.md), same trust as the actuator.
- **No history yet** — activity history and an event feed need a log/event
  store; the event feed will come with the world listener (#5).

Open questions: none blocking; history/event-feed shape waits on #5.

## 7. Battle simulator

**Status:** in progress — combatant fetch + engine stub landed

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
attacker's crit stat is a % chance rolled per element strike, a crit multiplies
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
Not simulated: multi-character fight mechanics (threat targeting, group XP).
Splash-restore/antipoison potions are decoded but not simulated (1v1, no
poison yet).

Open questions: none blocking the fetch step; effect keywords are a follow-up.

## 8. High-level services

**Status:** in progress — movement landed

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

