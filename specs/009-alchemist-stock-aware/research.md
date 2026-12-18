# Research: alchemist over-gathering

The spec is behavior-level; this file records the code-level findings and the
decisions the plan rests on. All findings were verified by reading the current
sources (paths below), not assumed.

## R1 - Root cause of the over-gathering

**Finding.** Two independent holes let the alchemist harvest sunflowers forever
while the bank holds 7000:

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

Both holes are visible in the code at
`src/main/kotlin/com/tellenn/artifacts/pilot/jobs/AlchemistCookJob.kt`,
`src/main/kotlin/com/tellenn/artifacts/pilot/jobs/ResourceProduction.kt`,
`src/main/kotlin/com/tellenn/artifacts/services/AlchemistLevelPlanner.kt`,
`src/main/kotlin/com/tellenn/artifacts/services/CraftPlanner.kt` and
`src/main/kotlin/com/tellenn/artifacts/services/MaterialCostEstimator.kt`.

**Decision:** the bug is the pass choice, not the reserve policy (the operator's
own statement: the current cap works). `ConsumableStockService`,
`PotionStockPlanner` and `FoodStockPlanner` stay untouched.

**Alternatives considered:** rewriting the reserve policy (rejected - the
operator says it works); adding a new configured stock cap (rejected - that was
the earlier, misunderstood direction; the rule must follow consumption, not a
magic number).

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

## R3 - Consumption-derived sufficiency

**Decision:** `AlchemistLevelPlanner.consumableUnits(character, itemCode): Int`
= the maximum over her craftable recipes containing `itemCode` of
`units per craft × CRAFTS_PER_PASS` (20, the stock policy's per-pass bound),
0 when none does. The raw gather is allowed only while
`bank[itemCode] < consumableUnits(...)`.

**Rationale:** this is exactly the spec's FR-004 ("more than her craftable
recipes could consume") with no invented constant. 7000 sunflowers against at
most a few dozen consumable units stops the harvest; when the bank has run down
below one pass of consumption, gathering resumes for a genuine shortfall.

**Alternatives considered:** a fixed cap of 7000 (rejected - the operator's
"7000 is enough" is evidence, not a policy, and a fixed cap would re-gather to it
after every brew); never gather sunflower again (rejected - a real shortfall must
be producible); counting only the currently-planned recipe (rejected - another
craftable recipe may need the material too).

**Edge case:** if no craftable recipe uses the material, the consumable count is
0 and she never harvests it - correct for this bug: harvesting something she
cannot turn into anything is the waste being fixed. Alchemy XP keeps coming from
crafting.

## R4 - The shared gather seam

**Decision:** `ResourceProduction.pass(name, spec, objective, gatherDefault: Boolean = true): Boolean`
- the final raw gather is skipped when `gatherDefault` is false, and the return
value says whether the pass did any work (a served chunk, a hunt, a refinement,
a craft or a gather). Kotlin callers may ignore the value, so the miner and the
woodworker are source-unchanged.

**Rationale:** chunk serving, the hunt rule and bank refinement must keep
running even when the default harvest is blocked; only the last step changes.
The job uses the returned flag to idle instead of spinning.

**Alternatives considered:** calling `servePool` from the job instead (rejected -
it duplicates the pass's priority order and loses the hunt rule); a new
`Spec` field (rejected - the guard is a pass concern, not part of what to gather).

## R5 - Idle instead of a hot loop

**Decision:** when the pass did no work, `AlchemistCookJob` delays 15 s
(`IDLE_MILLIS`, the same order as the endgame's idle) and says
`"Stock de sunflower suffisant"` (FR-010). The delay is an overridable internal
property so tests run it in virtual time, following `RaidService.sleep` and
`EndgameService.idleDelay`.

**Rationale:** without an action the pass has no cooldown; a tight retry loop
would hammer the free data reads. A delay is bounded and visible, not a failure
(no 10-minute retry).

## R6 - Regression and documentation

**Decision:**
- Update the two existing `StarterJobsTest` alchemist expectations: the one that
  pins the raw gather with an empty bank keeps testing the gather path by
  stubbing `consumableUnits` above the stock; the one that pins the fallback
  after a failed leveling craft becomes the regression test (no gather when the
  bank covers her).
- New tests: `CraftPlannerTest` (a banked recipe ranks first), `MaterialCostEstimatorTest`
  (a banked unit costs the withdrawal, not the gather), `AlchemistLevelPlannerTest`
  (`consumableUnits`: no recipe → 0, recipe → units × bound, uncraftable recipe
  ignored), `StarterJobsTest` (potions brewed before gathering; no gather over stock).
- `docs/bugs.md`: one entry (symptom, root cause, fix, regression tests).
- `docs/roadmap.md` #21: the bank-aware ranking decision.

**Rationale:** constitution II and III; a bug fix without its pin is not done.
