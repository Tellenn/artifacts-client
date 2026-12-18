# Feature Specification: Alchemist crafts potions instead of over-gathering

**Feature Branch**: `n/a` (no branch hook configured; feature directory `specs/009-alchemist-stock-aware`)

**Created**: 2026-12-18

**Status**: Draft

**Input**: User description: "I think the 008 was misunderstood, I think the current cap if working fine, it's juste a bug that Aerith is over gathering sunflower, I want her to craft potions"

## Clarifications

### Session 2026-12-18

- Q: Should the fix apply only to the alchemist, or to every gatherer on the crew? → A: Alchemist only.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Brew from the bank instead of harvesting (Priority: P1)

As the crew operator, when a potion kind needs restocking and the bank can pay its recipe, Aerith brews it. She never spends a pass harvesting sunflowers while a potion she could brew is waiting.

**Why this priority**: this is the complaint itself: 7000 sunflowers sit in the bank, and she keeps harvesting more instead of turning them into potions.

**Independent Test**: seed the bank with 7000 sunflowers and put one potion kind under half its target whose recipe uses sunflower; run the pass and confirm a brew action happened and no harvest action at the sunflower field did.

**Acceptance Scenarios**:

1. **Given** a potion kind under its target and banked materials covering its recipe, **When** the pass runs, **Then** she brews it and performs no gathering.
2. **Given** the same potion but its recipe needs a material the bank lacks, **When** the pass runs, **Then** that shortfall is acquired through the normal material ladder (delegate to the crew, then gather or buy that material) - never by idle sunflower harvesting.
3. **Given** a brew landed, **When** the pass ends, **Then** no gathering action ran in it.

---

### User Story 2 - The sunflower surplus is spent on alchemy, not grown (Priority: P1)

As the crew operator, when every reserve is at target, I want her alchemy leveling to prefer recipes the bank can already pay - especially ones that consume the abundant sunflower - over harvesting more sunflowers.

**Why this priority**: with all reserves full, the reserve policy rightly does nothing; the remaining pass choice is what keeps the pile growing. Spending the surplus is the other half of the operator's request.

**Independent Test**: put every reserve at target, make alchemy her lowest trade, bank 7000 sunflowers and enough of a sunflower-based alchemy recipe's other materials; run the pass and confirm she crafts from the bank instead of harvesting.

**Acceptance Scenarios**:

1. **Given** every reserve at target and a bank-paid alchemy leveling recipe, **When** the pass runs, **Then** she crafts it instead of harvesting.
2. **Given** two otherwise equivalent leveling recipes, one paid by banked materials and one needing fresh acquisition, **When** she chooses, **Then** the banked one wins.
3. **Given** nothing bank-consuming to do, **When** the pass runs, **Then** she does other legitimate work (serve a crew chunk, fish for the food reserve) or idles - she does not harvest a material the bank already holds far beyond what her craftable recipes could consume.

---

### User Story 3 - The bug stays fixed and visible (Priority: P2)

As the crew operator, a bug fix in this project lands logged and pinned: an entry in the bug log with the symptom, root cause and fix, plus a regression test that would have caught it. Her objective line also says what she is doing, so I can see a brew rather than a harvest.

**Why this priority**: without the pin the over-gathering returns silently; without the label I cannot tell a fix from a coincidence.

**Independent Test**: run the regression test against the pre-fix behavior (it fails) and against the fix (it passes); read the bug log entry; read the objective line during a brew pass.

**Acceptance Scenarios**:

1. **Given** the delivered fix, **Then** the regression test reproduces the operator's scenario and fails on the old pass choice.
2. **Given** the delivered fix, **Then** `docs/bugs.md` holds one entry with the symptom, root cause and fix.
3. **Given** a brewing or crafting pass, **Then** the objective line names it ("Je brasse ...", "Je prépare ...").

---

### Edge Cases

- **Every potion at target**: no brew runs; the surplus is spent through leveling crafts, never through more harvesting.
- **Bank stock unreadable**: she never gathers on a guess; bank-consuming work or other work runs instead, and the next pass retries.
- **A genuine shortfall**: a material a needed recipe lacks is still acquired (delegated, gathered or bought) - the fix must not stop real production.
- **A locked crew chunk for sunflower**: it is finished and banked, but no new sunflower chunk is claimed while the bank holds far more than the need.
- **Manual order**: a manual gather or craft order still runs, this rule or not.
- **A recipe only payable once**: the pass ends after the craft; the next pass re-plans.
- **Other gatherers**: the miner and the woodworker are unchanged; this fix is about Aerith.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: When a potion kind is under its target and the bank can pay its recipe, the alchemist's pass MUST brew it and MUST NOT gather in the same pass.
- **FR-002**: When every reserve is at target, the pass MUST prefer a craft the bank can pay (a leveling recipe of her lowest trade, a cook of banked ingredients) over any gathering.
- **FR-003**: Among otherwise equivalent recipes, one whose materials are already banked MUST rank before one that needs fresh acquisition.
- **FR-004**: The alchemist MUST NOT gather a material whose bank stock exceeds what her craftable recipes could consume; the operator's 7000 sunflowers are far beyond that. Gathering serves a genuine shortfall only.
- **FR-005**: A genuine shortfall (a material a needed recipe lacks) MUST still be acquired through the normal ladder (delegate to the crew, then gather or merchant-buy) - the fix must not block real production.
- **FR-006**: The fix MUST NOT change the potion/food reserve targets or their restock triggers; the current reserve policy is declared correct by the operator.
- **FR-007**: The fix MUST ship with a `docs/bugs.md` entry (symptom, root cause, fix) and a regression test that fails on the old behavior and passes on the fix.
- **FR-008**: If the bank stock cannot be read, she MUST NOT gather autonomously.
- **FR-009**: A manual order MUST still override every automatic rule of this feature.
- **FR-010**: The objective line MUST name the brew or craft when one runs, so the operator sees the choice.

### Key Entities *(include if feature involves data)*

- **Banked material stock**: the shared bank's quantity per item, read from the local bank state.
- **Potion reserve target**: the per-kind stock level and half-target trigger that decide when a potion is brewed - unchanged by this feature.
- **Bank-paid recipe**: a recipe whose every material unit the bank already holds, opposed to one with a shortfall.
- **Regression scenario**: the operator's case - 7000 sunflowers banked, a brewable potion (or a bank-paid leveling recipe) available - pinned by a test.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: With 7000 sunflowers banked and a potion under target, 100% of passes run the brew and 0 sunflower harvests occur.
- **SC-002**: With every reserve at target and a bank-paid alchemy recipe available, 0 sunflower harvests occur across 100 consecutive passes.
- **SC-003**: 0 changes to the reserve targets or restock triggers: the cap policy is untouched.
- **SC-004**: The regression test fails on the pre-fix pass choice and passes with the fix.
- **SC-005**: 100% of gathering passes have a genuine bank shortfall for the gathered material (its stock is below what her craftable recipes need).

## Assumptions

- **The "current cap" is the potion/food reserve policy**: the operator says it works; this feature leaves it alone and fixes the pass choice around it.
- **The bug is in Aerith's pass decision, not in the reserve policy**: the fix is about which activity the pass picks, not about redefining targets.
- **Only the alchemist**: the miner and the woodworker keep their behaviour (clarified 2026-12-18).
- **The bank state is the stock source**: it is exact and local, so "the bank already holds it" is decided on the shared bank, not the bag.
- **7000 is the operator's example of an abundant stock**, not a magic constant for the rule; the rule is "more than her craftable recipes could consume".
- **The reserve targets stay as they are**: "useful potions" means what the existing policy already stocks.
