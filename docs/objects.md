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
- **Status:** pinned — pinned (models `Bank`, `Gold`, `DataPage<SimpleItem>` bank items)

## PendingItems

- **Represents:** the overflow queue for items received while offline/full.
- **Upstream:** https://docs.artifactsmmo.com/concepts/pending_items/
- **Status:** pinned — pinned (model `PendingItem`, claim action wired)

## Task

- **Represents:** a random objective (gold/task-coin rewards) with its lifecycle
  (accept → complete → exchange).
- **Upstream:** https://docs.artifactsmmo.com/concepts/tasks/
- **Status:** pinned — pinned (models `Task`, `TaskFull`, action lifecycle wired)

## Achievement

- **Represents:** account-level progression / season badges.
- **Upstream:** https://docs.artifactsmmo.com/concepts/achievements/
- **Status:** pinned — pinned (models `Achievement`, account achievements reads)

## GrandExchangeOrder

- **Represents:** a buy/sell order on the player market.
- **Upstream:** https://docs.artifactsmmo.com/concepts/grand_exchange/
- **Status:** pinned — pinned (models `GrandExchangeOrder`, `GrandExchangeOrderHistory`, actions wired)

## Raid / BossEncounter

- **Represents:** a cooperative fight (up to 3 characters per boss, raids with
  shared boss HP). The target of group-up logic.
- **Upstream:** https://docs.artifactsmmo.com/concepts/raids/
- **Status:** pinned — catalog pinned (model `Raid`); the group-up **encounter** object is still to shape

## ActionLog / FightResult

- **Represents:** the result of an action (fight outcome, xp/gold gained, drops,
  consumption of items) used both for logic and reporting.
- **Upstream:** action logs — https://docs.artifactsmmo.com/concepts/actions/
- **Notes:** prime candidate for Mongo persistence (report feed, history).
- **Status:** pinned — pinned (models `GameLog`, `FightResult`, `CombatResult`)

## InterCharacterMessage

- **Represents:** the work units on the internal queue between the 5
  character loops (`engine/InterCharacterBus`). Local-only object, no
  upstream.
- **Shape (v2):** `WorkChunk` — `recipient` (the gatherer, resolved by the
  requester from the material's gathering skill), `requester`, `itemCode`,
  `quantity` (chunks are ≤ 80 units), `state` (`OPEN` / `LOCKED`),
  `claimedBy` (the lock: the gatherer working it), `banked` (live progress),
  `createdAt` (30-minute TTL, pruned lazily). The requester reconciles the
  OPEN chunks to its current shortfall every pass; a chunk completes (lock
  releases) when its quantity is banked. The bank is the hand-off — there
  is no ack message.
- **Status:** pinned for material work — landed, locks and progress
  observable via `InterCharacterBus.queue()` (the read the report API, #6,
  will expose). `GroupUpCall` (meet at tile T for boss/raid B) remains a
  stub, waiting on multi-character combat.

## WsEnvelope (websocket message)

- **Represents:** the wrapper for messages arriving on the game websocket —
  world events and notifications.
- **Upstream:** https://docs.artifactsmmo.com/members/websockets/ (verified
  2026-12): every message is `{ "type": <code>, "data": <schema> }`; `data`
  reuses the HTTP API schema where one exists.
- **Shape:** `type` (subscription-code string) + `data` decoded per code —
  `ActiveEvent` for `event_spawn`/`event_removed`, `GameLog` for
  `account_log`; `announcement`/`version` are not schema'd upstream, their
  exact payload is pinned at implementation. Unknown codes decode as raw
  JSON, are logged and dropped — never fatal.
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
  poisoned. Splash-restore is decoded but not simulated in 1v1 engine v1.
- **Status:** pinned — `EquippedPotion.fromItem` decoding, unit-tested against
  catalog payloads.

## MonsterEffect

- **Represents:** one monster combat effect, decoded from the monster's
  `effects` array into engine terms.
- **Upstream:** codes and descriptions pinned from the `/effects` catalog.
- **Notes:** all 14 combat keywords are simulated (burn, poison, healing,
  reconstitution, lifesteal, void_drain, berserker_rage, frenzy, greed,
  barrier, sun_shield, enchanted_mirror, corrupted, protective_bubble);
  `shell`, `guard`, `healing_aura`, `vampiric_strike`, `christmas_magic` decode
  as known-but-unsimulated. Where the catalog leaves details open (burn decay,
  void-drain basis, frenzy duration, corrupted granularity, bubble re-roll
  timing), the choice is documented on the effect type.
- **Status:** pinned — `MonsterEffect.from` decoding, one unit test per
  simulated effect.

---

## Conventions for this file

- When filling in a section: list the fields we keep, the endpoint(s) that source
  them, and any local-only enrichment (e.g. map cache, loop state).
- An object only appears in code once its section here is at least `shaped`.
- New objects discovered while detailing a feature get a stub section first.
