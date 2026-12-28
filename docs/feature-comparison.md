# Feature comparison: main ↔ v2

> **Snapshot** 2026-12-07 · `main` = a8eebdd (origin/main) · `v2` = 3c27fa9 + the current working tree.
> **Scope:** capabilities — what the product can do — not how it is built. A feature counts
> as available when it is wired into something a user or the bot can actually use.
>
> **Legend:** ✅ available · 🟡 partial / in progress · ❌ not available

`main` is the original, fully-grown bot; `v2` is a ground-up rewrite whose history
starts fresh, so a plain `git diff` mostly reports deletions. This document compares
capability inventories instead: what `main` offers (§1), what `v2` offers (§2), a
side-by-side matrix (§3), and what `v2` could still be missing (§4).

---

## 1. Features available on main

Five hard-coded characters (crafter, fighter, alchemist, miner, woodworker) each run
an autonomous thread; the game referential is mirrored into MongoDB; a local battle
simulator drives fight decisions; REST + STOMP + Prometheus expose state.

### Game API & character actions

- Typed HTTP client fleet for the whole gameplay API (one client per resource, shared
  transport base: auth, envelopes, paging).
- Transport resilience: pre-emptive cooldown waits, reactive 429/499 retries with
  bounded budgets, 502 retry on GETs, proactive rate-limit-header pacing, a dedicated
  simulation rate limiter.
- ~60 typed API exceptions mapped from status codes; every failed call persisted with
  endpoint, status, body and stacktrace.
- Character actions: move, rest (consumes healing items), equip/unequip, destroy,
  claim pending items, gather, craft, recycle, fight, 3-character boss fight, task
  accept / abandon / complete / exchange.
- Account reads: server status, character list/detail, bank details, achievements
  (TTL-cached), events, NPC items, GE orders/history, live raid status.
- Server clock alignment at boot; blocking server-availability gate before anything
  else starts.

### Autonomy & crew management

- One raw thread per character, anti-duplication invariant, publication-before-start,
  bounded graceful shutdown.
- Five deep role jobs: crafter (leveling cycles, bank cleanup, pending-item claims,
  unique artifacts, bank-slot purchase), fighter (monster-task cycle), alchemist
  (cooking, teleport-potion restock, potion stock target), miner/woodworker (catch-up
  to the crafter, intermediate stock caps, monster tasks when idle).
- Tutorial bootstrap on job init (unequip and bank the starter stick, empty bag, rest).
- Mission preemption with priorities (`DEFAULT < AUTOMATIC < HUMAN_ORDER`), sync or
  async missions, default behaviour restarted after a mission, human missions never
  preempted.
- Crash restart with 1 s → 60 s exponential backoff, reset after 10 min uptime.
- Cross-job material-responsibility handoff.
- Per-character objectives + fine-grained step context exposed for the UI.
- Event-driven interruptions from the game websocket: merchant spawn → trader buys/
  sells, resource apparition → designated gatherer (level gates), monster spawn →
  simulator-gated fighter mission with a failure cap.

### Combat & simulation

- Simulation gate before every real fight (remote API simulation, cached verdict,
  `losses ≤ 1` threshold).
- Remote simulation client, rate-limited.
- Local Monte-Carlo battle simulator: initiative order, DoTs, elemental damage, crits,
  threat/target AI, potions, 100-turn cap; 27 effect handlers behind a registry;
  equipment → active-effects resolver.
- Auto-loot fight loop, fight-for-item targeting, training with level penalty.
- Boss-fight orchestration: 3-character party with thread reservation, TANK/DPS
  preparation, best bank gear + boss potions, simulation gate, repeated fights for
  item drops.
- Raid scheduling (2-minute lead, own executor, started on `ApplicationReadyEvent`)
  and raid fighting: party reservation, bounded wait for the instance, fight until
  finished, auto-reschedule.
- Combat metrics as Micrometer counters.

### Economy

- Bank operations with capacity guards and resync, gold deposit/withdraw, "empty bag
  but keep one teleport potion per type", bank-slot purchase.
- Persisted bank-quantity cache + in-memory per-item reservations.
- Grand Exchange auto-buy driven by ROI (unit cost vs gold-per-second × estimated
  seconds to self-produce), never NPC/task-only items, with race handling.
- Human GE order missions (buy/sell/cancel) with stock/gold pre-checks and REST
  endpoints (202/409/400 semantics).
- Merchant NPC trading: sell/buy, one-time purchase registry, fixed-merchant lookup,
  pearl arbitrage.
- Human merchant buy missions + REST endpoint.

### Progression

- Task/quest cycling with reward-gacha exchange and strongest-killable fallback.
- Persistent gathering task pool in Mongo: atomic claim slices, production reporting,
  external-production absorption, REST status, 60 s orphan sweep, 24 h purge.
- Recursive craft-or-gather resolver (craft / gather / GE buy / NPC trade) with a
  recipe-obtainability pre-check.
- Crafting leveling engine: best XP/craft with wisdom window, milestone batching,
  rare-material reserve floors, craft-and-recycle loop with full-bag backoff.
- Recycling (including "enhanced" recycling above level 20).
- Achievement tracking, with role-selected objectives executed at max level.
- Unique-artifact stockpiling (target 5 per type, gathered via boss fights).
- Teleportation: best destination by cells saved, recall restock, integrated into
  movement.
- BFS transition pathfinding, closest-map lookup, resource/monster geography helpers.

### Data & persistence

- Version-gated referential sync (items, maps, monsters, effects, resources, raids),
  interrupt-safe replace-the-world semantics; map region enrichment; transition
  mapper sync.
- Unconditional bank sync each boot; character sync/creation; raid backfill.
- 12 Mongo collections with API-shaped read facades.
- Crafted-items ledger (partial).
- Client-error log persistence (query methods currently unused).
- Game websocket client (reconnect with backoff) + incoming-event metrics.

### Interfaces

- REST reads: `/characters`, `/characters/objectives`, `/items`, `/bank/items`,
  `/bank/details`, `/gathering-tasks`.
- REST commands: GE buy/sell/cancel, merchant buy → async missions.
- Simulation endpoints: remote simulation with bank-gear overlay, local Monte-Carlo
  with run count and logs.
- STOMP push of every character snapshot to `/topic/characters` (SockJS `/ws`).
- Metrics: API timer, mission duration, thread gauges, combat counter, event counter.
- Actuator `health`, `info`, `prometheus`.
- Optional API-token security for mutating routes + actuator, CORS/STOMP origin
  restrictions.
- 10-minute rate-limit housekeeping log.
- Angular front-end support (external repo).

### Ops & deployment

- Multi-stage Docker image; compose stack (app, Mongo, Prometheus, Grafana);
  GitHub Actions build/push/deploy; 22-panel Grafana dashboard; broad config surface;
  graceful shutdown (threads → websocket → raid scheduler).

### Main's own admitted gaps

- `guard` and `shell` effect handlers are stubs (no damage redirection; `shell` has no
  gameplay impact); lifesteal heals from total attack, not damage dealt.
- Client-error query methods and the local-simulation service have no bot callers;
  several classes are dead code (commented-out `WebConfig`, `ItemMongoClient`,
  `ItemSyncUtil`, …).
- No Mongo indexes/TTL/migrations, no `@ControllerAdvice` (typed exceptions surface as
  generic 500s), authentication off by default, bank reservations in memory only,
  standalone Mongo makes `@Transactional` decorative.
- Test gaps: websocket message service untested, several sync services untested.

---

## 2. Features available on v2

Coroutine control loops over a typed game client, a pre-rendered world graph, a
report API, and a local battle simulator shared by gates and gear decisions.

### Game API & character actions

- Typed Ktor game client: auth, envelope handling, paged bodies, error-code mapping.
- Core character actions, all time-gated: move, transition, rest, equip/unequip,
  use-item, fight (with `participants`), gather, craft, recycle.
- Per-character timegate: one action at a time, cooldown wait, 250 ms clock-skew
  margin, 499 retry (≤3).
- Action-granular interrupt seam (`InterruptFlag` → `PassInterrupted`); the in-flight
  action always completes.
- Bank / NPC / Grand Exchange / task / give action APIs present at the client layer
  (only a subset is used by autonomy).
- Free documentation reads across the catalog: items, monsters, resources, maps, NPCs,
  events, raids, tasks, achievements, effects, badges, skins, season rewards,
  characters, my-account (rates, bank, characters), GE, leaderboard, accounts, meta.
- Explicitly unwired: account-admin/billing/password, gems shop, game assistant.

### Autonomy & crew management

- Boot routine: token check → world-graph sync → roster → parallel bank-normalize →
  start loops → best-effort world listener; a failed pass retries the whole sequence
  every 10 minutes forever.
- Idempotent roster creation; boot normalization including starter-stick stripping.
- Coroutine loop per character with lifecycle start/stop/relaunch/replace, crash
  isolation and exception logging.
- Job engine: passes back-to-back, 10-minute retry after failure, interrupt costs no
  retry, a live group-up call substitutes the job pass.
- Five starter role jobs (miner, woodworker, alchemist/cook, fighter, crafter).
- Gatherer pass priority: serve a work chunk → hunt when ≥5 levels behind the crew
  crafting benchmark → level the job's default spec.
- Fighter task cycle: accept at nearest master, simulation gate (≥90% over 30
  battles), cancel/redraw non-monster or unwinnable tasks (≤3, last kept), gear,
  fight, rest below 55% HP, complete, bank.
- Crafter progression: crew gear needs first, then cheapest-in-time grind; bank-first
  materials; delegatable shortfalls queued as chunks; task fallback when nothing was
  crafted.
- Work-chunk pool: free chunks reconciled to the current shortfall, claimed by whoever can serve them, locks that
  persist across passes, observable banked and carried progress, 30-minute lazy expiry, release
  with progress.
- Group-up: call state machine (REQUESTED → READY → FIGHTING, 30-minute TTL),
  interrupt flagging, travel, group-fight gear by role (tank vs strikers, runes
  included), leader verification, participants fight.
  Trigger and boss gate are wired in the working tree (the roadmap text is stale).
- Interrupt story v1: action-granular, coordinated through the shared flag.

### Combat & simulation

- Local 1v1 battle engine validated against the docs' worked example (initiative,
  elements, crits, 100-turn cap).
- Parallel batch simulation with progress callback, aggregate report and narrated
  sample battle.
- Potion simulation (boost / restore / antipoison; splash-restore decoded only).
- Critical strikes with statistical tests.
- Win rewards: XP formula, gold range, drop rolls with prospecting.
- 14 monster effects simulated, each with a pinned scenario; 5 more decoded but not
  simulated.
- Team battle simulation: N characters vs a boss, threat targeting, group XP,
  per-character gold/drops (potions not simulated in team fights).
- Live combatant fetch; standalone dev harness; upstream simulation endpoint wired
  but unused.
- HTTP simulation endpoint: local Monte-Carlo for a character vs a monster with
  gear and potion overlays (`POST /simulation/local`).

### Economy

- Bank deposit-all / withdraw / paginated contents read.
- Production cycle: walk to work tile → gather up to the unload threshold
  (80% of the bag) → optional craft → bank everything.
- Bank-first crafting with recipe resolution and per-craft material math.
- Crew material sourcing: gatherers gather and bank; the crafter delegates to
  role-resolved gatherers via chunks; non-roster sources keep a self-gather fallback.
- Market / NPC / GE actions exist at the API layer but no autonomy uses them.

### Progression

- Gear planner: every craftable equipment item in the craft-level window,
  kept as a bank stock — two copies of each plain combat weapon, one of
  everything else (rare task-material recipes capped at one).
- Cheapest-in-time grind planner: every recipe ranked by XP over estimated seconds
  (Season 9 XP formula).
- Material cost estimator: gather cooldown, recursive recipe cost, fight estimate,
  pessimistic unknown.
- Equip-for-task: wisdom gear for non-fighters; the fighter's wisdom-vs-combat choice
  arbitrated by the simulator, the combat set ranked against the monster's resistances;
  group-fight gearing by role — the fighter tanks (resistances scaled by the boss's
  attack, HP, threat, protection rune), the helpers strike (attack kit, offensive rune).
- Crew crafting benchmark driving the gatherers' hunt fallback.
- Task-pass progression available to any role.

### Data & persistence

- Mongo world graph: whole map catalog persisted, pre-rendered walkable grids,
  transition-derived adjacency, all-pairs shortest grid chains.
- World-event store: every decoded notification persisted, 30-day lazy retention.
- Derived active-event view reconciled after every reconnect.
- API error store: full failure context, credential redaction, 90-day retention.
- In-memory work-queue and group-up state (lost on restart by design).

### Interfaces

- Report REST endpoints: `/report/status`, `/queue`, `/characters`, `/bank`,
  `/events`, `/errors` (read-only polling).
- Realtime game websocket listener: explicit subscriptions, unknown types dropped,
  capped exponential-backoff reconnect, report-only (no engine reactions).
- Prometheus metrics across API calls, passes, manual orders, combat and world
  events, plus live gauges; Grafana overview dashboard.
- Front-end lives in the separate `artifacts-front` repo behind a reverse proxy.

### Ops & deployment

- Dockerized app; compose stack (app, Mongo, Prometheus, Grafana); GitHub Actions
  CI/CD; config surface; deployment regression test pinning the Boot-4 Mongo property
  names.

### v2's own admitted unfinished items

- **In progress / deferred:** raids (deferred), world-event reactions and priority
  logic (delayed), team-fight potions, 5 unsimulated monster effects, splash potions,
  loop resume across boots, report streaming (SSE/WS),
  effect-quality gear choice, `gather N × item`, alchemist product,
  Grafana alerting.
- **Fixed:** parallel bank reads during boot could hit 429; the shared
  `RateLimitPacer` + 429 retry (roadmap #13) now paces the whole crew and is
  pinned by `RateLimitRetryTest`.
- **Doc drift:** the roadmap still calls the group-up trigger "remaining" (it is wired),
  the deployment doc calls the report routes "planned" (they exist), and the
  architecture doc calls the world-store boot hook "pending" (the boot routine calls
  it).

---

## 3. Side-by-side comparison

`main` and `v2` status for the same capability. Notes qualify the v2 side.

### Game API & character actions

| Capability | main | v2 | Note |
|---|:---:|:---:|---|
| Typed game API client (auth, envelopes, errors) | ✅ | ✅ | |
| Full gameplay action surface | ✅ | ✅ | v2 uses a subset in autonomy |
| Per-character cooldown timegate | ✅ | ✅ | |
| Reactive rate-limit handling (429, header pacing, global) | ✅ | ✅ | v2: shared pacer, header-driven 429 retry |
| Server-clock alignment | ✅ | ❌ | v2 uses a fixed 250 ms margin |
| Typed error taxonomy + persisted error log | ✅ | ✅ | |
| Server-availability gate at boot | ✅ | ✅ | different shape: blocking loop vs boot retry |

### Crew & autonomy

| Capability | main | v2 | Note |
|---|:---:|:---:|---|
| Five-role roster + character creation | ✅ | ✅ | |
| Autonomous loop per character with isolation | ✅ | ✅ | |
| Crash/restart backoff | ✅ | 🟡 | v2 retries a failed pass after 10 min; no exponential backoff |
| Deep per-role behaviours (potions, artifacts, bank slots, pending claims) | ✅ | 🟡 | v2 has starter jobs |
| Preemption with priorities / human orders | ✅ | ❌ | v2 has the interrupt seam only |
| Event-driven reactions to world events | ✅ | ❌ | v2 stores events, does not react |
| Cross-character material coordination | ✅ | ✅ | v2's chunk queue is the stronger design |
| Multi-character boss fight | ✅ | 🟡 | v2 group-up is wired but one fight, fixed trio, no potions in team sim |
| Raids (schedule + fight) | ✅ | ❌ | deferred on v2 |
| Character activity context for the UI | ✅ | 🟡 | v2 exposes loop status, not step context |
| Boot routine + normalization | ✅ | ✅ | |

### Combat & simulation

| Capability | main | v2 | Note |
|---|:---:|:---:|---|
| Local 1v1 battle simulator | ✅ | ✅ | |
| Monte-Carlo batch + report | ✅ | ✅ | |
| Monster-effect coverage | ✅ | 🟡 | main: 27 handlers (2 stubs); v2: 14 simulated, 5 decoded |
| Potion simulation | ✅ | ✅ | v2: 1v1 only |
| Team/group battle simulation | 🟡 | ✅ | main simulates 1v1; v2 has N-vs-boss |
| Simulation used in fight decisions | ✅ | ✅ | |
| Remote upstream simulation used | ✅ | 🟡 | v2 wired, unused |
| Simulation HTTP endpoint | ✅ | ✅ | main: remote + local; v2: local Monte-Carlo (`/simulation/local`) |
| Boss-fight orchestration (roles, potions, repeats) | ✅ | 🟡 | |
| Auto-loot / train / fight-for-item | ✅ | ❌ | v2 only fights tasks |
| Combat metrics | ✅ | ✅ | |

### Economy

| Capability | main | v2 | Note |
|---|:---:|:---:|---|
| Bank deposit/withdraw/gold/contents | ✅ | ✅ | v2 also destroys/uses bank stacks through manual orders (withdraw → act → re-bank) |
| Bank-slot expansion | ✅ | ✅ | v2: the crafter buys the next expansion at loop start when fewer than 10 slots are free and the bank's gold covers it |
| Bank cache + reservations | ✅ | ❌ | |
| Bank-first crafting | ✅ | ✅ | |
| Autonomous craft progression | ✅ | ✅ | v2 adds the cost-ranked planner |
| Recycle-for-leveling | ✅ | ✅ | v2 recycles the leveling grind, enhanced whenever the bank can pay (gold pocketed before the craft) |
| Grand Exchange autonomy | ✅ | ❌ | v2 has the API only |
| GE order missions + REST | ✅ | ❌ | |
| NPC merchant trading | ✅ | 🟡 | v2 buys craft-only materials and sells unused items at temporary merchants; no one-time purchase registry |
| Merchant missions + REST | ✅ | 🟡 | v2 has listings + a manual buy command (no general mission queue) |
| Teleport-potion travel | ✅ | 🟡 | v2 drinks a carried teleport potion when it strictly beats walking (5 s per map, 3 s per use); every bank visit keeps 2 of each kind topped up from the bank; brewing them is #21 |
| Gather → craft → bank production cycle | ✅ | ✅ | |

### Progression

| Capability | main | v2 | Note |
|---|:---:|:---:|---|
| Task accept / complete / cancel | ✅ | ✅ | |
| Task reward exchange (gacha) | ✅ | ❌ | |
| Persistent gathering pool + REST + cleanup | ✅ | 🟡 | v2 queue is in-memory (lost on restart) |
| Achievement tracking / execution | ✅ | 🟡 | v2 tracks the account list, plans role-weighted objectives at endgame and executes every objective type with its existing services; currency-grinding for NPC purchases is still minimal |
| Unique-artifact stockpiling | ✅ | ❌ | |
| Gear selection and equipping | ✅ | ✅ | v2 arbitrates wisdom vs combat by simulation |
| Craft leveling with rare-material floors | ✅ | ❌ | |

### Data & persistence

| Capability | main | v2 | Note |
|---|:---:|:---:|---|
| Offline referential mirror (items/maps/monsters/effects/resources/raids) | ✅ | 🟡 | v2 mirrors maps only |
| World routing graph | 🟡 | ✅ | v2 pre-renders grids and all-pairs chains |
| API error log | ✅ | ✅ | |
| World-event store | ❌ | ✅ | v2 only |
| Persisted bank/queue state | ✅ | 🟡 | v2 persists the bank cache (#17); the work queue stays in-memory |

### Interfaces

| Capability | main | v2 | Note |
|---|:---:|:---:|---|
| REST read endpoints | ✅ | ✅ | |
| REST command endpoints | ✅ | ❌ | GE, merchant, simulate |
| Simulation HTTP endpoints | ✅ | ❌ | v2 has only the standalone harness |
| Push channel to the front-end | ✅ | ❌ | v2 is polling-only (STOMP on main) |
| Game websocket consumption | ✅ | ✅ | v2 adds persistence |
| Metrics coverage | ✅ | ✅ | |
| Grafana dashboards | ✅ | ✅ | v2 provisions an overview dashboard |
| Optional API-token security | ✅ | ❌ | |

### Ops & engineering

| Capability | main | v2 | Note |
|---|:---:|:---:|---|
| Docker / compose / CI-CD | ✅ | ✅ | |
| Graceful shutdown | ✅ | ✅ | |
| Deployment regression test | ❌ | ✅ | v2 only |
| Real-Mongo integration tests | ✅ | ❌ | main uses Testcontainers; v2 has `contextLoads` only |
| Bug-log discipline | ❌ | ✅ | v2 only |

---

## 4. What v2 could still be missing

Ordered by impact. Everything listed in §4.1–4.3 exists on `main` today and has no
autonomous equivalent on `v2`; §4.4 is v2's own backlog; §4.5 is what v2 already does
better and should not lose.

### 4.1 High impact

1. **Grand Exchange autonomy.** Main buys materials from the GE whenever the unit
   price beats gold-per-second × estimated self-production time (used deep in the
   gather/craft resolver), and runs human buy/sell/cancel order missions. V2 has the
   GE actions at the client layer and nothing calls them. This is the biggest missing
   economy lever.
2. **NPC merchant trading.** Main sells/buys through merchants, tracks one-time
   purchases, resolves fixed merchants for materials, and reacts to merchant spawns.
   V2 exposes the actions only.
3. **Event-driven autonomy.** Main preempts characters on world events (merchant
   spawn, resource apparition, monster spawn) with simulation gates and failure caps.
   V2's listener is report-only; the event store is ready but nothing reacts.
4. **Human command layer.** Main accepts REST-triggered missions with priorities
   (`HUMAN_ORDER` preempts everything). V2 cannot be steered at runtime.
5. **Raids.** Main schedules raid windows and fights them with a reserved party. V2
   explicitly defers raids.
6. **Boss/group combat depth.** Main orchestrates role preparation, potions and
   repeated boss fights. V2's group-up (now triggered) is a single fight with a fixed
   trio and no potions in the team simulation.
7. **Rate-limit resilience.** Main paces from rate-limit headers and retries 429s;
   V2 now does too through one shared `RateLimitPacer` (header-driven wait, bounded
   retries), though it still uses a fixed skew margin where main aligns to the
   server clock.
8. **Persistent work/bank state.** Main's gathering pool and bank cache survive
   restarts; v2 now persists the bank cache too (`bank_state`, roadmap #17) and
   resyncs it from the game on a failed bank call, while its chunk queue and
   reservations remain in-memory.

### 4.2 Medium impact

9. **Teleportation** in movement (main picks the destination that saves the most cells
   and restocks recall potions).
10. **Achievements and unique artifacts** as long-term goals.
11. **Crafting/task depth:** rare-material reserve floors, task reward exchange.
12. **Offline referential mirror** for items, monsters, effects and resources (v2
    mirrors maps only, so every read goes to the live API).
13. **Front-end push channel** (STOMP/WebSocket) instead of polling.
14. **Command and simulation REST endpoints** for operability and debugging.
15. **Bank-slot purchasing.**
16. **Character step/objective context** for the UI.

### 4.3 Low impact / polish

17. Optional API-token security on the endpoints.
18. Real-Mongo integration tests (main uses Testcontainers; v2 has none).
19. Roaming combat behaviours (auto-loot, train, fight-for-item).
20. Server-clock alignment instead of a fixed skew margin.

### 4.4 Already on v2's own backlog

These are v2-internal (not main features), tracked in `docs/roadmap.md` or the code:

- Raids deferred; world-event priority logic delayed; team-fight potions; 5 unsimulated
  monster effects; splash potions.
- Loop resume across boots; report streaming if polling gets heavy; effect-quality
  gear choice; `gather N × item`; alchemist product (roadmap #21); Grafana alerting.

### 4.5 Where v2 already leads (do not regress)

- Structured concurrency per character, crash isolation and a clean lifecycle.
- Action-granular interrupt story instead of coarse mission preemption.
- Work-chunk queue with reconciliation, observable locks and expiry.
- Pre-rendered world graph with exact routing (main plans region transitions heuristically).
- Realtime event store and derived active-event view (main reacts live but stores nothing).
- Read-only report API covering status, queue, characters, bank, events, errors.
- N-vs-boss team simulation and a cost-ranked crafting planner with a material cost model.
- Simulation-arbitrated task gear, API error store with credential redaction, bug-log
  discipline, and the deployment-property regression test.
