# Research: Rate-limit indicator in the header

Phase 0 decisions. Each item states the choice, why, and what was rejected.

## 1. Where the allowance numbers come from

- **Decision**: A `RateLimitTracker` is fed by every game HTTP response in
  `GameApiHttp` (the same `X-RateLimit-*` headers the pacer already reads), and
  by the `/my/rates` read as a fallback.
- **Rationale**: Normal crew activity keeps the snapshot current for free, so
  watching the header costs nothing. The upstream read stays the only way to
  answer before any traffic has happened.
- **Alternatives considered**:
  - poll `/my/rates` on a timer: spends allowance even with no viewer and no
    change, exactly what the request wants to avoid;
  - read the persisted `api_errors` log: only contains failures, and no
    per-window remaining values on success.

## 2. One header parser, shared

- **Decision**: Move the header parsing (`x-ratelimit-{limit,remaining,reset}-
  {second,minute,hour,day}`, epoch seconds / millis / ISO-8601 resets) out of
  `RateLimitPacer` into `RateLimitHeaders`; the pacer keeps only its waiting
  logic and calls the parser.
- **Rationale**: The tracker and the pacer must never disagree about what a
  header means; duplicating the parsing would let them drift. The pacer's
  public behaviour is unchanged, so `RateLimitPacerTest` stays green as the
  proof.
- **Alternatives considered**: a second private parser inside the tracker
  (rejected: two sources of truth for the same wire format).

## 3. Whole snapshots, never per-window merges

- **Decision**: One complete header set replaces the snapshot wholesale. The
  snapshot stores the windows present (second, minute, hour, day when sent),
  each with limit, remaining and reset instant.
- **Rationale**: Windows reset independently; merging a fresh second window
  with an old hour window would display a combination that never existed
  upstream and make staleness meaningless.
- **Alternatives considered**: per-window last-write merge (rejected above).

## 4. The fallback read: never-observed only, coalesced, bounded

- **Decision**: The `/my/rates` read runs only while the tracker is empty
  (nothing ever observed). It is guarded by a mutex and a last-attempt
  timestamp: at most one read per `refresh-interval` (60 s), however many
  viewers ask. A failed or rate-limited read is not retried before the next
  interval; the last value (or the unknown state) is served with its age.
- **Rationale**: Matches SC-002 ("at most ten shared upstream reads" over ten
  minutes) and the edge case "shown as stale rather than re-read in a loop".
  Once a real observation exists, an idle crew is honestly reported as stale
  instead of spending allowance to look fresh.
- **Alternatives considered**:
  - refresh whenever stale: spends allowance while the crew is idle and
    contradicts the user's "we don't want it to loop";
  - a scheduled background timer: spends allowance with nobody watching.

## 5. Which upstream scope the fallback shows

- **Decision**: `/my/rates` answers several scopes (`account`, `data`,
  `action`, `simulation`, `assistant`); the header chips show the `account`
  scope, the budget every call consumes and the one the header-driven pacer
  gates on.
- **Rationale**: One meaningful set of three windows keeps the chips honest
  and comparable with the observed headers.
- **Alternatives considered**: showing every scope (rejected: several times
  the numbers for no decision the operator makes differently).

## 6. Countdowns are computed on the server's clock

- **Decision**: The view sends each window's `resetAt` (ISO-8601) **and**
  `resetInSeconds`, computed against the shared `ServerClock` and clamped at
  zero. The front renders the countdown from `resetInSeconds` and decrements it
  locally between polls.
- **Rationale**: Browser and server clocks disagree; the reset instants are on
  the game server's timeline. Sending a duration makes the chip correct
  regardless of client skew (US2 scenario 4).
- **Alternatives considered**: absolute timestamps only (rejected: a skewed
  browser shows a wrong or negative countdown).

## 7. Staleness and the honest states

- **Decision**: `stale = ageSeconds > refresh-interval` (60 s by default). The
  view always carries `observedAt` and `ageSeconds`. Four display states on
  the front: **live** (fresh snapshot), **stale** (old snapshot, value kept),
  **unknown** (never observed), **unavailable** (backend unreachable). The
  backend answers `200` with `available: false` for unknown; it never turns an
  upstream problem into a `5xx`.
- **Rationale**: An indicator that silently lies is worse than none (US3);
  the front can always distinguish the four states from the payload.

## 8. Endpoint shape and caching

- **Decision**: `GET /report/rate-limit`, `200` always, `Cache-Control:
  no-store`. JSON: `available`, `source`, `observedAt`, `ageSeconds`, `stale`,
  `windows[]` with `window`, `limit`, `remaining`, `resetAt`, `resetInSeconds`.
- **Rationale**: One minute is the poll cadence and the data can change every
  second; an HTTP-cached copy would make the age label lie. The payload is a
  few hundred bytes, so no-store costs nothing.
- **Alternatives considered**: `max-age=30` (rejected: multiple tabs would
  share a copy up to twice as old as its label claims).

## 9. Wiring the shared tracker

- **Decision**: `RateLimitTracker` is a Spring bean in `GameApiConfiguration`
  (like `InterruptFlag`), threaded through `GameApi` into `GameApiHttp` with a
  default parameter so existing tests construct it unchanged, and injected into
  `RateLimitReportService`.
- **Rationale**: One process-wide instance mirrors the one process-wide pacer;
  defaults keep every current call site compiling.
- **Alternatives** considered: a tracker owned by the pacer (rejected: the
  pacer is not a bean, and the report layer should not reach through HTTP
  plumbing to read a number).

## 10. The front-end half is a separate repository

- **Decision**: This plan delivers the backend and the contract. The header
  chips, the one-minute poll, the countdown tick and the hidden-tab handling
  are specified in [contracts/rate-limit-endpoint.md](./contracts/rate-limit-endpoint.md)
  and implemented in the `artifacts-front` repo (the same split roadmap #18
  used for the SSE channel).
- **Rationale**: This repository has no front-end code; the spec's UI stories
  are still fully testable against the contract and the endpoint.
- **Alternatives considered**: putting the front-end work in this repo
  (rejected: no front-end project exists here).
