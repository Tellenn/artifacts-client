# Research: Advisor-driven loadout and craft loop

Phase 0 decisions. Each one names what was chosen, why, and what was rejected.
The feature spans two repositories: the backend here and the Next.js front in
`../artifacts-front`.

## 1. Loadout echo comes from the backend, not the front

**Decision**: `POST /simulation/local` returns a `loadout` block built from the
character the engine actually received: all 13 equipment slots (slot, code,
name or empty, source `worn`/`overlay`) plus the potion stacks (code, name,
quantity).

**Rationale**: The service resolves the overlay, fills empty slots from the
live snapshot and substitutes potion stacks; only it knows the final combatant.
Reconstructing that in TypeScript would duplicate the slot table and drift.

**Alternatives considered**: The front joins the request overlay with the
character detail it already fetched (rejected: a third copy of the slot list,
and it cannot see catalog-resolved names or the potion substitution). Returning
codes only (rejected: the result view would need its own catalog fetch just to
print names).

## 2. Names resolve through the catalog cache

**Decision**: `SimulationService` gains `CatalogCache` and resolves the worn,
overlay and potion names from it (no extra game reads).

**Rationale**: The advisor already treats the cache as the item catalog; the
simulation makes no additional API call, keeping the endpoint's latency budget.

**Alternatives considered**: One `GET /items/{code}` per occupied slot
(rejected: up to 15 extra free reads per request); returning raw codes and
letting the front map them (rejected with #1).

## 3. One shared gear-loadout seam

**Decision**: Extract `simulation/GearLoadout.kt` with the slot table
(`slot → item type`), the worn-code lookup and overlay application; the
simulation, the advisor and the gear plan all use it.

**Rationale**: The slot list currently lives in `SimulationRequest.GEAR_SLOTS`
and the worn lookup in `SimulationService`; the advisor needs the same overlay
and the plan needs the same slots. One Kotlin source satisfies SC-004.

**Alternatives considered**: Duplicating the overlay in the advisor (rejected:
two validations would drift); pushing the overlay into `GearEffects` (rejected:
`GearEffects` is the engine's effect arithmetic, not request validation).

## 4. The gear plan is a backend read, not front-end scoring

**Decision**: `POST /simulation/gear-plan {character, monster}` returns, per
slot, the worn item, the equippable bank options (code, name, level, stock,
score) and the best strictly-better choice. The front's existing TS mirror
(`bestGearOverlay`'s slot table, `COMBAT_EFFECTS`, `combatScore`) is deleted and
replaced by a call to this endpoint.

**Rationale**: The front's mirror ignores the monster's resistances, while the
crew's real choice is `GearScoring.combatAgainst`. The plan also needs bank
stock accounting across two ring and three artifact slots, which the backend
already does for `TaskGearService`. One authority, no drift.

**Alternatives taken**: Keep the TS mirror (rejected: two scoring rules, and the
front one is wrong against resistant monsters); reuse `TaskGearService` by
making `bestGear` public (rejected: it is a mutating equip service with a
different slot set and no plan view; a read-only planner beside it is safer).

## 5. Gear editor offers bank gear, worn gear and current overlay values

**Decision**: The editor's options per slot are the plan's bank options plus
the worn item and any value already in the overlay; values not in the options
still render as selected. Reset per slot and reset-all clear the overlay.

**Rationale**: The bank is what the character can actually equip, the worn item
is the baseline, and the overlay values must never silently disappear when the
plan is refetched.

**Alternatives considered**: A full catalog browser per slot (rejected: hundreds
of irrelevant entries, no ownership signal); bank-only (rejected: an advisor
recommendation could not be tried in the simulator).

## 6. The advisor accepts the gear overlay, but not a potion override

**Decision**: `AdvisorQuery.gear` (slot → code) is validated and applied to the
baseline character before the pool is built. Potions are not added to the query.

**Rationale**: The advisor must answer for the loadout the user just simulated,
or its recommendations could double an already-worn item. Its potion modelling
is candidate-based (potions are proposed items, and the baseline evaluator
passes only candidate stacks), so a potion override would change that design;
it is out of scope and documented.

**Alternatives considered**: No overlay (rejected: the advisor would ignore the
auto-gear the user just simulated); a full potions override (rejected: scope,
and the existing potion-candidate behaviour would need rework).

## 7. Recipe data rides the advisor response

**Decision**: `AdvisorItemView` gains `craftSkill` and `recipe` lines
(`code`, `name`, `quantity`, `banked`, `missing`). `missingMaterials` stays as
the compatibility summary of the 001 contract.

**Rationale**: The service already has the recipe, the bank stock and the
catalog at recommendation time; a hover window needs one round trip, not a
second catalog call per material. Keeping `missingMaterials` means 001's pinned
contract and tests remain valid (additive change).

**Alternatives considered**: A separate `GET /items/{code}` per hover (rejected:
slow, and availability is already computed); replacing `missingMaterials`
(rejected: churn in the 001 contract for no user gain).

## 8. The advisor is an explicit action after a loss

**Decision**: The result shows an advisor action whenever `losses > 0`
(`winRate < 100`); it never runs automatically.

**Rationale**: The advisor can take up to 5 minutes on a pair search; firing it
on every loss would make the simulator feel broken. The operator chooses when
to spend the time.

**Alternatives considered**: Automatic call on loss (rejected: unbounded wait);
always-visible advisor panel (rejected: noise when the fight already wins);
trigger only below the 90% runtime gate (rejected: a 95% result still has a
loss, and the advisor's gate is 100% anyway).

## 9. The craft order is a new manual order, not a new queue

**Decision**: Add `ManualOrder.CRAFT` with `POST /commands/craft`. It runs in
the existing manual lane (`ManualTaskService`), routed by the recipe's craft
skill. If the craft cannot complete because materials were delegated, the
order is re-queued at the back with a new `WAITING` state instead of ending.

**Rationale**: The manual lane already owns the interrupt seam, the report
surface, idempotency, cancellation, the objective label and the Manual
priority. A second queue would duplicate all of that and create a second
priority.

**Alternatives taken**: A separate `CraftRequestQueue` consumed by the crafter
and alchemist passes (rejected: a second queue, two job changes, a second
report endpoint); queueing only material chunks on the bus (rejected: nothing
would ever craft the goal); executing a one-shot craft and losing the request
when materials are missing (rejected: the user would have to click again).

## 10. Waiting orders retry on pass boundaries

**Decision**: A `WAITING` order keeps its report id, returns to the back of the
pending deque, and is retried on the runner's next manual-lane step. It becomes
`DONE` once `MaterialCrafter.craft` returns a character, or `FAILED` with the
reason when no path exists.

**Rationale**: Pass boundaries are the crew's clock (constitution VII); no
sleep, no polling loop. Going to the back keeps other manual orders moving.

**Alternatives considered**: Keep it at the front (rejected: blocks the lane);
retry with a delay (rejected: blind sleeps); let the crafter's normal
progression eventually craft it (rejected: no goal tracking, it could consume
the materials elsewhere).

## 11. Crafting reuses `MaterialCrafter.craft`

**Decision**: The order runs `CraftProgressionService.craft(character, code,
quantity)` (the `MaterialCrafter` seam), i.e. bank first, refine banked
intermediates, delegate the producible shortfall to the shared pool, and
merchant-buy or self-gather only what nobody can supply.

**Rationale**: It is already the one acquisition ladder (the potion stock and
achievements reuse it); the craft order must not re-implement it. Delegation
satisfies "add it to the crafting bus" and constitution VI.

**Alternatives considered**: Bank-only craft (rejected: no bus delegation, the
user's exact ask); a new delegate-only mode (rejected: the existing policy
already delegates everything the crew produces, and only covers the leftovers
itself).

## 12. Cancel releases the order's open chunks

**Decision**: Add `InterCharacterBus.releaseNeed(requester, itemCode, goal)` (or
equivalent) that removes the need's OPEN chunks and prunes its ledger; a
cancelled CRAFT order calls it. LOCKED chunks are untouched.

**Rationale**: Without it, cancelling leaves gatherers working a dead need for
up to 30 minutes. Never touching a locked chunk keeps the in-flight action
invariant.

**Alternatives considered**: Let expiry clean up (rejected: half an hour of
wasted work); release locked chunks too (rejected: mid-action abandonment).

## 13. Routing by craft skill

**Decision**: `weaponcrafting`, `gearcrafting`, `jewelrycrafting`, `woodcutting`
and `mining` routes to the crafter; `alchemy` and `cooking` route to the
alchemist; an explicit `character` overrides, validated against the roster.

**Rationale**: It follows the roster's division of labour and the existing
`runnerFor` convention. The craft skills that are also gathering skills
(planks, bars) are workshop crafts the crafter owns.

**Alternatives considered**: Always the crafter (rejected: cooking/alchemy are
the alchemist's), always the alchemist (rejected: gear is the crafter's).

## 14. In-memory queue, like every manual order

**Decision**: No persistence: a restart drops queued/waiting craft orders, and
the pool's chunks expire on their own.

**Rationale**: Roadmap #12's decision already makes manual orders
fire-and-forget and restart-lossy; the bank remains the persistence layer.
Adding a collection would be a new state to reconcile for a convenience queue.

**Alternatives considered**: Mongo persistence (rejected: out of scope, and the
game server already owns durable state).

## 15. Front-end verification without a test runner

**Decision**: The front's gates are `npm run lint`, `npm run build` and the
quickstart's manual scenarios at desktop and 390px width. The backend contracts
are covered by `./mvnw test`.

**Rationale**: `artifacts-front` has no test script today; feature 002 plans
Playwright, but this feature must not depend on it landing. The critical logic
(scores, slots, craft lifecycle) is backend-tested; the front is wiring.

**Alternatives considered**: Add Playwright here (rejected: dependency creep
duplicating 002's planned harness); skip front verification (rejected: lint and
build still catch type and import drift).

## 16. Independence from feature 002

**Decision**: Build inside the current pages and the current navigation; no dependency on 002's reorganisation.

**Rationale**: 002 may land before or after; `SimulationForm` moves with its page but its props and behaviour stay. The quickstart names both routes as they exist today and notes the possible move.

## Open questions

None: every unknown from the Technical Context is resolved above or by the
existing code (the catalog cache, the bank service, the manual lane and the
work pool are already the seams the design needs).
