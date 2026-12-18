# Contract: `GET /report/rate-limit`

The front-end header's only data source. Unauthenticated like every report
endpoint, behind the deployment's reverse proxy. The front never calls the game
API.

## Request

```http
GET /report/rate-limit
```

No parameters, no body.

## Response

Always `200 OK`, `Content-Type: application/json`, `Cache-Control: no-store`.
An upstream problem is never a `5xx`: the endpoint answers with the last known
value, or with the unavailable shape.

```json
{
  "available": true,
  "source": "OBSERVED_HEADERS",
  "observedAt": "2026-12-18T09:41:12Z",
  "ageSeconds": 17,
  "stale": false,
  "windows": [
    { "window": "second", "limit": 10, "remaining": 9, "resetAt": "2026-12-18T09:41:13Z", "resetInSeconds": 1 },
    { "window": "minute", "limit": 100, "remaining": 73, "resetAt": "2026-12-18T09:42:00Z", "resetInSeconds": 48 },
    { "window": "hour",  "limit": 2000, "remaining": 1840, "resetAt": "2026-12-18T10:00:00Z", "resetInSeconds": 1048 }
  ]
}
```

Never observed (a fresh backend with no game traffic):

```json
{
  "available": false,
  "source": null,
  "observedAt": null,
  "ageSeconds": 0,
  "stale": false,
  "windows": []
}
```

An exhausted window (the chip must stay distinguishable by text or icon,
not color alone, and its countdown still runs to the reset):

```json
{ "window": "minute", "limit": 100, "remaining": 0, "resetAt": "2026-12-18T09:42:00Z", "resetInSeconds": 48 }
```

### Field semantics

- `available`: a snapshot has been observed at least once.
- `source`: `OBSERVED_HEADERS` (any game response) or `ACCOUNT_RATES` (the
  coalesced `/my/rates` fallback, account scope only).
- `observedAt` / `ageSeconds`: when and how old the snapshot is, on the server
  clock.
- `stale`: `ageSeconds > 60` by default (`artifacts-client.report.rate-limit
  .refresh-interval`). The value is still real; it is just old.
- `windows[]`: fixed order second, minute, hour (day appears if the server ever
  sends it). `remaining` is clamped to `[0, limit]`.
- `resetInSeconds`: `max(0, resetAt − serverNow)`; the countdown source. It is
  a duration on purpose: client clock skew must not matter.

## Client obligations (the front-end half, `artifacts-front` repo)

1. Poll at most once per minute (FR-002): a 60 s timer, no retry loop on
   failure, no tighter polling.
2. Render three chips always visible (second / minute / hour), each with
   `remaining`, `limit` and the countdown; no hover or click needed (FR-006).
3. Tick countdowns locally from `resetInSeconds`, clamped at zero, and
   re-sync them on every poll (FR-009).
4. Distinguish a zero-remaining chip by more than color alone (text or icon).
5. States: `available: false` → explicit unknown; `stale: true` → keep the value
   and show its age; request failure → unavailable; in every case the rest of
   the page keeps working (FR-007, FR-008, FR-010).
6. Pause the timer while the tab is hidden and do one fetch on return
   (FR-012); never queue catch-up requests.
7. Never call the game API directly (FR-011).

## Backend guarantees

- Serving the endpoint never performs more than one `/my/rates` read per
  minute, and none at all once a snapshot exists (FR-003, FR-004, SC-002).
- The fallback read shares the process-wide rate-limit pacer like every game
  call.
- The snapshot is replaced wholesale with every complete observation; windows
  are never merged across observations.
