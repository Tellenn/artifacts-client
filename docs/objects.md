# Domain object catalog

The single place where we define the objects we will use. Each section is one
object (or object family): what it represents, where the upstream truth lives,
and how we plan to model it locally. Sections start as stubs and get filled in
when the feature that needs them is planned (see [roadmap.md](roadmap.md)).

Legend — **Status**: `stub` (name reserved, nothing decided) · `shaped` (fields
sketched, not final) · `pinned` (matches upstream, ready for code).

---

## Account

- **Represents:** our game account (token holder, gem balance, season progress).
- **Upstream:** account endpoints on https://api.artifactsmmo.com/docs/
- **Notes:** the token is a config secret; never log it or expose it via the report API.
- **Status:** pinned — pinned (`MyAccountDetails`, `AccountDetails`) — account-admin/billing endpoints deliberately not wired

## Character

- **Represents:** one of the 5 pilots we control — the central object of the engine.
- **Upstream:** characters endpoints; stats/inventory/equipment/task are part of its
  representation.
- **Likely shape:** identity (name), position (map/x/y), stats (levels, HP),
  equipment slots, inventory, gold, current cooldown, current task, current plan/loop state.
- **Status:** pinned — pinned (model `Character`; public reads + `stats` on `docs.characters`)

## Cooldown

- **Represents:** the pacing gate returned by every action; the loop waits on it.
- **Upstream:** CooldownSchema — https://docs.artifactsmmo.com/concepts/actions/
- **Status:** pinned — pinned (model `Cooldown`, drives the per-character timegate)

## Item

- **Represents:** anything in an inventory/bank/price: weapons, armor, jewelry,
  consumables, resources, utilities. Includes equipment metadata (slot, stats,
  level requirement, runes).
- **Artifact rule:** the three artifact slots each hold a different artifact;
  the same artifact can never be worn twice, whatever the bank stock.
- **Upstream:** https://docs.artifactsmmo.com/concepts/equipment/
- **Status:** pinned — pinned (model `Item` + `ItemsApi` filters)

## Resource (node)

- **Represents:** a gatherable node (skill-gated) that characters harvest.
- **Upstream:** https://docs.artifactsmmo.com/concepts/skills/
- **Status:** pinned — model `Resource` (catalog), gathering action wired

## Monster

- **Represents:** a fightable entity with elemental type, stats, drops; includes
  boss metadata (multi-character requirements).
- **Upstream:** https://docs.artifactsmmo.com/concepts/stats_and_fights/
- **Status:** pinned — pinned (model `Monster`, `MonsterType`)

## Map / tile

- **Represents:** world grid — layers, content type per tile, access conditions,
  transitions.
- **Upstream:** https://docs.artifactsmmo.com/concepts/maps_and_movement/
- **Notes:** the local map cache is **landed, Mongo-backed**: `world/MongoWorldGraph`
  persists every tile (`world_tiles` — canonical `GameMap` JSON payload +
  pre-rendered walkable grid id per tile, rendered once per sync by
  `computeGrids`: connected components over non-blocked tiles, restricted
  never joining standard). Boots read from Mongo, never from the game;
  `refresh()` re-syncs. The `WorldGraph` built from those records derives
  the **grid connectivity** (transition edges a→b, b→c, c→d) and renders
  all-pairs shortest grid chains once — routing is a lookup. Nearest-tile
  lookups still query `/maps` live.
- **Status:** pinned — pinned (model `GameMap`, verified against live `/maps` payload)

## WorldEvent

- **Represents:** a time-limited game event (exclusive monsters/resources/NPCs).
  Received via the websocket and/or polled.
- **Upstream:** https://docs.artifactsmmo.com/concepts/events/ — catalog at
  `GET /events`, live instances at `GET /events/active`; WS delivery via the
  `event_spawn`/`event_removed` subscriptions (see
  [game-api.md](game-api.md)#websocket-realtime).
- **Status:** pinned — models `Event`/`ActiveEvent`; WS delivery detailed in
  the world-listener feature (#5)

## Bank

- **Represents:** account-wide item + gold storage (expandable slots).
- **Upstream:** https://docs.artifactsmmo.com/concepts/inventory_and_bank/
- **Notes:** cached locally in the `bank_state` collection (roadmap #17): one
  document per account (`items` code → quantity, `gold`, `syncedAt`), served
  by `bank/MongoBankState` behind `BankService.contents()`/`gold()`. The cache
  is kept exact by each bank action's server-confirmed delta, and any failed
  bank call resyncs it from `/my/bank/items` + `/my/bank`. The game stays the
  source of truth.
- **Operator actions (#12 follow-up):** the bank view can destroy or use a
  stack through `POST /commands/bank-destroy` / `POST /commands/bank-use`
  (`{code, quantity, character?}`). A crew member banks first, withdraws
  exactly the requested units (a request the bag cannot hold is refused with
  what would fit), runs the character `delete`/`use` action, and re-banks the
  units when it fails; the error names the units left in the bag when even
  that fails. A use is never retried (it could double-apply).
- **Status:** pinned — pinned (models `Bank`, `Gold`, `DataPage<SimpleItem>` bank items; local `BankStateRecord` cache landed)

## NPC / merchant

- **Represents:** a non-player character on a map tile (merchant, trader) and
  its item listings: what it sells or buys, in which currency, at what price.
- **Upstream:** https://docs.artifactsmmo.com/concepts/npcs/ (models `NPC`,
  `NPCItem`; actions `npc/buy`, `npc/sell`).
- **Notes:** a merchant is reached by its map tile (`content_type=npc`,
  `content_code=<npc code>`); a temporary merchant only has a tile while its
  event runs. `MerchantService` turns a listing into a `MerchantOffer`
  (`code`, `npc`, `currency`, `unitPrice`) and runs one purchase errand:
  withdraw the currency (gold or an item) from the bank, travel, buy, bank the
  purchase. Crafting uses it for materials no crew member produces (roadmap
  #11). **Task coins are never a merchant currency** (the owner's doctrine,
  2026-12): a tasks-coin listing (the tasks trader) is never offered and
  never bought — see [Task](#task) for where the coins go instead.
- **Selling (#11):** `MerchantTradingService` keeps only bank items a
  merchant buys whose code appears in no recipe (`/items?craft_material=`,
  cached), sells one stack per pass at a temporary merchant, and banks the
  proceeds. The temp-merchant reaction is the crafter's, via
  `WorldEventPriority` (roadmap #5).
- **Manual flow (#11/#12):** `GET /report/merchant-items` serves the listings
  (filters by code, merchant, currency; paginated). Buy and sell orders
  (`{npc, code, quantity}`) are submitted at `POST /commands/merchant-buy` /
  `POST /commands/merchant-sell` and run in the manual lane
  ([ManualCommand](#manualcommand--manualtaskreport));
  `GET /commands/merchant-buy` filters its reports. Both errands bank first,
  withdraw what they need (the purchase's currency, the sold items), travel
  to the merchant and bank the outcome; the sell side reports the
  transaction's total and currency.
- **Status:** pinned models; buy and sell errands, manual flow and the
  temporary-merchant reaction wired. No one-time purchase registry: the
  upstream exposes no stock signal (roadmap #11).

## PendingItems

- **Represents:** the overflow queue for items received while offline/full.
- **Upstream:** https://docs.artifactsmmo.com/concepts/pending_items/
- **Notes:** raid rewards land here after the raid ends; the crafter's loop
  claims and banks them at the start of every pass (`PendingItemsService`).
- **Status:** pinned — pinned (model `PendingItem`, claim action wired)

## Task

- **Represents:** a random objective (gold/task-coin rewards) with its lifecycle
  (accept → complete → exchange).
- **Upstream:** https://docs.artifactsmmo.com/concepts/tasks/
- **Notes:** the task-coin doctrine (the owner's call, 2026-12): coins are
  **never spent at a merchant** (the tasks trader's listings are invisible
  to every purchase path) — their only spend beyond a task redraw's cancel
  is the tasks master's random reward exchange (6 coins), run by **Cloud
  alone** right after a task he completed, and only when the bank holds
  16+ coins (the 6-coin price plus a 10-coin redraw margin).
  `services/TaskExchangeService` owns the errand: withdraw 6, walk to the
  monsters tasks master, `task/exchange`, use a gold-shaped reward on the
  spot (an item whose effect is `gold` — the live table's
  `small_bag_of_gold`/`bag_of_gold`), bank the rare ones (task materials,
  gems — exactly what the rare gear recipes wait on). The exchange's reward
  table is pinned from `GET /tasks/rewards` (12 entries, `magical_cure` at
  1-in-3 to `alexandrite` at 1-in-200).
- **Status:** pinned — pinned (models `Task`, `TaskFull`, action lifecycle
  and exchange wired)

## Achievement

- **Represents:** account-level progression / season badges.
- **Upstream:** https://docs.artifactsmmo.com/concepts/achievements/
- **Notes:** progress is shared by every character of the account; an
  achievement completes when all its objectives do; rewards arrive in pending
  items. Local planning objects (roadmap #15): `AchievementObjectiveProgress`
  (one open objective, flattened), `AchievementStep` (the activity resolved
  against the catalogs) and `AchievementWork` (an objective plus its step,
  claimed for one pass).
- **Status:** pinned — models `Achievement`, `AccountAchievement`; the tracker,
  planner and worker read progress and execute objectives.

## GrandExchangeOrder

- **Represents:** a buy/sell order on the player market.
- **Upstream:** https://docs.artifactsmmo.com/concepts/grand_exchange/
- **Status:** pinned — pinned (models `GrandExchangeOrder`, `GrandExchangeOrderHistory`, actions wired)

## GeAction (Grand Exchange order)

- **Represents:** one manual Grand Exchange action (roadmap #10), submitted
  from the front-end and run at the Manual priority (#12).
- **Shape (v2, local):** `action` (`BUY`, `FILL`, `CREATE_BUY`, `CREATE_SELL`,
  `CANCEL`) plus `orderId`, `code`, `quantity`, `price` as each action needs;
  carried as the `GRAND_EXCHANGE` kind of
  [ManualCommand](#manualcommand--manualtaskreport), validated at submission.
- **Upstream:** https://docs.artifactsmmo.com/concepts/grand_exchange/
- **Status:** local object, wired (manual v1, no retry).

## ManualCommand / ManualTaskReport

- **Represents:** one manual order from the front-end (roadmap #10-#12),
  queued for a crew member and run at the Manual priority. Local-only
  object, no upstream of its own.
- **Shape (v1, local):** `code`, `monster`, `npc`, `quantity`, `action`,
  `orderId`, `price` (each order reads only the fields it needs, validated at
  submission) and an optional `character` overriding the routing. Orders:
  `GATHER` (code, optional quantity), `FIGHT` (monster), `GROUP_UP`
  (monster), `GRIND` (monster, code, quantity), `MERCHANT_SELL` /
  `MERCHANT_BUY` (npc, code, quantity), `BANK_USE` / `BANK_DESTROY` (code,
  quantity), `GRAND_EXCHANGE` (action +
  orderId/quantity or code/quantity/price, see
  [GeAction](#geaction-grand-exchange-order)). Held in one in-memory FIFO by
  `ManualTaskService`; submitted at `POST /commands/...` (`grand-exchange`,
  `merchant-buy`, `merchant-sell`, `gather`, `fight`, `group-up`, `grind`,
  `bank-use`, `bank-destroy`).
- **Routing:** gather → the gatherer of the resource's skill (mining → miner,
  woodcutting → woodworker, alchemy → alchemist; fishing falls back to the
  alchemist, the manual lane's odd-job runner); fight/grind → the fighter;
  merchant errands, GE and bank item actions → the alchemist. An explicit
  `character` (a roster name) wins over the role.
- **Report:** `ManualTaskReport` (`id`, `order`, `command`, `runner`, `state`
  `QUEUED`/`RUNNING`/`DONE`/`FAILED`/`CANCELLED`, `submittedAt`, `finishedAt`,
  `detail`), served newest-first at `GET /commands/manual`, the last 50 kept;
  the family GETs (`/grand-exchange`, `/merchant-buy`) filter it,
  `GET /commands/manual/{id}?wait=true` awaits one order's outcome and
  `DELETE /commands/manual/{id}` cancels a queued one. A POST's
  `Idempotency-Key` header replays the original report on a retry.
- **Upstream:** none of its own beyond the actions it drives (gathering,
  fight, `npc/buy`/`npc/sell`, `action/use`/`action/delete` for bank item
  actions, the Grand Exchange actions, the group-up call for bosses).
- **Status:** local object, wired (manual v1, no retry, in-memory).

## Raid / BossEncounter

- **Represents:** a cooperative fight (up to 3 characters per boss, raids with
  shared boss HP). The target of group-up logic.
- **Upstream:** https://docs.artifactsmmo.com/concepts/raids/
- **Shape (v2):** the `Raid` catalog entry (`code`, `monster`, `schedule`,
  `rewards`, `status`, `next_start_at`, `active_instance`/`latest_instance`
  with `total_hp`/`remaining_hp`/`participant_count`/`result`) plus the
  local-only `RaidEncounter` (roadmap #9): `raid`, `boss`, `target` (the raid
  map tile), `leader` (the fighter), `participants` (the fixed trio),
  `armedAt`, the `ready`/`rested` sets, `fights`, `potions` (the survival
  gate's resolved loadout) and `phase`
  (`PREPARING` / `FIGHTING` / `RESTING` / `DONE`).
- **Notes:** the raid map's content code is the raid code
  (`GET /maps?content_type=raid`), so routing reuses #8's
  `moveToNearest(character, contentType, code)`. The gate reads the team
  simulation's `survivalRate` (every character alive at the end), not its
  `winRate` (boss killed): a raid fight is won by surviving all 100 turns too.
- **Status:** done (v1) — catalog pinned (model `Raid`),
  `RaidService`/`RaidEncounter` landed, rewards claimed through pending items,
  run state on the report API. Raid websocket events stay unsubscribed on
  purpose: the schedule keeps us ahead of them.

## ActionLog / FightResult

- **Represents:** the result of an action (fight outcome, xp/gold gained, drops,
  consumption of items) used both for logic and reporting.
- **Upstream:** action logs — https://docs.artifactsmmo.com/concepts/actions/
- **Notes:** prime candidate for Mongo persistence (report feed, history).
- **Status:** pinned — pinned (models `GameLog`, `FightResult`, `CombatResult`)

## InterCharacterMessage

- **Represents:** the work units on the internal queue between the 5
  character loops (`engine/WorkPool`). Local-only object, no
  upstream.
- **Shape (v2):** `WorkChunk` — `requester`, `itemCode`,
  `quantity` (chunks hold 80 units), `state` (`OPEN` / `LOCKED`),
  `claimedBy` (the lock: the crew member working it), `banked` (units
  delivered), `carried` (units the claimer holds right now — a display
  estimate, never part of reconcile or completion), `createdAt` (30-minute
  TTL, pruned lazily). The pool is
  **free**: a chunk is not addressed to a character, any crew member able to
  serve it claims it (a gatherer whose skill level covers the resource, the
  fighter for monster drops). The requester reconciles the OPEN chunks to its
  current shortfall every pass; a chunk completes (lock releases) when its
  quantity is banked. A serving pass is bounded by the chunk's remaining need
  (`quantity − banked − carried`): the bag is only the upper bound. Progress
  is reported from the serving character's own snapshots, never a shared bank
  delta. A character that cannot serve a chunk **releases** it
  (lock cleared, progress kept) and remembers the item until restart instead of
  dropping the crew's need; whoever can still serves it. The same deferral
  covers a resource the world exposes no tiles for (an event-only resource
  between windows): `ResourceProduction` releases the lock, banks what the
  pass gathered, and remembers the resource until restart, so no pass dies on
  the missing tile. A chunk whose item only boss-type monsters drop is
  **group content**: no lane claims it (the roaming grind targets NORMAL/ELITE
  monsters only) and it never counts as servable solo work; the combat lane
  instead asks the group-up for the boss that drops it, the trio fights, loots
  and banks, and the requester's reconcile completes the need from the bank.
  Before another fight is asked for, a coverage gate counts the bank plus
  every account character's carried units — a group fight loots each
  participant independently, so the drops still in the three bags already
  count toward the need. The bank is the
  hand-off — there is no ack message.
- **Status:** pinned for material work — landed, locks and progress
  observable via `WorkPool.queue()` (the read the report API, #6,
  will expose).

## GroupUpCall (crew rendezvous)

- **Represents:** a request for several characters to meet at a boss tile
  and fight it together (roadmap #4 group-up). Local-only object, no
  upstream.
- **Shape (planned):** `bossCode` (the monster), `target` (map tile of the
  boss), `participants` (v1: fighter leader + crafter + woodworker),
  `requestedBy` (the crafter for uncraftable gear needs, the serving combat
  pass for boss-only material chunks), `state` (`REQUESTED` / `TRAVELING` /
  `READY` / `FIGHTING` / `DONE` / `FAILED`), per-participant readiness, `createdAt`
  (30-minute expiry, like chunks).
- **Upstream mechanics it must respect:** multi-character fights are
  `boss`/`raid_boss` only, max 3 of our characters, all on the same map,
  `participants` in the fight body; the monster targets by threat 90% /
  lowest HP 10%; group XP uses the floored average level with per-character
  wisdom; boss rewards are granted per character.
- **Status:** pinned for the call and the pass — `GroupUpCall`'s state machine
  lives on `engine/GroupUpBoard` and `pilot/GroupUpService` runs it; the
  crafter's trigger, the combat lane's boss-only-chunk trigger
  (`CombatChunkWork.requestGroupFights`, 2026-12-28) and the manual boss
  order (`GroupUpService.requestBoss`,
  roadmap #12) all post calls through the same team gate.

## ApiErrorRecord (API error log)

- **Represents:** one failed game API call, persisted so it can be fixed
  later: `occurredAt`, `method`, `path`, `params`, `statusCode` (null = no
  response), `errorCode`, `message`, `errorData`, request/response bodies
  (capped, 8 KB), `character` (derived from `my/{name}/...`), `exception` and
  `stackTrace` for network failures.
- **Upstream:** none — local-only, filled by the API client's error capture
  (`GameApiHttp` → `ApiErrorRecorder`).
- **Notes:** never stores the Authorization header, and drops bodies for
  credential-bearing paths (`token`, `accounts/*`, password/email changes) —
  the token endpoint's response carries the issued token. Mongo collection
  `api_errors`, 90-day lazy retention; read via `GET /report/errors`.
- **Status:** pinned — model `observability/ApiErrorRecord` + `MongoApiErrorStore`.

## DiscordAlert (game API error alert)

- **Represents:** the Discord notification twin of [ApiErrorRecord]: what a
  failed game API call looks like when it pages a human. Local-only object,
  no upstream.
- **Shape:** one Discord embed — title (`Game API <status> error` or
  `Game API <status> burst`), the call signature (`method path`), the game
  error code, the character, the message and an occurrence count. Never
  request/response bodies or stack traces: a Discord destination's
  retention is out of our control, unlike the local 90-day Mongo log.
- **Delivery:** a channel webhook (`webhook-url`) and/or a direct message
  (`bot-token` + `dm-user-id`, a headless bot — the DM channel is opened
  once per process and reused; no gateway, no intents). The bot token is a
  full account credential: it only ever travels in the Authorization
  header, never in a log or a payload.
- **Posting policy:** one alert per `method + path + status` per 5-minute
  window (repeats fold into the next alert); the timegate statuses 429/499
  are quiet — only a burst of 10 inside a window alerts; a rolling
  5-per-minute ceiling bounds everything. Blank webhook = inert alerter.
- **Status:** pinned — model `observability/DiscordAlertService` + config
  `artifacts-client.alerts.discord.*`, fanned out from the game API's error
  capture by the composite `ApiErrorRecorder`.

## WsEnvelope (websocket message)
- **Represents:** the wrapper for messages arriving on the game websocket —
  world events and notifications.
- **Upstream:** https://docs.artifactsmmo.com/members/websockets/ (verified
  2026-12): every message is `{ "type": <code>, "data": <schema> }`; `data`
  reuses the HTTP API schema where one exists.
- **Shape:** `type` (subscription-code string) + `data` decoded per code —
  `ActiveEvent` for `event_spawn`/`event_removed`, `GameLog` for
  `account_log`; `version` was pinned live as `{"version":"9.0.0"}` (a plain
  object with the server version); `announcement` is not schema'd upstream
  and has not been observed yet — both are stored as raw JSON. Unknown codes
  decode as raw JSON, are logged and dropped — never fatal.
- **Status:** pinned — decoded by the world listener (#5).

## WorldEventRecord (event-store document)

- **Represents:** one persisted notification — the log/event store backing
  #6's event feed and activity history. Local-only object, no upstream.
- **Shape:** `type` (subscription code), `payload` (decoded data),
  `receivedAt`. The **active-events view** is derived, never read straight
  off the feed: `event_spawn`/`event_removed` deltas plus one
  `GET /events/active` refetch after every (re)connect, so a disconnect
  cannot leave it stale. Documents are pruned lazily on write past a
  30-day feed retention (`MongoWorldEventStore.FEED_RETENTION`).
- **Status:** shaped — defined by the world-listener detailing (#5).

## SimulationReport / SampleBattle

- **Represents:** the aggregate outcome of a battle-simulation batch — battles,
  win rate, HP left (lowest/mean/highest), consumables taken, execution time —
  plus one narrated sample battle for the printed report.
- **Upstream:** none — local-only, backing the battle simulator
  ([roadmap.md](roadmap.md) feature #7).
- **Notes:** `renderReport` prints it, filled by `BattleEngine.runSimulation`
  (the run closest to the average turn count becomes the sample battle).
  HP-left statistics are defined on wins; XP/gold means are per win; drops are
  batch totals.
- **Status:** pinned — produced by the batch runner.

## SimulationRequest / SimulationView

- **Represents:** one HTTP simulation order from the front-end and the
  flattened report it gets back (roadmap #19). Local-only objects, no upstream
  counterpart; they wrap [SimulationReport] for the wire.
- **Shape:** the request names `character` and `monster` (upstream catalog
  keys), `runs` (1–10 000), optional `seed`, `includeLogs`, a `gear` overlay
  (equipment slot wire name → item code, applied on top of the live snapshot)
  and an optional `potions` utility loadout (code + equipped quantity, at most
  two stacks of at most 100). The view carries the aggregate fields plus
  `losses` and `executionMillis`; its `sampleBattle.log` is empty unless logs
  were asked for.
- **Notes:** the front-end chooses the loadout (best bank gear for the
  monster, or hand-picked) and this backend only simulates it. The endpoint
  makes free game reads only (character, monster, item catalog) and never a
  game action.
- **Status:** pinned for the local endpoint (`POST /simulation/local`).

## EquippedPotion / PotionEffect / BattleData

- **Represents:** the character's equipped utility potions — item effects
  decoded into engine terms (`restore`, `splash_restore`, `boost_dmg_*`,
  `boost_res_*`, `boost_hp`, `antipoison`, anything else unsupported) with the
  equipped quantity — plus the fetched simulation inputs (character, monster,
  potions).
- **Upstream:** effect codes and semantics pinned from the live item catalog
  (`/items/{code}`); quantities from the character's utility slots.
- **Notes:** boost potions are consumed at fight start (one per fight, effects
  last the fight); restore potions are drunk at the start of the character's
  turn when more than half the HP is lost; antipoison potions are drunk while
  poisoned. Group fights use the same per-character stacks, and splash-restore
  is pinned from the catalog and the official logs: at the start of the turn it
  heals the most-wounded *other* character when that one is below 50% HP, never
  the drinker. `PotionResolver` reuses this to answer whether bank potions
  turn a losing group fight into one that clears the engagement gate
  (`SimGate`: 100% over 30 battles).
- **Status:** pinned — `EquippedPotion.fromItem` decoding, unit-tested against
  catalog payloads; team consumption and the resolver are unit-tested.

## TeleportPotion / travel cost (movement decision)

- **Represents:** a teleport consumable of the item catalog and the travel
  decision it feeds — drink it or walk.
- **Upstream:** the item's `effects` (`teleport`, value = destination map id)
  from `GET /items`; the destination map ids resolve against the persisted
  world graph. The live catalog has five (recall, forest bank, enchanted,
  sandwhisper, lava underground potions).
- **Shape:** `TeleportPotion(item, destinationMapId)`. A route is priced in
  seconds: 5 s per walked cell and per transition (the game's movement
  cooldown), 3 s per item use (the default action cooldown). A potion is kept
  only when `3 s + walk(destination → target)` strictly beats
  `walk(current → target)`; the cheapest wins, and any reachable potion beats
  an unreachable walk.
- **Notes:** `ConsumableCatalog` supplies the stock. The production
  `GameConsumableCatalog` scans the item catalog once (consumable and utility
  types) and caches code → destination; `Empty` is the inert source (movement
  just walks).
  Only the inventory is travel stock (equipped utility potions are a combat
  loadout). `BankService` keeps it stocked: no deposit takes more than 2 of
  each kind and every bank visit tops them back up from the bank; the bank
  reserve itself is the [PotionStock](#potion--potionstock-bank-reserve) (#21).
- **Status:** pinned for movement v1 (roadmap #14).

## Food (fight stock)

- **Represents:** a food consumable of the item catalog, carried for fights.
- **Upstream:** consumable items whose effect is `heal`, value = HP restored
  (`GET /items`; the live catalog has 24 foods, 50–800 HP).
- **Shape:** `Food(item, heal)` in the `ConsumableCatalog`. A fighter on a
  fighting task provisions after equipping its gear: when it carries no food
  it can use, it takes one stack of the bank's highest-heal food whose use
  conditions the character meets (`conditionsMet` — `level`, `gold`, carried
  items), up to `ConsumableStockService.FOOD_TARGET` (10) units, walking to a
  bank only when the bank actually has usable food. `CombatService.recover`
  consumes it when wounded: the least-wasteful units covering the missing HP
  are eaten first (batched per item code — eating is one 3s action however
  many units it consumes), unusable food is left in the bag, a use still
  refused with 496 falls back to resting, and rest heals only the remainder
  at 1s per 1% missing HP. Recovery runs before a gear swap too: the game
  refuses — 483 — to unequip HP-granting gear while current HP sits at or
  below what it grants, so `TaskGearService` heals a wounded character to
  full before the swap (one recover-and-retry if a stale snapshot still
  catches a 483).
- **Notes:** cooked by the alchemist (#21/009): `CraftPlanner.bankCookChoices`
  lists every cooking recipe the bank fully pays for and whose ingredients no
  other trade uses, and `AlchemistCookJob` works them in rotation
  (`CookRotation`) - there is no food reserve target, the batch is bounded per
  pass, and a zero-XP recipe is kept since its product is still food. A
  cooking craft only consumes the bank: no delegation, no gathering and no
  merchant buy for its ingredients, so it is skipped (retried next pass) when
  the bank is short. A shared material is never consumed by food.
- **Status:** pinned for provisioning v1, recovery consumption and food stock
  (#22, #21).

## Potion / PotionStock (bank reserve)

- **Represents:** one potion of the item catalog and the bank reserve kept for
  it. A potion is any item of subtype `potion`, whatever its item type:
  teleport potions are `consumable`, combat potions `utility`.
- **Upstream:** the item catalog (`GET /items?type=consumable|utility`),
  scanned once by `GameConsumableCatalog` and cached.
- **Shape:** `Potion(item, kind)` with `kind` = `HEALING` (`restore` /
  `splash_restore`), `TELEPORT` (`teleport`) or `OTHER` (boosts, antidotes, …),
  first match in that order. `PotionStockPlanner` gives each kind a target:
  400 healing, 200 teleport, 100 other; a kind enters restock when its bank
  stock is strictly under half the target, then runs to the target
  (hysteresis held in memory by `ConsumableStockService`), most depleted
  first.
- **Notes:** one kind is brewed per alchemist pass, at most 20 units
  (`ConsumableStockService.MAX_CRAFTS_PER_PASS`) and no more than the bank can
  pay right now; materials go through the crafter's ladder
  (`MaterialCrafter`), so a delegated material waits for the bank while the
  starter gathering serves the chunk. Recipe-less or over-level potions are
  skipped, and so is a kind whose material closure the crew cannot serve
  (nobody's gathering or craft level covers a material, or its resource has
  no live tile — an event resource between windows): `restockPotions`
  resolves the closure against the crew before planning, so a restock nobody
  can supply is never queued.
- **Status:** pinned for stock v1 (roadmap #21) — `PotionStockPlanner` and
  `ConsumableStockService.restockPotions`, unit-tested.

## MonsterEffect

- **Represents:** one monster combat effect, decoded from the monster's
  `effects` array into engine terms.
- **Upstream:** codes and descriptions pinned from the `/effects` catalog.
- **Notes:** all 14 combat keywords are simulated (burn, poison, healing,
  reconstitution, lifesteal, void_drain, berserker_rage, frenzy, greed,
  barrier, sun_shield, enchanted_mirror, corrupted, protective_bubble).
  `shell`, `guard`, `healing_aura`, `vampiric_strike` and `christmas_magic`
  are rune-side keywords no monster carries today (see HeroEffect);
  `christmas_magic` is seasonal. Where the catalog leaves details open (burn
  decay, void-drain basis, frenzy duration, corrupted granularity, bubble
  re-roll timing), the choice is documented on the effect type.
- **Status:** pinned — `MonsterEffect.from` decoding, one unit test per
  simulated effect.

## HeroEffect

- **Represents:** one combat keyword granted by a character's equipment
  (runes), decoded from the character snapshot's `effects`.
- **Upstream:** `/effects` catalog descriptions, cross-checked against the
  official `simulation/fight` logs.
- **Notes:** `shell`, `healing_aura` and `guard` are simulated in group
  fights. Shell (protection rune): once per combat, at the start of the
  bearer's turn below 40% HP, +40% resistance to all elements for 3 of the
  bearer's turns; boss/raid fights only. Healing aura: at the end of every
  second bearer turn, heals each other living ally for 10% of their max HP,
  clamped to missing HP, never the bearer. Guard: at the start of the
  bearer's turn, if an ally is below 50% HP, protects the lowest-HP-percent
  ally and redirects 50% of its damage to the bearer until the bearer's next
  turn (max 3 activations per combat). Vampiric strike: after a crit that
  dealt HP damage, heals the lowest-HP ally for 30% of the HP damage dealt
  that turn (floored), at most once every 3 turns, never the bearer (the
  absolute-vs-percent HP choice is unverified: all official test characters
  shared one max HP). `christmas_magic` is not decoded (seasonal). Runes are
  equipped per the group-fight doctrine (roadmap #8: the tank wears the
  protection rune, the strikers offensive runes); a rune carrying a
  monster-side keyword (`burn`, `lifesteal`, …) is worn but **not**
  simulated for a hero — the gates stay pessimistic, which is safe
  (roadmap #7's engine note).
- **Status:** pinned for shell, healing aura, guard and vampiric strike
  against the official logs (14 damage → 8 under shell, crit 21 → 12; +19 HP
  on a 190-HP ally; 28 of 56 damage redirected by guard; 95 damage → 28 HP
  healed by vampiric strike).

## CharacterObjective (front-end label)

- **Represents:** what one crew member is working toward right now, as one
  short label for the report front-end (roadmap #23). Local-only object, no
  upstream counterpart.
- **Shape:** `CharacterObjectiveView` (`character`, `kind`, `label`,
  `updatedAt`) served by `GET /report/objectives`, the same label embedded per
  loop in `GET /report/status`. `kind` is one of `MANUAL`, `WORK`, `RAID`,
  `EVENT`, `JOB`, `ERROR`, `IDLE` — resolution priority in that order.
- **Sources:** `pilot/ObjectiveTracker` holds the published labels (manual
  lane, raid run, event lane, job engine; one entry per character and kind,
  cleared at pass end). `report/ObjectiveService` resolves them at read time
  and derives `WORK` from the bus's locked chunk (item, requester,
  `min(quantity, banked + carried)/quantity`, labelled `Je récolte …`). The job engine hands each pass a
  `PassObjective` reporter: the label starts at the job's `passLabel` and the
  job replaces it with its branch's first-person intent (`Je fais une tâche`,
  `Je récolte <resource> pour fabriquer <product>`, …), last label wins.
  `IDLE` is the `Au repos` fallback with a null `updatedAt`; `ERROR` carries
  the last failure's cause (`Erreur : …`) and is dropped as soon as the
  character publishes another objective. Nothing is persisted.
- **Status:** pinned for roadmap #23.

---

## CraftCandidate / LoadoutCandidate (craft advisor)

- **Represents:** one usable item (craftable or not) resolved for a wearer, and
  a set of them evaluated as one loadout against a monster (roadmap #24).
  Local-only objects, no upstream counterpart.
- **Sources:** the item catalog (`Item.craft`, `effects`, `type`, `subtype`,
  `level`), the character snapshot (worn slot codes, level, craft skill levels)
  and `bank_state`.
- **Shape:** `CraftCandidate(item, slot?, replaces?, availability, quantity,
  skillReady)` — `slot` null for a potion stack, `replaces` the worn piece the
  candidate would swap out, `availability` = `ItemAvailability(known, stock,
  missing, recipeKnown)`, `skillReady` whether the craft level covers the
  recipe; `craftableNow` = both. The pool is the whole usable catalog, sampled
  across each slot group's ladder, and only the bank distinguishes owned
  (excluded) from missing materials (annotated).
  `LoadoutCandidate(items)` carries the stable `key`, its `setSize` and
  `seedFor(base)`; `CandidateOutcome(candidate, battles, wins, meanTurns)` is one
  simulated sample. `AdvisorReportView` is the wire shape (query, seed,
  baselineWinnable, ranked recommendations, bestAttempt, bounds, unsupported,
  notes).
- **Status:** pinned for roadmap #24.

---

## GearLoadout / GearPlan (simulated and planned loadouts)

- **Represents:** the shared 13-slot equipment table, the operator's what-if
  overlay, and the read-only bank plan the front edits from (roadmap #25).
  Local-only objects, no upstream counterpart.
- **Sources:** the character snapshot (worn slot codes), the item catalog
  (`type`, `effects`, `craft`), `bank_state` and the monster catalog (for the
  resist-aware score).
- **Shape:** `GearLoadout.SLOTS` is slot wire name → expected item type (13
  slots, utility excluded); an overlay is `slot → item code`; applying it
  removes the worn item's effects, adds the requested one's and writes the
  code into the slot. `GearPlanView(character, monster, monsterName, bankKnown,
  slots)` holds `GearSlotPlanView(slot, type, worn?, options, best?)` with
  `GearOptionView(code, name, level, score, stock)` ranked by
  `GearScoring.combatAgainst`, and `best` only when strictly above the worn
  score and still in stock. `SimulationLoadoutView(slots, potions)` is what the
  engine fought with: `LoadoutSlotView(slot, code?, name?, source)` with
  `source` `WORN` or `OVERLAY`, and `PotionStackView(code, name, quantity)`.
- **Endpoints:** `POST /simulation/local` (the `loadout` block of its
  response), `POST /simulation/gear-plan`, `POST /advisor/crafts` (its `gear`
  query field and per-item `recipe` lines).
- **Status:** pinned for roadmap #25.

---

## CraftOrder (manual CRAFT order)

- **Represents:** the operator's "we need to craft this" ask, run by the manual
  lane: one item and quantity, routed to the crew member owning the recipe's
  craft skill (roadmap #25).
- **Sources:** `ManualCommand(code, quantity?, character?)` posted to
  `POST /commands/craft`; the report is the usual `ManualTaskReport`; the
  delegated materials live in the shared pool's `WorkChunk`s with
  `goal` = the crafted item.
- **Shape / lifecycle:** `QUEUED → RUNNING → DONE` (crafted or already banked),
  `RUNNING → WAITING` when materials were delegated (the order returns to the
  lane's back and retries on later passes), `→ FAILED` for an uncraftable item
  or an API refusal, `QUEUED|WAITING → CANCELLED` by the front, which also
  releases the goal's open chunks (`WorkPool.releaseGoal`) while a
  locked chunk finishes and banks. `detail` carries the summary or the queued
  materials.
- **Status:** pinned for roadmap #25.

---

## Conventions for this file

- When filling in a section: list the fields we keep, the endpoint(s) that source
  them, and any local-only enrichment (e.g. map cache, loop state).
- An object only appears in code once its section here is at least `shaped`.
- New objects discovered while detailing a feature get a stub section first.
