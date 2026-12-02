# Feature roadmap

One stub per planned feature. We detail them **one at a time**; a feature moves
`planned → detailed → in progress → done` and its objects get filled in
[objects.md](objects.md) as part of detailing it.

## 1. Start-up routine

**Status:** in progress — roster seeded

Runs on application boot. Sketch: validate token → sync reference/world data →
ensure the roster exists → launch one control loop per character.

Landed pieces: the roster constants and roles (`pilot/CharacterRoster`,
`pilot/CharacterRole` — Kepo/woodworker, Renoir/crafter, Cloud/fighter,
Aerith/alchemist-cook, Gustave/miner, with their skins) and
`CharacterInitializer.ensureRoster()` which creates missing characters via
`POST /characters/create`. The boot routine itself (calling it at start-up,
token validation, retry policy) is still to build.

Open questions: What gets synced eagerly vs lazily? What happens when the game API
is unreachable (retry/backoff policy)? Does the pilot resume previous plans or
start fresh each boot?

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

**Status:** in progress — lifecycle landed

`CharacterManager` (`engine/`) owns per-character loop lifecycle:
- `start(name, loop)` registers the loop and launches it; re-starting replaces a
  running loop. `stop(name)` cancels it; `relaunch(name)` deterministically waits
  for the old loop then reruns the registered body (works after crash too).
- The per-character "thread" is a coroutine `Job` under a `SupervisorJob` scope:
  one character crashing or being stopped never affects the others; crashes are
  logged via a `CoroutineExceptionHandler`, not propagated.
- Registered loops + running jobs are held in `ConcurrentHashMap`s keyed by name.

Open questions: what is a "plan" (scripted goals? simple state machine? task
queue)? How are plans started/stopped/replaced — i.e., what does the loop body
look like once the pilot decides actions?

Landed since: job files stubbed (`pilot/jobs/`, one per role) and the shared
start-of-job routine `JobInitializer` — per character: fetch data, walk to the
nearest bank (paginated `/maps?content_type=bank`, same-layer preferred,
cross-layer by map id), deposit whole inventory then all gold, refresh data;
`initializeAll()` runs the crew in parallel.

## 4. Inter-character messaging

**Status:** planned (stub)

A message bus between the 5 loops. First two known use cases:

- **Material requests** — "character A needs N × item X" → a gatherer picks it up
  and hands it over (see Give mechanics).
- **Group-up logic** — call characters to a meeting tile to fight a boss together
  or join a raid.

Open questions: message contract, request/ack semantics, deadline handling
(the requester may have moved on).

## 5. World listener (websocket)

**Status:** planned (stub)

Connects to the game websocket, receives **world events and notifications**
(e.g. an event spawning a special monster), and feeds them into the engine /
report store.

Open questions: exact message schema (pin from upstream when detailing),
reconnect policy, and who consumes events (engine reactions vs report-only).

## 6. Report API (front-end endpoints)

**Status:** planned (stub)

REST endpoints consumed by the report front-end: character status, inventory,
progress, activity history, event feed.

Open questions: endpoint shape, polling vs SSE/websocket for the report
front-end, auth needs.
