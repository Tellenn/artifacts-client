# Feature Specification: Advisor-driven loadout and craft loop

**Feature Branch**: `n/a` (no branch hook configured; feature directory `specs/003-advisor-craft-loop`)

**Created**: 2026-12-18

**Status**: Draft

**Input**: User description: "I want the gear advisor to be callable by the front end, when a battle simulation fails. Also, I want the battle simulator to show the gear of the character that it simulates. A further improvement would be to be able to change the gear, or click the \"get best gear from bank\" button to get the highest scoring gear auto set on the front end. The advisor would show a little tooltip saying \"you could win if you got that\" with the receipe as a hover window. Lastly, I should be able to tell the crafter \"We need to craft this, manually add it to the crafting bus\""

## User Scenarios & Testing *(mandatory)*

### User Story 1 - The simulator shows the loadout it fought with (Priority: P1)

As the crew operator, after a simulation I see exactly what was simulated: every equipment slot with the item that fought (what the character wore, and what my request overrode), plus the potion stacks. I stop guessing whether "essayer de le stuffer" actually applied, or whether I am looking at the live snapshot.

**Why this priority**: Every later step (advisor, gear editing, crafting) builds on knowing the loadout a result belongs to. A win rate without its loadout is not attributable.

**Independent Test**: Run a local simulation with a gear overlay on two slots and a potion override: the response's loadout names both overlay items as overridden, every other occupied slot as worn with the live code, and the potion stacks with quantities; the front renders them next to the result.

**Acceptance Scenarios**:

1. **Given** a simulation with no overlay, **When** it runs, **Then** the loadout lists every equipment slot (empty ones included) with its worn code and name or an empty marker, a `worn` source, plus the equipped potion stacks.
2. **Given** an overlay on weapon and ring1, **When** it runs, **Then** those two slots show the requested codes with an `overlay` source and the other slots keep the worn ones.
3. **Given** a potion override, **When** it runs, **Then** the loadout shows exactly those stacks and quantities, not the equipped ones.
4. **Given** an empty equipment slot, **When** the loadout is shown, **Then** the slot is present and marked empty instead of silently omitted.
5. **Given** an overlay naming an unknown slot or an item of the wrong type, **When** it runs, **Then** the request is rejected with a message naming the slot, as today.

---

### User Story 2 - Ask the advisor when a simulation loses (Priority: P1)

As the crew operator, when a simulation has losses I can ask the gear advisor from the result: it searches what the crew could craft to win, and each winning option carries a "you could win if you got that" tooltip whose hover window shows the recipe. The advisor answers for the same character, monster and loadout I just simulated.

**Why this priority**: It closes the loop the user actually cares about: a failed fight becomes a concrete, craftable upgrade instead of a dead end.

**Independent Test**: With a simulation that has losses, trigger the advisor: the panel calls the advisor with the same character, monster, gear overlay and seed, and renders the ranked recommendations; hovering a recommended item shows each recipe material with its required, banked and missing quantities.

**Acceptance Scenarios**:

1. **Given** a simulation with at least one loss, **When** the result is shown, **Then** an advisor action is offered; the action is not offered when every battle was won.
2. **Given** the advisor action, **When** I trigger it, **Then** a loading state is shown while the search runs and the panel does not block the form.
3. **Given** a winning recommendation, **Then** it shows the item or set, its slot or potion stack, the win rate, the mean turns and its craftability, with a "you could win if you got that" tooltip.
4. **Given** the tooltip, **When** I hover (or tap on touch), **Then** the recipe window lists every material with its code, name, required quantity, banked quantity and missing quantity, and closes on leave, Escape or a second tap.
5. **Given** no crafted option wins, **Then** the panel says so explicitly and shows the best attempt without the "you could win" tooltip.
6. **Given** the character already wins in the simulated loadout, **Then** the panel says it is already winnable and lists only faster upgrades.
7. **Given** a boss or raid encounter, **Then** the panel reports it unsupported instead of a fake solo answer.
8. **Given** the bank cannot be read, **Then** the panel still ranks by combat value and marks availability unknown.
9. **Given** any advisor error (unknown monster, backend down), **Then** an explicit message is shown and the form stays usable.

---

### User Story 3 - Edit the gear or take the best set from the bank (Priority: P2)

As the crew operator, I can change any equipment slot in the simulation form, reset a slot (or everything) to what the character wears, or press "Meilleur stuff de la banque" to have every slot filled with the highest-scoring item available for this character and this monster. The scoring is the backend's, the same one the crew uses, so the front never disagrees with the game logic.

**Why this priority**: It turns the simulator into a what-if tool: change one piece, see the win rate, instead of editing a request by hand.

**Independent Test**: Open the gear editor on a character with a stocked bank: pick an item in one slot, run, and confirm the request carried exactly that overlay; press the best-gear action and confirm every slot with a strictly better bank item is filled and no bank unit is used twice (two rings, three artifacts).

**Acceptance Scenarios**:

1. **Given** the gear editor, **Then** each slot shows the worn item (or empty) and the bank items of that slot's type the character can equip, with the ones out of stock excluded.
2. **Given** a chosen item, **When** I run the simulation, **Then** the request's overlay contains exactly the edited slots and the result's loadout confirms them.
3. **Given** the best-gear action, **Then** the overlay is filled from the backend plan scored against the monster, and slots with nothing strictly better keep the worn item.
4. **Given** two ring slots and one ring in the bank, **Then** only one ring slot is filled (the other keeps what is worn).
5. **Given** the bank read fails, **Then** the best-gear action reports it and keeps the current overlay.
6. **Given** an edited overlay, **Then** the previous advisor panel is cleared so it never describes a loadout that is no longer in the form.
7. **Given** the character or monster changes, **Then** the gear plan and the advisor panel are cleared and re-fetched on demand.
8. **Given** a phone-width viewport, **Then** the editor and its selects remain usable without horizontal scrolling.

---

### User Story 4 - Tell the crafter to craft it (Priority: P2)

As the crew operator, from an advisor recommendation (or the orders page) I press "Faire fabriquer": the item is queued for the crew member owning its craft skill. If the bank has the materials, the crafter crafts it and banks it. If not, the shortfall is added to the shared work pool (the crafting bus) and the order waits for the materials, then crafts itself. I can watch its state and cancel it.

**Why this priority**: It is the last mile: an advised upgrade becomes real work for the crew instead of a note I have to retype somewhere.

**Independent Test**: Submit a craft for an item whose materials are banked: the routed crafter's next pass crafts it, banks the product and the order reads DONE. Submit one with missing producible materials: chunks appear in the pool under the item's goal, the order reads WAITING with those materials, and once a gatherer banks them the next pass crafts it without a new click. Cancel a waiting order: it reads CANCELLED and its open chunks are gone.

**Acceptance Scenarios**:

1. **Given** a valid craft order, **When** I submit it, **Then** I get an order id and QUEUED state, and the routed character's current pass is interrupted at its next safe point.
2. **Given** banked materials, **When** the routed character's pass runs, **Then** the item is crafted at the right workshop, the product is banked, and the order is DONE with the quantity.
3. **Given** missing materials the crew can produce, **When** the pass runs, **Then** the shortfall is queued on the shared work pool with the crafted item as goal, and the order is WAITING listing the queued materials.
4. **Given** a WAITING order whose materials were banked, **When** the next pass runs, **Then** it crafts without a new operator action.
5. **Given** an item with no recipe or a skill level the routed character lacks, **Then** the order FAILS with the reason and nothing is queued.
6. **Given** the bank already holds the requested quantity, **Then** the order completes without crafting.
7. **Given** a potion recommendation, **Then** the order routes to the alchemist; equipment routes to the crafter; an explicit character overrides.
8. **Given** a queued or waiting order, **When** I cancel it, **Then** it reads CANCELLED and its open pool chunks are released (a locked chunk finishes its work first).
9. **Given** the process restarts, **Then** the craft order queue is empty (in-memory, like the manual lane) and no stale chunk outlives its expiry.
10. **Given** an oversized quantity for the bag, **Then** the order fails with the bag reason instead of stranding materials.

---

### Edge Cases

- A simulation that wins 100% but slowly: the advisor is not offered (no loss); gear editing stays available.
- A simulation at 90%: one loss is enough to offer the advisor, even though the crew's runtime gate would accept the fight.
- The advisor recommends a two-item set: the craft action queues each item separately; there is no atomic set craft.
- A recommended potion stack: the craft quantity is the stack size, and the alchemist is the route.
- The advisor returns the same item in the bank by the time I craft it: the craft reads the bank again and completes without crafting.
- A gatherer already locked a chunk when I cancel the craft: the locked chunk finishes and banks (never abandoned mid-action); only open chunks are released.
- The crafter is busy with a raid, a group-up or another manual order: the craft waits for its next pass.
- Another manual order is queued behind a waiting craft: the waiting craft goes to the back so it never blocks the lane.
- The bank is unreachable during the craft: the order fails with the API cause, like any manual order.
- Two advisor tabs: one crafts, the other's advisor answer is stale; the craft report is the source of truth.
- The item catalog lacks the recommended code (cache drift): the craft fails with "unknown item", the advisor answer is not trusted blindly.
- The recipe window on a phone: tap opens, tap outside closes, the content scrolls inside the window.
- A very long recipe (many materials): the hover window scrolls; it never pushes the page.
- Concurrent simulations: the form keeps one outcome; a new run replaces the old one.
- The front end is reorganised by feature 002 (navigation): the editor and advisor live inside the simulation form, so they follow it wherever the page moves.

## Requirements *(mandatory)*

### Functional Requirements

**Simulation loadout (backend)**

- **FR-001**: `POST /simulation/local` MUST include, in its response, the loadout it simulated: every equipment slot it accepts (slot name, item code and name or empty), the source of each item (`worn` or `overlay`), and every potion stack (code, name, quantity).
- **FR-002**: The loadout MUST reflect exactly what the engine received: the request overlay applied over the live snapshot, and the request potions when sent, otherwise the equipped stacks.
- **FR-003**: The loadout MUST NOT require extra game action calls; names resolve from the cached item catalog.

**Best gear plan (backend)**

- **FR-004**: A read-only `POST /simulation/gear-plan` `{character, monster}` MUST return, for every equipment slot the simulation accepts, the worn item and the bank options the character can equip, each with its code, name, level, stock and combat score against the monster (the existing `GearScoring.combatAgainst`), plus the best strictly-better option per slot or none.
- **FR-005**: The plan MUST respect bank stock across slots: one bank unit serves one slot (two rings, three artifacts), and a slot with nothing strictly better keeps the worn item.
- **FR-006**: The plan MUST be purely advisory: no equip, withdrawal, movement or any game action, and no character or bank mutation.
- **FR-007**: When the bank cannot be read, the plan MUST report that and return worn items only (no options, no best), never an empty success.

**Advisor extensions (backend)**

- **FR-008**: `POST /advisor/crafts` MUST accept the same optional equipment overlay as the simulation and apply it to its baseline before evaluating candidates, validating the slot names and item types identically.
- **FR-009**: Every advisor item in the response MUST include its full recipe: craft skill, and per material the code, name, required quantity, banked quantity and missing quantity.
- **FR-010**: The advisor MUST keep every existing verdict unchanged: the 100%/30-battle gate, already-winnable, best attempt, unsupported encounter, bounds and notes.

**Craft orders (backend)**

- **FR-011**: `POST /commands/craft` `{code, quantity?, character?}` MUST validate the request (item exists, recipe known, quantity positive and bag-coverable) and return 202 with the manual order report in QUEUED state.
- **FR-012**: A craft order MUST be routed to the crew member owning the recipe's craft skill (weapon/gear/jewelry/wood/mining → the crafter; alchemy/cooking → the alchemist) unless the request names a character; an unknown character is a 400.
- **FR-013**: Submitting MUST interrupt the routed character through the existing one-shot interrupt seam; the running action always completes.
- **FR-014**: The routed character's next pass MUST attempt the oldest craft order first, before its normal job work, through the existing manual lane priority, and MUST NOT invent a new priority ladder.
- **FR-015**: When the bank covers the materials, the pass MUST craft the requested quantity at the recipe's workshop, bank the product and mark the order DONE with the quantity.
- **FR-016**: When materials are missing, the pass MUST queue the crew-producible shortfall on the shared work pool (`queueWork`, goal = the crafted item) and MUST NOT self-gather what it delegated; the order becomes WAITING and lists the queued materials in its detail.
- **FR-017**: A WAITING order MUST be retried on later passes and MUST become DONE once the materials are banked, without a new operator action.
- **FR-018**: An order whose recipe is unknown or whose skill level the routed character lacks MUST FAIL with a reason and queue nothing.
- **FR-019**: An order for an item the bank already holds in the requested quantity MUST complete without crafting.
- **FR-020**: A waiting order MUST never block other manual orders: it returns to the back of the lane.
- **FR-021**: `GET /commands/craft` MUST list the craft orders newest first with id, item, quantity, runner, state (`QUEUED`, `WAITING`, `RUNNING`, `DONE`, `FAILED`, `CANCELLED`), the queued materials, detail and timestamps; `DELETE /commands/manual/{id}` MUST cancel a queued or waiting order and release its open pool chunks (locked chunks finish first).
- **FR-022**: The manual order queue is in memory: a restart drops every craft order, and the pool's chunks expire on their own.

**Front-end (artifacts-front)**

- **FR-023**: The simulation form MUST display the loadout of its last result: slots with worn/overlay source, empty slots included, and potion stacks.
- **FR-024**: The form MUST offer a per-slot gear editor fed by the gear plan: worn item, equippable bank options, a per-slot reset and a reset-all; the resulting overlay is what the simulation request sends.
- **FR-025**: The form MUST offer one "Meilleur stuff de la banque" action that fills the overlay with the plan's best per slot; when the plan changes slots, the used-gear labels reflect it.
- **FR-026**: After a simulation with at least one loss, the form MUST offer an advisor action that calls the advisor with the same character, monster, gear overlay and seed, shows a loading state, then the ranked recommendations or the explicit no-winner/unsupported verdict, with the notes.
- **FR-027**: Each winning recommendation MUST show a "you could win if you got that" tooltip whose hover/tap window shows the recipe with required, banked and missing quantities; the best attempt MUST NOT show it.
- **FR-028**: Each recommendation item MUST offer a craft action that submits the craft order and shows its id and state, with a cancel control while it is queued or waiting.
- **FR-029**: The front end MUST NOT re-implement gear scoring or the slot list: it consumes the backend plan and the advisor's recipe data.
- **FR-030**: The front end MUST keep the existing French labels, remain usable at 320px width, and keep every existing simulation behaviour (runs, seed, logs, manual order form).
- **FR-031**: Every front-end failure (backend unreachable, invalid input, bank unknown) MUST be shown explicitly and leave the form usable.

### Key Entities *(include if data involved)*

- **Simulation loadout**: the resolved equipment slots (slot, code, name, source worn/overlay) and potion stacks (code, name, quantity) of one simulated battle batch.
- **Gear overlay**: slot wire name → item code, the operator's what-if equipment, shared by the simulation and the advisor.
- **Gear plan**: per slot, the worn item and the ranked equippable bank options with scores against a monster, plus the best strictly-better choice; stock-aware.
- **Advisor query**: the existing monster/character/set size/craftable-now/seed, extended with the gear overlay.
- **Advisor recipe line**: a material with code, name, required, banked and missing quantities, attached to a recommended item.
- **Craft order**: one manual order for one item code and quantity, the routed runner, a state (`QUEUED`, `WAITING`, `RUNNING`, `DONE`, `FAILED`, `CANCELLED`), the materials queued for it, a detail and timestamps.
- **Work chunk**: the existing shared-pool unit (item, quantity, requester, goal, lock, banked progress) that a craft order's shortfall feeds.
- **Simulation form state (front)**: character, monster, runs, seed, logs, gear overlay with labels, last result and advisor panel.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: For every simulation, the displayed loadout matches the request overlay plus the live snapshot for all occupied and empty slots (100%, contract-tested).
- **SC-002**: A losing simulation reaches an advisor answer in at most two interactions, and every recommendation that clears the gate is reproducible by re-simulating its loadout (within the advisor's existing sampling tolerance).
- **SC-003**: The best-gear plan fills all improving slots in one action in under 2 seconds on a typical bank, with zero battle simulations (it is pure scoring).
- **SC-004**: Zero gear scoring logic exists in TypeScript: every score shown comes from the backend (review check, one slot list in Kotlin).
- **SC-005**: A craft order's material shortfall appears in the shared pool in the same request when the bank is short, and the order reaches DONE without a second operator action in 100% of runs where the crew can produce the materials.
- **SC-006**: No craft order ever self-gathers a material it delegated (constitution VI), proven by test.
- **SC-007**: `./mvnw test`, `npm run lint` and `npm run build` are green; the existing simulation, advisor and command contracts stay compatible (additive fields only).
- **SC-008**: The full flow (lose → advise → best gear → craft) is walkable at 390×844 with no horizontal scrolling and no dead end.

## Assumptions

- **Two repositories**: the backend is this `artifacts-client` project; the front end is the sibling `artifacts-front` Next.js app. The SDD artifacts live here, as they did for feature 002.
- **"Crafting bus" = the shared work pool** (`InterCharacterBus`): a craft order delegates its missing materials to it; the item itself is crafted by the routed character, never by the bus.
- **The advisor stays advisory**: it never crafts, equips or buys. Crafting is a separate explicit command, executed by the crew's manual lane.
- **One order per item**: a recommended set is queued item by item; there is no atomic multi-item craft.
- **The craft queue is in memory**, like every manual order (roadmap #12): it does not survive a restart.
- **The advisor's 100%/30-battle gate and the simulator's mechanics are unchanged**; this feature only exposes them.
- **The item catalog and bank cache are the sources** for names and availability; a failed bank read degrades (unknown), never blocks.
- **No authentication changes**: the new endpoints sit behind the deployment's reverse proxy like the report API.
- **No new dependency** is needed in either repository; the front end's verification is `npm run lint`, `npm run build` and the quickstart scenarios (its Playwright harness, if feature 002 lands it, can automate them later).
- **Feature 002 is independent**: its navigation rework may land before or after this one; the simulation form keeps its behaviour wherever it moves.
- **French interface labels are kept** ("Meilleur stuff de la banque", "Faire fabriquer", "Tu pourrais gagner avec ça").
