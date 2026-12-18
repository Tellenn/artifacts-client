# Quickstart: Combat Craft Advisor

Validation guide for `specs/001-combat-craft-advisor`. Details live in
[plan.md](./plan.md), [data-model.md](./data-model.md) and
[contracts/advisor-api.md](./contracts/advisor-api.md).

## Prerequisites

- JDK 25 (the build uses the project's toolchain) and the Maven wrapper
- For the live endpoint only: `ARTIFACTS_API_TOKEN` in the environment and
  MongoDB reachable at `localhost:27017` (see `AGENTS.md`)
- Unit tests need neither token nor database

## Setup and automated checks

```bash
./mvnw test
```

Expected: the advisor's search, ranking, pool and controller tests pass along
with the rest of the suite. The search tests use a stubbed battle evaluator, so
they are deterministic and fast; one catalog-fixture test pins the real engine
on a known monster/item pair.

## Running it locally

```bash
./mvnw spring-boot:run
```

Then query the endpoint (the app must be able to reach the game API):

```bash
curl -s -X POST http://localhost:8080/advisor/crafts \
  -H 'Content-Type: application/json' \
  -d '{"monster":"chicken","maxSetSize":2,"seed":42}' | jq
```

## Validation scenarios

Each scenario maps to a user story in [spec.md](./spec.md) and can be checked
from the response alone.

1. **Single-item answer (US1)**
   Query a low-level monster with at least one craftable upgrade available.
   Expected: `recommendations[0].setSize == 1`, `winRate == 100`, a named item
   and slot, and `meanTurns` present.

2. **Already winnable (US1)**
   Query a monster the fighter easily beats.
   Expected: `baselineWinnable: true`, and any listed upgrade improves turns or
   win rate.

3. **Nothing wins (US1)**
   Query a monster far above the crew's level.
   Expected: `recommendations: []`, `bestAttempt` non-null with its win rate, and
   no silent empty answer.

4. **Combination (US2)**
   Pick a monster where no single item clears the gate but a pair does (or force
   `maxSetSize: 2` and inspect `bounds.maxSetSize`).
   Expected: a `setSize: 2` entry, two different slots, and no duplicate slot.

5. **Craftability (US3)**
   Re-run any query with `"craftableNow": true`.
   Expected: every returned item has `craftableNow: true` and an empty
   `missingMaterials`; without the flag, "needs acquisition" entries list the
   missing materials with quantities.

6. **Unsupported encounter**
   Query a boss code (e.g. a raid boss).
   Expected: `unsupported` non-null, `recommendations: []`, and no pretended
   solo verdict.

7. **Determinism**
   Run the same query twice with the same `seed`.
   Expected: byte-identical reports. Changing the seed may change the figures
   but never the response shape.

8. **Bad input**
   Query with an unknown monster code, then with `"maxSetSize": 9`.
   Expected: `400` with a clear message both times.

## Manual checklist

- [ ] `./mvnw test` is green
- [ ] Scenarios 1–8 behave as described against a live app
- [ ] No game action was performed by any query (no character moved, crafted,
      equipped or fought)
- [ ] `docs/roadmap.md` gained its advisor chapter and `docs/objects.md` its
      advisor objects in the same change
