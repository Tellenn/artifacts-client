# Todo

Operational follow-ups that are not roadmap features (the roadmap is complete).

- [x] **Game API error alerts → Discord.** In-app alerter on the error
      recorder fan-out (`observability/DiscordAlertService`): one alert per
      call signature per 5-min window, 429/499 only as bursts (10/window), a
      5/min ceiling, no bodies sent. Enabled by `DISCORD_WEBHOOK_URL` — see
      docs/deployment.md.
- [ ] **Availability alerting.** In-app error alerts now page Discord, but
      nothing notices when the app is down, the character loops stop or the
      world listener dies — a dead app cannot announce itself. Decide the
      stack (Grafana alerting or Alertmanager), write the rules (app down,
      no running loops, world listener down, sustained error/429 rate) and
      route them to a notification channel (Discord again).
