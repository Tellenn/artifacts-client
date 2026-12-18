# Data Model: Rate-limit indicator in the header

Everything here is in-memory for the process lifetime (a restart forgets the
snapshot and re-learns it from the next game response). Nothing is persisted to
Mongo: the game remains the source and `GET /report/rate-limit` is a view.

## RateLimitWindowSnapshot

One throttling window as last observed.

| Field | Type | Rule |
|---|---|---|
| `window` | enum `SECOND`, `MINUTE`, `HOUR`, `DAY` | Fixed display order: second, minute, hour, day |
| `limit` | int ≥ 0 | The window's maximum, from `x-ratelimit-limit-*` |
| `remaining` | int ≥ 0 | Clamped to `[0, limit]`; a malformed negative value is treated as 0 |
| `resetAt` | `Instant` | From `x-ratelimit-reset-*` (epoch seconds, epoch millis or ISO-8601) |

## RateLimitSnapshot

The complete set of windows from one observation.

| Field | Type | Rule |
|---|---|---|
| `windows` | map `window → RateLimitWindowSnapshot` | Replaced wholesale; never merged window by window |
| `observedAt` | `Instant` | When the observation was received (server clock) |
| `source` | enum `OBSERVED_HEADERS`, `ACCOUNT_RATES` | Headers from any game response, or the fallback `/my/rates` read |

Validation: a header set with no recognizable window is ignored (the snapshot
stays as it was). The newest observation always replaces the older one.

## RateLimitView (the endpoint payload)

| Field | Type | Rule |
|---|---|---|
| `available` | boolean | `false` when no snapshot has ever been observed |
| `source` | string? | `OBSERVED_HEADERS` / `ACCOUNT_RATES`; null when unavailable |
| `observedAt` | string? (ISO-8601) | Null when unavailable |
| `ageSeconds` | int ≥ 0 | Now − `observedAt`, on the server clock; 0 when unavailable |
| `stale` | boolean | `ageSeconds > refreshInterval` (default 60 s) |
| `windows` | list `RateLimitWindowView` | Empty when unavailable; fixed order |

### RateLimitWindowView

| Field | Type | Rule |
|---|---|---|
| `window` | string | `second` / `minute` / `hour` / `day` |
| `limit` | int | As in the snapshot |
| `remaining` | int | As in the snapshot |
| `resetAt` | string (ISO-8601) | As in the snapshot |
| `resetInSeconds` | int ≥ 0 | `max(0, resetAt − serverNow)`; the countdown the chip renders |

## State transitions

```text
UNKNOWN ──first game response with headers──► LIVE
UNKNOWN ──/my/rates read (≤ 1/min, coalesced)──► LIVE (source ACCOUNT_RATES)
LIVE ──newer complete observation──► LIVE (wholesale replacement)
LIVE ──no observation for > 60 s──► STALE (same value, age labelled)
STALE ──new observation──► LIVE
any ──backend unreachable──► UNAVAILABLE (front-end state, not a payload state)
```

`UNKNOWN` is `available: false`. `STALE` is a flag on an available payload; the
front keeps showing the value with its age. `UNAVAILABLE` exists only on the
front, when the request itself fails.

## Relationships

- The snapshot is fed by the same HTTP responses the `RateLimitPacer` gates on;
  both read the headers through one shared parser.
- The fallback read goes through the pacer like every other game call, so it
  can itself be rate-limited: the snapshot is then kept and labelled with its
  age, never dropped.
- Each front-end chip renders one `RateLimitWindowView`; the chip's countdown
  ticks locally from `resetInSeconds` and clamps at zero.
