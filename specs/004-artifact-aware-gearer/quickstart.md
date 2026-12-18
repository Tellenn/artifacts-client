# Quickstart: artifact-aware gearer

How to prove the feature works end to end. Details of the data shapes are in
[data-model.md](./data-model.md) and the guarantees in
[contracts/gearer.md](./contracts/gearer.md) and
[contracts/gear-plan-api.md](./contracts/gear-plan-api.md).

## Prerequisites

- JDK 25 and the Maven wrapper (no system Maven).
- Unit tests need no MongoDB and no token.
- The optional live checks need `ARTIFACTS_API_TOKEN` in the environment,
  MongoDB on `localhost:27017`, and the app running (`./mvnw spring-boot:run`).

## 1. Unit gate

```bash
./mvnw test
```

Expected: the whole suite is green, including the new artifact cases in
`TaskGearServiceTest` and `GearPlanServiceTest` and the advisor grouping pin.

Focused run while iterating:

```bash
./mvnw test -Dtest=TaskGearServiceTest,GearPlanServiceTest
```

## 2. Wisdom artifacts dress the crew

In the `TaskGearServiceTest` fixture, stock the bank with two distinct wisdom
artifacts and leave the artifact slots empty, then run `equipWisdomGear`.

Expected:

- The withdraw request carries one unit of each artifact.
- One equip request names `artifact1` and `artifact2` (or the first free
  artifact slots) with the two distinct codes.
- The character's wisdom rises by the sum of both artifacts' wisdom.

## 3. Duplicate stock never fills two slots

Stock the bank with three copies of the same artifact and run a wisdom pass.

Expected:

- Exactly one artifact slot is equipped with it.
- The withdraw request asks for quantity 1, never 2 or 3.
- The remaining copies stay in the bank.

## 4. A worn artifact counts as taken

Wear artifact X in `artifact3`, stock one more copy of X in the bank, run a pass.

Expected: no withdraw or equip of X for `artifact1`/`artifact2`; only other
artifacts can fill them.

## 5. Nothing better is a full no-op

Stock the bank with no artifact (or only ones scoring at or below the worn
ones), run a pass.

Expected: one bank read, no map request, no withdraw, no equip, no deposit.

## 6. The fighter stays gated

Stock a wisdom artifact and a combat artifact for the fighter, then run
`equipFightGear` against the fixture monster.

Expected: both sets are simulated; the equipped artifact set is the wisdom one
only when the win rate is at or above the floor and mean turns to win do not
increase; otherwise the combat set wins.

## 7. Gear plan shows one artifact at most (HTTP, optional)

With the app running:

```bash
curl -s -X POST http://localhost:8080/simulation/gear-plan \
  -H 'Content-Type: application/json' \
  -d '{"character":"<name>","monster":"chicken"}'
```

Expected with two copies of one artifact in the bank: at most one artifact slot
has a non-null `best` for that code; the other artifact slots are null (or name
a different, still unused artifact). `options` may still list the code in
several slots.

## 8. Advisor never proposes one artifact twice

Ask the advisor for a monster (`POST /advisor/crafts`) when an artifact is
craftable.

Expected: every returned loadout set contains each artifact code at most once
(today, at most one artifact per set by slot grouping).

## Definition of done

- `./mvnw test` green.
- Scenarios 2–6 pinned by unit tests, 7–8 by the plan/advisor tests.
- `docs/roadmap.md` has the feature's chapter and `docs/bugs.md` records the
  gear-plan duplicate assignment.
