# Quickstart: validate the alchemist over-gathering and cooking fix

Prerequisites: JDK 25 (the Maven wrapper handles Maven). The unit tests need no
MongoDB and no `ARTIFACTS_API_TOKEN` - the test context stays inert and the game
transport is scripted.

## 1. Targeted tests (fast feedback)

```bash
./mvnw test -Dtest='StarterJobsTest,AlchemistLevelPlannerTest,CraftPlannerTest,MaterialCostEstimatorTest,ConsumableStockServiceTest'
```

Expected:

- `StarterJobsTest` - the alchemist pass brews/cooks when the bank covers her
  and performs **no** `/action/gathering` request; a blocked pass runs one task;
  the sunflower gather still fires with an empty bank; a shared ingredient is
  never cooked.
- `AlchemistLevelPlannerTest` - `consumableUnits` is 0 without a recipe, is
  `units × CRAFTS_PER_PASS` with one, and ignores recipes above her level.
- `CraftPlannerTest` - a recipe whose materials are banked ranks before a
  pricier-to-acquire one, and the order flips when the bank is empty; the cook
  rotation visits every payable recipe; a zero-XP food recipe stays a candidate.
- `MaterialCostEstimatorTest` - a banked unit costs the withdrawal time, not the
  gather cooldown.
- `ConsumableStockServiceTest` - the potion reserve cases pass; the food-reserve
  cases are gone with the food target.

## 2. Full gate

```bash
./mvnw test
```

Everything must pass - the change is alchemist-only, so no other job's test may
move.

## 3. Manual check against the live crew (optional; needs the token and MongoDB)

Run the app the usual way (`ARTIFACTS_API_TOKEN` from the environment, MongoDB on
`localhost:27017`), then watch Aerith:

```bash
curl -s localhost:8080/report/objectives | jq '.[] | select(.character=="Aerith")'
```

Expected behavior across a few passes with the bank stocked:

- the label shows a brew or a cook (`Je brasse ...`, `Je cuisine ...`) - never a
  sunflower harvest;
- when there is nothing bank-consuming to do, the label shows the task fallback
  (`Je fais une tâche`) instead of a harvest or an idle;
- `sunflower_field` gathering reappears only once the bank stock falls below what
  her craftable recipes consume.

## 4. Bug log

`docs/bugs.md` holds the entry: symptom (harvesting with 7000 banked; cookable
piles untouched), root cause (bank-blind ranking, unconditional raw-gather
fallback, target-bound food reserve), fix, and the regression tests above.
