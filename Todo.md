# Todo

Operational follow-ups that are not roadmap features (the roadmap is complete).

- [ ] **Alerting on the metrics.** The Prometheus scrape and the Grafana
      dashboard are provisioned, but nothing pages when the app is down, the
      game API starts erroring or the character loops stop. Decide the stack
      (Grafana alerting or Alertmanager), write the first rules (app down,
      API error/429 rate, no running loops, world listener down) and pick a
      notification channel.
