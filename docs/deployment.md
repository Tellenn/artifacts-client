# Deployment

How the v2 stack ships and how the website reaches every piece of it.
Everything here is driven by `docker-compose.yml` at the repo root; CI
(`.github/workflows/docker-publish.yml`) runs `./mvnw test` on every push to
`main` first, then builds the image, pushes it to Docker Hub and runs
`docker compose up -d` on the self-hosted runner. A red test suite never
reaches the server.

## Stack

| Service | Image | Reachable at (inside `tellenn-network`) |
|---|---|---|
| app (artifacts-client) | `tellenn/tellenn-artifacts-client:latest` | `app:8080` |
| mongo | `mongo` | `mongo:27017` (data in the `mongo-data` volume) |
| prometheus | `prom/prometheus` | `prometheus:9090` |
| grafana | `grafana/grafana` | `grafana:3000` |

## Reaching it all from the website

The report UI lives in the **artifacts-front** repo and is deployed by its own
compose file / workflow; it joins the externally-named `tellenn-network`
created here. Its reverse proxy should route, for example:

| Public URL | Internal target |
|---|---|
| `https://<your-domain>/` | the front's own UI |
| `https://<your-domain>/api/...` | `app:8080` (report API) |
| `https://grafana.<your-domain>` | `grafana:3000` |
| `https://prometheus.<your-domain>` | `prometheus:9090` |

So everything is served through one site and no extra public ports are needed
for the browser experience — the compose still publishes the v1 host ports
(`8880`, `27017`, `9090`, `3000`) for direct access, **but beware**:

- `mongo:27017` is published **without authentication** — firewall it or drop
  the mapping if the data matters.
- Grafana's admin password defaults to `admin`; set `GRAFANA_ADMIN_PASSWORD`.

## Environment variables (host, via `.env` or shell)

| Variable | Used by | Notes |
|---|---|---|
| `ARTIFACTS_API_TOKEN` | app | game API token (`artifacts-client.game-api.token`) |
| `GRAFANA_ADMIN_PASSWORD` | grafana | defaults to `admin` |

v1's `ARTIFACTS_API_KEY` / `ARTIFACTS_API_URL` are gone: v2 reads the token
from `ARTIFACTS_API_TOKEN`, and the game API base URL is baked into
`application.yaml` (`artifacts-client.game-api.base-url`, overridable via
`ARTIFACTS_CLIENT_GAME_API_BASE_URL` if ever needed).

## Metrics pipeline

- The app exposes `/actuator/prometheus` (actuator + micrometer registry,
  `management.endpoints.web.exposure.include: health,prometheus` in
  `application.yaml`). Prometheus scrapes it every 15s as job `artifacts-client`
  (`monitoring/prometheus.yml`).
- Application metrics (roadmap #20), all under the `artifacts_client_` prefix:
  `artifacts_client_api_calls_seconds_*` (outgoing game API latency/rate by method and
  outcome), `artifacts_client_api_errors_total` (failed calls by method and status,
  `network` when no response arrived — the metric twin of the Mongo API error
  log, `GET /report/errors`), `artifacts_client_pass_duration_seconds_*` (engine passes
  by character, kind and outcome), `artifacts_client_manual_order_duration_seconds_*`
  (manual orders by kind and outcome), `artifacts_client_combat_fights_total` (win/loss
  by mode), `artifacts_client_world_events_total` and `artifacts_client_world_reconnects_total`,
  plus the gauges `artifacts_client_loops_running`, `artifacts_client_loop_running`,
  `artifacts_client_manual_queue_depth`, `artifacts_client_world_events_active`,
  `artifacts_client_world_listener_running` and `artifacts_client_workqueue_chunks`.
- Grafana auto-loads the Prometheus datasource and the overview dashboard
  `monitoring/grafana/dashboards/artifacts-client-overview.json` (up, CPU, heap, HTTP
  rate, GC, Mongo command rate, game API rate/latency/errors, passes, loops,
  combat, world events, manual orders, the work queue and rate limiting) — refine it in the
  UI; provisioning reloads the file every 30s but UI edits are allowed
  (`allowUiUpdates`).

## Operations

```bash
docker compose up -d          # start the whole stack
docker compose pull && docker compose up -d   # after a new image is pushed
docker compose logs -f app
```

The app waits for a healthy Mongo (`mongosh ping` healthcheck,
`depends_on: service_healthy`) and gets `-Xmx2g -Xms1g` via `JAVA_OPTS` —
honoured by the Dockerfile entrypoint (`exec java $JAVA_OPTS -jar app.jar`),
which v1 silently ignored.

Every service (app, mongo, prometheus, grafana) runs with
`restart: always`, so the stack comes back on its own after a crash, an OOM
kill or a host reboot.

## Deliberately not done

- **Single instance.** The engine keeps its work queue, manual orders and
  restock hysteresis in memory and owns one bank cache: one app process is the
  design, not a scaling limit to fix. A restart loses only loop intent (the
  game server is the persistence layer, roadmap #1).
- **No app-level auth.** The report and command APIs trust the deployment's
  reverse proxy (see above).
- **Alerting** is tracked in [Todo.md](../Todo.md) (the dashboard itself is
  provisioned).
