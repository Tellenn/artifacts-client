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
3. **Report front-end** — read-only consumer of `artifa`'s endpoints. Displays what
   the backend chooses to expose.

## Components (planned)

| Component | Responsibility | Status |
|---|---|---|
| **Start-up routine** | Boot sequence: validate token, sync reference data, discover characters, launch their control loops | planned — see [roadmap.md](roadmap.md) |
| **Game API client** | Typed HTTP client for https://api.artifactsmmo.com, token auth, cooldown/serialization handling | planned |
| **Character engine** | One coroutine-driven control loop per character (5 max), executing its current plan | in progress — lifecycle manager landed (`CharacterManager`), loop body to design |
| **Inter-character bus** | Messaging between character loops: "need X materials", "group up at Y for boss Z" | planned |
| **World listener** | Websocket client receiving world events / notifications, feeding them to the engine | planned |
| **Report API** | REST endpoints (`/report/...`?) consumed by the front-end | planned |

## Concurrency model (direction)

- **Coroutines** for each character's control loop: long-lived, sequential per
  character (the game is effectively turn-based per character, gated by cooldowns),
  structured under a single supervisor scope so a crash takes down and restarts
  the affected character only.
- **Threads** where the runtime wants them (blocking HTTP client dispatcher,
  Netty/event-loop for the websocket, Mongo driver) — coroutines sit on top.
- Inter-character messaging via Kotlin `Channel`s / `Flow`s rather than shared
  mutable state; the bus is the only cross-character coordination point.

To be detailed when each feature gets planned.
