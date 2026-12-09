# Architecture

## The 3 layers

```
┌────────────────────┐        ┌────────────────────┐        ┌────────────────────┐
│    Game API        │        │   artifa (this     │        │  Report front-end  │
│  (ArtifactsMMO)    │◄───────│    backend)        │───────►│                    │
│                    │  HTTP  │  logic + pilot     │  REST  │                    │
│  https://api.      │◄───────│                    │◄───────│                    │
│  artifactsmmo.com  │  WS    │                    │ (calls)│                    │
└────────────────────┘        └────────────────────┘        └────────────────────┘
```

1. **Game API** — ArtifactsMMO. Every game action is an HTTP call; world events and
   notifications arrive on a websocket. We do not control it, only consume it.
2. **This backend (`artifa`)** — Spring Boot + Kotlin. Both the **brain and the hands**:
   - **Pilot**: it plays the game. On start-up it runs a boot routine, then drives
     up to **5 characters** (move, gather, craft, fight, trade…), coordinating them
     so they can help each other (material requests, group-up for bosses/raids).
   - **Logic**: all decision-making lives here, never in the front-end.
   - **Report server**: exposes REST endpoints for the front-end to read state,
     progress, and results. The front-end never talks to the game API directly.
3. **Report front-end** — consumer of `artifa`'s endpoints: reads the report API
   and submits manual commands (GE, merchant purchases and sales, gather /
   fight / grind orders). Displays what the backend chooses to expose.

## Components (planned)

| Component | Responsibility | Status |
|---|---|---|
| **Start-up routine** | Boot sequence: validate token, sync world data, ensure the roster, normalize at the bank, launch the character loops | done — see [roadmap.md](roadmap.md) |
| **Game API client** | Typed HTTP client for https://api.artifactsmmo.com, token auth, cooldown/serialization handling, shared rate-limit pacing + 429 retry | done (v1) — see [roadmap.md](roadmap.md) |
| **High-level services** | Intent-level operations on top of the API client ("move to A", "produce and bank"); high-level services orchestrate and never call the game API themselves, low-level services (movement, bank, gathering, craft, tasks, combat, equipment) own the API calls | in progress — movement, routing, production, task cycle, crafter progression, equip-for-task, merchant trading landed — see [roadmap.md](roadmap.md) |
| **World store (Mongo)** | Pre-rendered world graph: every tile persisted with its walkable grid, synced once from `/maps` | in progress — sync, grids, routing done; boot-time sync hook pending |
| **Bank state (Mongo)** | Local mirror of the account bank (items + gold): every bank read answers from it, bank actions keep it exact by delta, a failed bank call resyncs it from the game | done (v1) — see [roadmap.md](roadmap.md) |
| **Character engine** | One coroutine-driven control loop per character (5 max), executing its current plan | done — `JobEngine` + starter jobs for **all five roles**, action-granular interrupt story, world-event reactions and gear-for-task landed — see [roadmap.md](roadmap.md) |
| **Inter-character bus** | The chunked work queue between character loops: needs split into ≤80-unit chunks, claimed (locked) and banked by gatherers — locks and progress observable | in progress — material work queue landed, group-up deferred — see [roadmap.md](roadmap.md) |
| **World listener** | Websocket client (`wss://realtime.artifactsmmo.com`) receiving world events / notifications, persisting them to the event store for the report API and feeding the event-priority reaction pass | done (v1) — see [roadmap.md](roadmap.md) |
| **Report API** | REST endpoints (`/report/...`, plus the manual `/commands` and the local `/simulation` endpoints) consumed by the front-end | in progress — v1 polling endpoints landed (status, work queue with locks, raids, characters, bank, merchant listings) plus the local simulation endpoint — see [roadmap.md](roadmap.md) |
| **Observability** | Metrics for the API client, engine passes, manual orders, combat, world events and live engine gauges, exposed to Prometheus through the actuator for Grafana | done — see [roadmap.md](roadmap.md) (§20) |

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
