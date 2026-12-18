# Quickstart: Rate-limit indicator in the header

Runnable validation for the feature. Payload shapes live in
[contracts/rate-limit-endpoint.md](./contracts/rate-limit-endpoint.md) and the
entities in [data-model.md](./data-model.md).

## Prerequisites

- JDK 25 (the Maven wrapper downloads Maven itself).
- For the live scenarios: MongoDB on `localhost:27017` and a real
  `ARTIFACTS_API_TOKEN` exported (never commit or print it). The app runs with
  `artifacts-client.boot.run-on-startup: true`.
- The header UI scenarios additionally need the `artifacts-front` repo checked
  out and pointed at this backend.

## 1. The deterministic gate

```bash
./mvnw test
```

Expected: the full suite green, including the new `RateLimitHeadersTest`,
`RateLimitTrackerTest` and `RateLimitReportServiceTest`, and the untouched
`RateLimitPacerTest` (proof the pacer's behaviour did not change). The tests use
a fixed clock and a scripted HTTP engine: no real sleep, no token, no Mongo.

## 2. The endpoint answers from observed traffic

```bash
./mvnw spring-boot:run   # with Mongo and a token
curl -s localhost:8080/report/rate-limit | jq
```

Expected: `available: true`, `source: "OBSERVED_HEADERS"`, three windows
(second / minute / hour) with `limit`, `remaining`, `resetAt` and a
non-negative `resetInSeconds`, and an `ageSeconds` that stays small while the
crew is playing.

## 3. Watching it costs nothing

Take the API-call counter before and after hammering the endpoint for a minute
while the crew is active:

```bash
curl -s localhost:8080/actuator/prometheus | grep artifacts_client_api_calls
for i in $(seq 1 60); do curl -s localhost:8080/report/rate-limit > /dev/null; sleep 1; done
curl -s localhost:8080/actuator/prometheus | grep artifacts_client_api_calls
```

Expected: no increase beyond the crew's own calls; `GET /report/rate-limit`
never appears as a game call (SC-002).

## 4. The fallback is coalesced

On a freshly started backend with no game traffic yet (boot step done, crew
idle), call the endpoint many times within one minute:

```bash
for i in $(seq 1 100); do curl -s localhost:8080/report/rate-limit > /dev/null; done
```

Expected: at most one `/my/rates` call in the API log for that minute
(SC-003). A second burst within the same minute adds none.

## 5. Stale, never a loop

Let the crew sit idle for more than one minute without any game call, then:

```bash
curl -s localhost:8080/report/rate-limit | jq '{stale, ageSeconds, windows}'
```

Expected: `stale: true`, `ageSeconds > 60`, the last known windows unchanged,
and still no `/my/rates` call in the log (FR-008 and the edge case: stale is
displayed, not re-read).

## 6. Unknown state

Start the backend with no token and no traffic, then call the endpoint.

Expected: `200` with `available: false`, null `observedAt`/`source`, empty
`windows` (FR-007). Nothing is fabricated.

## 7. Header UI (artifacts-front)

With the front pointed at this backend:

- three chips are visible in the header on every page (second / minute / hour),
  each showing remaining, limit and a countdown;
- the countdown decreases every second, clamps at zero, and re-syncs on each
  minute poll;
- a zero-remaining chip is distinguishable by text/icon, not color alone;
- killing the backend turns the chips into the unavailable state while the rest
  of the page keeps working;
- backgrounding the tab for several minutes and returning triggers exactly one
  request (check the browser network panel), never a burst;
- the browser's network panel shows only `/report/rate-limit` calls, never the
  game API.

## 8. Docs land in the same change

The roadmap chapter and `docs/game-api.md`'s rate-limit note describe the
indicator (Constitution III). A change that adds behaviour without the docs is
not done.
