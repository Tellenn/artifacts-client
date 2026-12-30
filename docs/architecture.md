# Architecture

## The 3 layers

```
┌────────────────────┐        ┌────────────────────┐        ┌────────────────────┐
│    Game API        │        │ artifacts-client   │        │  Report front-end  │
│  (ArtifactsMMO)    │◄───────│ (this backend)     │───────►│                    │
│                    │  HTTP  │  logic + pilot     │  REST  │                    │
│  https://api.      │◄───────│                    │◄───────│                    │
│  artifactsmmo.com  │  WS    │                    │ (calls)│                    │
└────────────────────┘        └────────────────────┘        └────────────────────┘
```

1. **Game API** — ArtifactsMMO. Every game action is an HTTP call; world events and
   notifications arrive on a websocket. We do not control it, only consume it.
2. **This backend (`artifacts-client`)** — Spring Boot + Kotlin. Both the **brain and the hands**:
   - **Pilot**: it plays the game. On start-up it runs a boot routine, then drives
     up to **5 characters** (move, gather, craft, fight, trade…), coordinating them
     so they can help each other (material requests, group-up for bosses/raids).
   - **Logic**: all decision-making lives here, never in the front-end.
   - **Report server**: exposes REST endpoints for the front-end to read state,
     progress, and results. The front-end never talks to the game API directly.
3. **Report front-end** — consumer of `artifacts-client`'s endpoints: reads the report API
   and submits manual commands (GE, merchant purchases and sales, gather /
   fight / grind orders). Displays what the backend chooses to expose.

## Components (planned)

| Component | Responsibility | Status |
|---|---|---|
| **Start-up routine** | Boot sequence: validate token, sync the item/monster catalogs and world data, ensure the roster, normalize at the bank, launch the character loops | done — see [roadmap.md](roadmap.md) |
| **Game API client** | Typed HTTP client for https://api.artifactsmmo.com, token auth, cooldown/serialization handling, shared rate-limit pacing + 429 retry | done (v1) — see [roadmap.md](roadmap.md) |
| **High-level services** | Intent-level operations on top of the API client ("move to A", "produce and bank"); high-level services orchestrate and never call the game API themselves, low-level services (movement, bank, gathering, craft, tasks, combat, equipment) own the API calls | in progress — movement, routing, production, task cycle, crafter progression, equip-for-task, merchant trading landed — see [roadmap.md](roadmap.md) |
| **World store (Mongo)** | Pre-rendered world graph: every tile persisted with its walkable grid, synced from `/maps` at boot and kept current by websocket event map changes | done — sync, grids, routing, event-driven tile updates |
| **Catalog cache (Mongo)** | Shared snapshot of the item, monster, resource and NPC catalogs, persisted in Mongo and re-synced once at boot: repeated reads never re-fetch the same code from the API | done |
| **Bank state (Mongo)** | Local mirror of the account bank (items + gold): every bank read answers from it, bank actions keep it exact by delta, a failed bank call resyncs it from the game | done (v1) — see [roadmap.md](roadmap.md) |
| **Character snapshots** | One shared last-known state per crew member: character reads serve from it, every action response refreshes it | done |
| **Character engine** | One coroutine-driven control loop per character (5 max), executing its current plan | done — generic `JobEngine` walks a **wired lane ladder** (`PassLane`s in `EngineConfiguration`: manual → raid → event → group-up → endgame → the job), starter jobs for **all five roles**, action-granular interrupt story, world-event reactions and gear-for-task landed — see [roadmap.md](roadmap.md) |
| **Inter-character coordination** | The chunked work pool between character loops (`engine/WorkPool`): needs split into chunks, left free for any capable crew member to claim (lock) and bank — locks and progress observable; the single live boss rendezvous lives on its own `engine/GroupUpBoard` | in progress — material work pool landed, group-up deferred — see [roadmap.md](roadmap.md) |
| **World listener** | Websocket client (`wss://realtime.artifactsmmo.com`) receiving world events / notifications, persisting them to the event store for the report API and feeding the event-priority reaction pass | done (v1) — see [roadmap.md](roadmap.md) |
| **Report API** | REST endpoints (`/report/...`, plus the manual `/commands` and the local `/simulation` endpoints) consumed by the front-end | in progress — v1 polling endpoints landed (status, objectives, work queue with locks, raids, characters, bank, merchant listings, rate-limit indicator) plus the local simulation endpoint — see [roadmap.md](roadmap.md) |
| **Crew identity (`crew/`)** | The crew as a domain concept, on its own below every layer: roster, roles, chunk affinity, group-fight doctrine — depends only on the game's shared vocabulary (`api.model`) | done — landed with the 2026-12-30 rework (audit Phase 1) |
| **Observability** | Metrics for the API client, engine passes, manual orders, combat, world events and live engine gauges, exposed to Prometheus through the actuator for Grafana, plus a Discord webhook alerter on failed game API calls (deduplicated, quiet statuses as bursts) | done — see [roadmap.md](roadmap.md) (§20) and [deployment.md](deployment.md) |

## Concurrency model (direction)

- **Coroutines** for each character's control loop: long-lived, sequential per
  character (the game is effectively turn-based per character, gated by cooldowns),
  structured under a single supervisor scope so a crash takes down and restarts
  the affected character only.
- **Threads** where the runtime wants them (blocking HTTP client dispatcher,
  Ktor CIO engine's event loop for the websocket, Mongo driver) —
  coroutines sit on top.
- Inter-character messaging via Kotlin `Channel`s / `Flow`s rather than shared
  mutable state; the bus is the only cross-character coordination point.

To be detailed when each feature gets planned.
