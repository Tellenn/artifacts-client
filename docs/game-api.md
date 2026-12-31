# ArtifactsMMO — API & docs reference

Upstream truth. Anything here is only an index; when behaviour matters, link or
quote the upstream page rather than paraphrasing it loosely.

## Official documentation

- Docs root: https://docs.artifactsmmo.com/
- API reference (Swagger): https://api.artifactsmmo.com/docs/
- Concepts index: https://docs.artifactsmmo.com/concepts/

| Concept | Link |
|---|---|
| Actions & Cooldowns (CooldownSchema, action logs) | https://docs.artifactsmmo.com/concepts/actions/ |
| Combat & Stats (damage formulas, monster types, effects) | https://docs.artifactsmmo.com/concepts/stats_and_fights/ |
| Equipment (item types, slots, runes, utilities) | https://docs.artifactsmmo.com/concepts/equipment/ |
| Events (world events, spawn mechanics) | https://docs.artifactsmmo.com/concepts/events/ |
| Give Items & Gold (same-map transfers) | https://docs.artifactsmmo.com/concepts/give/ |
| Grand Exchange | https://docs.artifactsmmo.com/concepts/grand_exchange/ |
| Inventory & Bank | https://docs.artifactsmmo.com/concepts/inventory_and_bank/ |
| Maps & Movement (layers, content types, access) | https://docs.artifactsmmo.com/concepts/maps_and_movement/ |
| NPCs & Trading | https://docs.artifactsmmo.com/concepts/npcs/ |
| Pending Items | https://docs.artifactsmmo.com/concepts/pending_items/ |
| Raids (cooperative fights, shared HP) | https://docs.artifactsmmo.com/concepts/raids/ |
| Resting & Using Items | https://docs.artifactsmmo.com/concepts/resting_and_using_items/ |
| Seasons (wipes, leaderboards) | https://docs.artifactsmmo.com/concepts/seasons/ |
| Skills (gathering/crafting, XP table) | https://docs.artifactsmmo.com/concepts/skills/ |
| Tasks | https://docs.artifactsmmo.com/concepts/tasks/ |
| Achievements | https://docs.artifactsmmo.com/concepts/achievements/ |
| Gems Shop | https://docs.artifactsmmo.com/concepts/gems-shop/ |
| Recycling | https://docs.artifactsmmo.com/concepts/recycling/ |

## API conventions (verified against the OpenAPI spec v9.0.0, 2026-12)

- Base URL: `https://api.artifactsmmo.com` — spec at `/openapi.json` (OpenAPI 3.1).
- Auth: `Authorization: Bearer <token>` on every call.
- **Single-object responses** are wrapped: `{ "data": <object> }` (+ optional `"error"`).
- **Error responses** (any non-2xx): `{ "error": { "code": <int>, "message": <string>, "data": {…} } }`
  — mapped to `GameApiException(statusCode, GameError)` by the client.
- **Paged responses** are NOT envelope-wrapped: the body is the page object itself,
  `{ "data": [...], "total", "page", "size", "pages" }` — the client decodes those directly
  (`getDirect`) instead of unwrapping.
- **Every action's data payload embeds the cooldown** (`total_seconds`, `remaining_seconds`,
  `started_at`, `expiration`, `reason`) — the per-character timegate consumes it.
- **Moves resolve against the live layer** (verified against the live spec,
  2026-12-30): `POST /my/{name}/action/move` takes `DestinationSchema {x, y, map_id?}`.
  With `map_id` the destination map is pinned; without it the game resolves the
  coordinates against the character's **current** layer — a client whose snapshot
  layer is stale silently targets a different tile (possibly a blocked one: 596).
  Our client always sends `map_id`.
- **Refusals are the game's position oracle** (verified against the live spec,
  2026-12-31): `490` "The character is already at the destination." on a move,
  `595`/`596` on a planned route, and `598` "Monster not found on this map." on
  `POST /my/{name}/action/fight` (which carries no monster code — the game
  fights whatever lives on the character's real map) all mean the client's
  snapshot drifted from the live character (manual play, another lane). The
  client answers each with one live re-read (`characters/{name}`, which also
  repairs the shared snapshot store) and re-plans from the truth; a refusal
  confirmed by that re-read fails loudly instead. Pass reads additionally
  refuse to trust a snapshot older than ten minutes without a re-fetch (see
  `CharacterSnapshots.get`).
- Our current rate limits are visible via `GET /my/rates`.
- **Rate limits** are per IP, in shared buckets (`account`, `data`, `action`,
  `simulation`; `assistant` daily for members). A `429 Too Many Requests` means
  one bucket is exceeded. Every response carries
  `X-RateLimit-{Limit,Remaining,Reset}-{second,minute,hour}` (epoch-second
  resets, verified live 2026-12) so a client can pace instead of retrying
  blindly; `Retry-After` is not sent today. The same headers feed the report
  API's allowance indicator (roadmap #27, `GET /report/rate-limit`): the newest
  snapshot is kept in memory, so showing it costs no call; `GET /my/rates` is
  only read when nothing was ever observed.

## Websocket (realtime) — verified 2026-12

- **Members-only** feature: https://docs.artifactsmmo.com/members/websockets/
  (the artifacts-client account is subscribed). Beta/sandbox servers have their own
  realtime hosts.
- Server: `wss://realtime.artifactsmmo.com`.
- Auth = the **first message after connect**:
  `{"token": <token>, "subscriptions": [<codes>]}`; omitting `subscriptions`
  receives every notification.
- Every server message is `{ "type": <code>, "data": <schema> }` — `data`
  reuses the HTTP API schema where one exists (`ActiveEventSchema` for the
  event codes, `LogSchema` for `account_log`, `GEOrderSchema` for GE codes).
- Codes we subscribe to (v1): `event_spawn`, `event_removed`, `announcement`,
  `version`, `account_log`. Full catalog on the upstream page (raids,
  grandexchange, pending items, achievements, season rewards,
  online_characters, test).
- Free fallback without membership: poll `GET /events/active`.

## Client implementation (this repo)

- HTTP stack: **Ktor client (CIO)** + **kotlinx-serialization** — coroutine-native, fits the
  per-character loop model. Pinned in `pom.xml` (`ktor.version` etc.). Maven note: Ktor
  artifacts need the `-jvm` suffix (the plain ones are empty KMP umbrellas).
- Layers under `com.tellenn.artifacts.api`:
  - `GameApiHttp` — common base: transport, auth, envelope/error unwrapping, `getDirect` for paged bodies.
  - `RateLimitPacer` + `GameApiHttp` rate-limit gate (roadmap #13): one shared
    pacer per client; exhausted-window headers and 429s park every caller until
    reset, a 429 is recorded once in the API error log, then the call retries
    (`artifacts-client.game-api.rate-limit-retries|max-wait`).
  - `ActionApiBase` → `actions/` — every call goes through the per-character
    `CharacterTimegate` (one action at a time per character, waits out the cooldown,
    pads `cooldown-safety-margin` for clock skew).
  - `DocumentationApiBase` → `documentation/` — free reads: `fetch`, `fetchPage`, `submit`.
  - Facade: `GameApi.actions.*` (characters, bank, npc, grandExchange, tasks, give) and
    `GameApi.docs.*` (items, monsters, resources, maps, npcs, events, raids, tasks,
    achievements, effects, badges, skins, seasonRewards, characters, account,
    grandExchange, leaderboard, accounts, meta).
- Config: `artifacts-client.game-api.base-url|token|cooldown-safety-margin|rate-limit-retries|rate-limit-max-wait`
  in `application.yaml` (token from `ARTIFACTS_API_TOKEN`).

### Deliberately not wired

Account-admin and billing endpoints: `POST /accounts/create|forgot_password|reset_password`,
`POST /my/change_password|change_email`, subscription endpoints, purchase/gems history,
`POST /my/buy_gems`, all `/gems_shop/*`, `/game_assistant/ask`. Revisit only if the pilot
ever needs them.

> Verified facts get promoted here with the exact upstream link once the
> game-api client feature is planned.

## Known constraints that shape our design

- **5 characters per account** — the engine is built around exactly this.
- Bosses are multi-character (up to 3 per fight), raids share a boss HP pool —
  hence the group-up / call-to-arms messaging between character loops.
- Seasons (~4 months) wipe progress — no state should assume permanence.
