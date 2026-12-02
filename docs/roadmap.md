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
Interpretation choices for under-specified upstream details (burn decay
linear, void-drain % of current HP, frenzy until end of the bearer's next
turn, corrupted per element strike) are documented on each effect type.
Not simulated: multi-character fight mechanics (threat targeting, group XP).
Splash-restore/antipoison potions are decoded but not simulated (1v1, no
poison yet).

Open questions: none blocking the fetch step; effect keywords are a follow-up.
