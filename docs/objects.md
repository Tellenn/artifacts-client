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
- **Notes:** we will likely cache a local map graph for pathing/group-up logic.
- **Status:** pinned — pinned (model `GameMap`, verified against live `/maps` payload; local map cache still to build)

## WorldEvent

- **Represents:** a time-limited game event (exclusive monsters/resources/NPCs).
  Received via the websocket and/or polled.
- **Upstream:** https://docs.artifactsmmo.com/concepts/events/
- **Status:** pinned — pinned (models `Event`/`ActiveEvent`; WS delivery still to plan in the world-listener feature)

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

- **Represents:** a message on the internal bus between the 5 character loops.
  Known kinds: `MaterialRequest` (need N × item X), `GroupUpCall` (meet at tile T
  for boss/raid B). Local-only object, no upstream.
- **Status:** stub

## WsEnvelope (websocket message)

- **Represents:** the wrapper for messages arriving on the game websocket —
  world events and notifications. Exact schema pinned from upstream when the
  world-listener feature is planned.
- **Status:** stub

## SimulationReport / SampleBattle

- **Represents:** the aggregate outcome of a battle-simulation batch — battles,
  win rate, HP left (lowest/mean/highest), consumables taken, execution time —
  plus one narrated sample battle for the printed report.
- **Upstream:** none — local-only, backing the battle simulator
  ([roadmap.md](roadmap.md) feature #7).
- **Notes:** `renderReport` prints it, filled by `BattleEngine.runSimulation`
  (the run closest to the average turn count becomes the sample battle).
  HP-left statistics are defined on wins; consumables are counted as 0 — not
  simulated yet.
- **Status:** pinned — produced by the batch runner; consumables pending.

---

## Conventions for this file

- When filling in a section: list the fields we keep, the endpoint(s) that source
  them, and any local-only enrichment (e.g. map cache, loop state).
- An object only appears in code once its section here is at least `shaped`.
- New objects discovered while detailing a feature get a stub section first.
