# Research: alchemist over-gathering and cooking

The spec is behavior-level; this file records the code-level findings and the
decisions the plan rests on. All findings were verified by reading the current
sources (paths below), not assumed.

## R1 - Root cause of the over-gathering

**Finding.** Three independent holes let the alchemist harvest sunflowers
forever while the bank holds 7000:

1. **The leveling ranking is bank-blind.**
   `AlchemistLevelPlanner.bestCraft` asks `CraftPlanner.grindChoices`, whose
   `ranked()` prices each material with `MaterialCostEstimator.secondsPerUnit`:
   a resource drop costs one gather cooldown (29 s + level/2), never mind that
   the bank already holds thousands of it. A sunflower recipe is therefore
   priced as if it had to be harvested, and a recipe needing a missing
   monster/other material can win the ranking instead.
2. **The fallback is an unconditional raw gather.**
   `AlchemistCookJob.pass` ends with `work.pass(name, SPEC, objective)` in
   three cases (stock attempt with pending materials, failed leveling craft,
   no leveling activity). `SPEC.product == null`, and in
   `ResourceProduction.pass` both `refineFromBank` and `levelingProduct`
   return early when there is no product - so the only remaining step is
   "find the nearest sunflower field and gather". Nothing checks the bank
   stock first.
3. **The food reserve waits on a fixed target.**
   `ConsumableStockService.restockFood` cooks only when a food is under half of
   `FoodStockPlanner.TARGET` (100). With every food at target, the quick-cook
   step is the only consumer left, and it cooks one recipe (the top-ranked one)
   for at most a bounded batch of crafts; piles of fish or raw chicken another
   recipe would use sit untouched.

Paths: `pilot/jobs/AlchemistCookJob.kt`, `pilot/jobs/ResourceProduction.kt`,
`services/AlchemistLevelPlanner.kt`, `services/CraftPlanner.kt`,
`services/MaterialCostEstimator.kt`, `services/ConsumableStockService.kt`,
`services/FoodStockPlanner.kt`.

**Decision:** the bug is the pass choice, not the potion reserve policy (the
operator's own statement: the current cap works). `ConsumableStockService`'s
potion path and `PotionStockPlanner` stay untouched. The food reserve target is
removed on the operator's request (2026-12-18).

**Alternatives considered:** rewriting the potion reserve policy (rejected -
the operator says it works); adding a configured stock cap (rejected - the
operator rejects a cap number; the rule must follow need, not a constant).

## R2 - Bank-aware costing

**Decision:** `MaterialCostEstimator.secondsPerUnit(code, stock: Map<String, Int> = emptyMap())`.
When `stock[code]` is positive, one unit costs `WITHDRAW_SECONDS` - a nominal
withdrawal/travel time (1 s) - instead of its recursive acquisition cost.
`CraftPlanner.grindChoices(character, skills, stock)` threads the map down to
`ranked()`. The alchemist's planner passes `bank.contents()`; the crafter's own
grind passes nothing and keeps today's ranking exactly.

**Rationale:** the ranking's unit is seconds of work. A banked unit is seconds
of a withdrawal, not a gather. It makes "spend what the bank holds" the natural
first choice (FR-002/FR-003) while a real shortfall keeps its true price
(FR-005).

**Alternatives considered:** filtering to bank-paid recipes only (rejected -
a real shortfall must still be planned and produced); post-sorting the ranked
list by bank coverage (rejected - it would discard the XP/s ordering inside a
tier); decrementing the stock across recipe branches (rejected - the estimate
only ranks, exact allocation is the ladder's job; documented as an estimate).

## R3 - Need-driven gather guard (no fixed cap)

**Decision:** `AlchemistLevelPlanner.consumableUnits(character, itemCode): Int`
= the maximum over her craftable recipes containing `itemCode` of
`units per craft × CRAFTS_PER_PASS` (20, the stock policy's per-pass bound),
0 when none does. The raw gather is allowed only while
`bank[itemCode] < consumableUnits(...)`.

**Rationale:** this is the spec's FR-004 with no invented constant: a material
is gathered to serve a recipe need the bank cannot cover. 7000 sunflowers
against at most a few dozen consumable units stops the harvest; when the bank
has run down below one pass of consumption, gathering resumes for a genuine
shortfall. No cap is configured or persisted, which is what the operator asked
for ("no fixed cap, it's a material, useless to stock it").

**Alternatives considered:** a fixed cap of 7000 (rejected - the operator
explicitly rejects a fixed cap, and it would re-gather to it after every brew);
never gather sunflower again (rejected - a real shortfall must be producible);
counting only the currently-planned recipe (rejected - another craftable recipe
may need the material too).

**Edge case:** if no craftable recipe uses the material, the consumable count is
0 and she never harvests it - correct for this bug: harvesting something she
cannot turn into anything is the waste being fixed. Alchemy XP keeps coming from
crafting.

## R4 - The shared gather seam and the task fallback

**Decision:** `ResourceProduction.pass(name, spec, objective, gatherDefault: Boolean = true): Boolean`
- the final raw gather is skipped when `gatherDefault` is false, and the return
value says whether the pass did any work (a served chunk, a hunt, a refinement,
a craft or a gather). Kotlin callers may ignore the value, so the miner and the
woodworker are source-unchanged. When the alchemist's pass returns false, the
job runs one task pass through the existing `HuntFallback` (FR-018).

**Rationale:** chunk serving, the hunt rule and bank refinement must keep
running even when the default harvest is blocked; only the last step changes.
A blocked pass does something useful (a task) instead of harvesting or
spinning.

**Alternatives considered:** calling `servePool` from the job instead (rejected -
it duplicates the pass's priority order and loses the hunt rule); a new
`Spec` field (rejected - the guard is a pass concern, not part of what to
gather); idling after the block (rejected by the operator - run a task pass).

## R5 - Cooking without a food target

**Decision:**
- `FoodStockPlanner` and `ConsumableStockService.restockFood` are deleted:
  food has no target and no half trigger any more.
- The cook works every **simple** recipe: a cooking recipe she can make whose
  every ingredient the bank holds.
- **Rotation:** `CraftPlanner.bankCookChoices` returns the payable candidates
  ranked by XP/s; `AlchemistCookJob` holds a `CookRotation` (in-memory count per
  recipe code) and picks the least-recently-worked candidate first, so no
  recipe starves while others drain.
- **Shared ingredients are never cooked:** `bankCookChoices` already filters on
  `usedOutside(code, COOKING)`; the existing conservative rule stays (operator
  decision 2026-12-18).
- **Zero XP is not a veto:** a cooking candidate whose XP has run out is kept
  when it produces food, so ingredients never sit merely because the recipe
  stopped teaching.
- **Bounded batch:** one craft action of as many units as the bank pays for and one bagful carries at the 80% unload threshold; the next pass continues.

**Rationale:** "cook what you see available in the bank that is easy to make"
is exactly bank-paid recipes, and a target would only make the cook wait.
Rotation is what turns "one recipe per pass" into "everything drains".
The shared-ingredient filter protects alchemy supply without new policy.

**Alternatives with the rotation:** most-depleted first (rejected - a recipe
with a huge pile would monopolize; the pile is exactly what XP/s already
prefers) and random (rejected - not deterministic, not testable). Keeping the
food target (rejected by the operator).

## R6 - Idle is gone; the fallback is a task

**Decision:** the blocked alchemist pass runs one task pass instead of a delay.
The pass objective says `"Stock de sunflower suffisant - je fais une tâche"`
(FR-010/FR-018), and the existing `HuntFallback` (the same pass the hunt rule
uses) does the work. No idle delay is introduced.

**Rationale:** a task always costs a real cooldown and levels the character;
idling only parks the loop. The operator chose the task pass explicitly.

## R7 - Regression and documentation

**Decision:**
- Update the existing `StarterJobsTest` alchemist expectations: the raw gather
  still runs with an empty bank (stub `consumableUnits` above the stock); the
  failed-leveling-craft case becomes the regression test (no gather, one task
  pass when the bank covers her).
- New tests: `CraftPlannerTest` (a banked recipe ranks first; the cook rotation
  visits every payable recipe; a zero-XP food recipe is kept),
  `MaterialCostEstimatorTest` (a banked unit costs the withdrawal, not the
  gather), `AlchemistLevelPlannerTest` (`consumableUnits`: no recipe → 0, recipe
  → units × bound, uncraftable recipe ignored), `StarterJobsTest` (potions
  brewed before gathering; no gather over stock; shared ingredient never
  cooked).
- Delete `FoodStockPlannerTest` and the food-reserve cases of
  `ConsumableStockServiceTest`.
- `docs/bugs.md`: one entry (symptom, root cause, fix, regression tests).
- `docs/roadmap.md` #21: the bank-aware ranking, the no-food-target and the
  task-fallback decisions.

**Rationale:** constitution II and III; a bug fix without its pin is not done.
