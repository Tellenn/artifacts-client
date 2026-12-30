# artifacts-client — project docs

Living documentation for the `artifacts-client` backend. Everything here is shared context
between the humans and the AI working on this repo — update it as plans turn into code.

## Doc map

| File | Purpose |
|---|---|
| [architecture.md](architecture.md) | The 3 layers, what this backend is responsible for, and how components fit together |
| [game-api.md](game-api.md) | ArtifactsMMO reference: where to find behaviours, endpoints, and API conventions |
| [objects.md](objects.md) | **Catalog of domain objects** we will model — one section per object, filled in as features are planned |
| [roadmap.md](roadmap.md) | One stub per planned feature (start-up routine, character control, WS listener, …), detailed one by one |
| [bugs.md](bugs.md) | Bug log — one entry per bug: symptom, root cause, fix, and the regression test that pins it |
| [feature-comparison.md](feature-comparison.md) | Capability-level comparison of the `main` and `v2` branches: what each offers and what v2 is still missing |
| [audit-2026-12-28.md](audit-2026-12-28.md) | Code audit: dependency-layering findings, duplication inventory, and the phased rework plan (lanes, bus split, heavy-class cuts) |
| [deployment.md](deployment.md) | docker-compose stack, metrics pipeline, and how the website (front reverse proxy) reaches app/grafana/prometheus |

## Ground rules

- `objects.md` is the single place where a domain object gets its definition.
  When we plan a feature, we fill in the object sections it needs before writing code.
- Code lives under `src/main/kotlin/com/tellenn/artifacts/`; docs describe intent,
  code implements it. If they disagree, fix the docs in the same change.
- External truth is always upstream:
  - Behaviour/mechanics → https://docs.artifactsmmo.com/
  - Objects and endpoints → https://api.artifactsmmo.com/docs/
