# Feature Specification: Artifact-aware gearer

**Feature Branch**: `n/a` (no branch hook configured; feature directory `specs/004-artifact-aware-gearer`)

**Created**: 2026-12-18

**Status**: Draft

**Input**: User description: "The gearer doesn't seem to take into account artifacts ? They are unique per slot (can't equip the same twice). We need to take it into account to be able to get more widsom easily at the begining (and later for powerful artifacts)"

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Wisdom artifacts dress the crew (Priority: P1)

As the crew operator, when a character starts a wisdom task (crafting, gathering, cooking, manual task), the gearer also fills its three artifact slots with the best wisdom artifacts the shared bank holds, so the whole crew earns XP faster from the very beginning.

**Why this priority**: Wisdom multiplies every craft and gather XP (`1 + wisdom × 0.001`). Artifacts are pure stat pieces that currently sit unused in the bank while the crew grinds without them; wearing them is the cheapest early-game wisdom the crew can get.

**Independent Test**: Stock the bank with two distinct wisdom artifacts, leave the character's artifact slots empty, run a wisdom pass: both artifacts are withdrawn, equipped in two artifact slots and the character's wisdom rises by their sum. Repeat with two copies of the same artifact: only one is equipped.

**Acceptance Scenarios**:

1. **Given** distinct wisdom artifacts in the bank and empty artifact slots, **When** a wisdom pass gears the character, **Then** the best artifacts are withdrawn, equipped into artifact slots and the character's wisdom rises by their total.
2. **Given** three copies of the same artifact and three empty artifact slots, **When** the gearer runs, **Then** exactly one copy is equipped and the other two stay in the bank.
3. **Given** artifact X already worn in one artifact slot and another copy of X in the bank, **When** the gearer runs, **Then** X is never equipped into another artifact slot.
4. **Given** two distinct artifacts and three artifact slots, **When** the gearer runs, **Then** both are equipped once each and the third slot keeps what it wears (or stays empty).
5. **Given** a banked artifact that does not beat the worn one in a slot, **When** the gearer runs, **Then** that slot is left untouched (ties keep the worn gear, no churn).
6. **Given** a banked artifact above the character's level, **When** the gearer runs, **Then** it is skipped.
7. **Given** no artifact improves the loadout, **When** the gearer runs, **Then** it is a full no-op: no bank trip, no equip call, just the cheap re-check.
8. **Given** artifacts are equipped, **Then** the log names each artifact and its slot, like every other piece of gear.

---

### User Story 2 - The fighter weighs artifacts through the simulator (Priority: P1)

As the crew operator, when the fighter gears up for a task monster, a group-up or a raid, its artifact slots are part of both candidate sets: the wisdom set and the combat set. The simulator still arbitrates, so an artifact is only worn when it keeps the fight fast and safe.

**Why this priority**: Artifacts are the "powerful artifacts" slot of the game: a fighter that ignores them leaves damage or wisdom on the table, and a naive wisdom pick could make fights slower. The gate exists for exactly this decision.

**Independent Test**: Stock a wisdom artifact and a combat artifact, gear the fighter against a weak monster: both sets are simulated, the chosen artifact set appears in the equip request, and the win rate stays at or above the floor. With a monster where the wisdom artifact loses, the combat artifact is kept.

**Acceptance Scenarios**:

1. **Given** banked artifacts, **When** the fighter gears for a monster, **Then** both the wisdom set and the combat set include artifact slots, scored like the other slots (wisdom, or combat value against that monster).
2. **Given** the wisdom artifact set, **When** it is simulated, **Then** it is accepted only when win rate is at or above the floor and mean turns to win do not increase; otherwise the combat set wins.
3. **Given** the combat-only path (raids, roaming combat), **When** the character gears, **Then** artifacts are included and scored for combat, never for wisdom alone.
4. **Given** the wisdom set and the combat set are identical, **Then** no simulation runs (the existing shortcut still holds).
5. **Given** any artifact selection, **Then** the same artifact is never proposed twice across the three artifact slots of one character.

---

### User Story 3 - Every gear surface agrees on artifact uniqueness (Priority: P2)

As the crew operator, the read-only gear plan I see from the front end and the advisor's proposed sets obey the same uniqueness rule as the gearer: a bank with two copies of an artifact never shows it twice, and a proposed set never contains it twice.

**Why this priority**: The front end is how I understand what the crew will do. A plan that shows the same artifact in two slots contradicts the game and the gearer; fixing it is small but keeps the surfaces honest.

**Independent Test**: Ask the gear plan for a character whose bank holds two copies of one artifact: only one artifact slot proposes it. Ask the advisor with the same artifact craftable: no proposed set contains it twice.

**Acceptance Scenarios**:

1. **Given** two copies of one artifact in the bank, **When** the gear plan answers, **Then** at most one artifact slot lists it as best.
2. **Given** a craftable artifact, **When** the advisor proposes sets, **Then** no set contains the same artifact twice.
3. **Given** the bank read fails, **Then** the gear plan still shows worn artifacts and reports the bank as unknown, as today.

---

### Edge Cases

- Three empty artifact slots and one artifact with quantity 3 in the bank: one equip, and the remaining stock must not be withdrawn.
- An artifact is worn and a second copy is banked: the worn one counts as taken even if the slot is not the one being dressed first.
- The same artifact scores highest for wisdom and for combat: it is still one item, assigned to one slot.
- Two artifact slots worn, one empty, and the bank holds the worn code plus a better one: only the better, unused artifact fills the empty slot.
- An artifact with no useful effect for the goal (wisdom 0 for wisdom, combat 0 for combat) never replaces a positive worn piece.
- A bank artifact with a lower score than the worn one: no swap, no bank trip.
- The bank holds fewer artifacts than free slots: the remaining slots keep their worn artifact or stay empty.
- Replaced artifacts land in the inventory after the equip call: they are banked in the same trip.
- Level requirement: an artifact the character cannot equip is invisible to the choice, even if it is the only one.
- The equip request carries several artifacts plus other gear at once: it stays one call with one entry per slot.
- Bank read failure during a gear pass: the pass stops safely without a partial equip, as today.

## Requirements *(mandatory)*

### Functional Requirements

**Artifact slots in the gearer**

- **FR-001**: The gearer MUST treat the three artifact slots as gear slots in every dressing path: wisdom gear, fight gear and combat-only gear.
- **FR-002**: Artifacts MUST be scored with the same effect model as other gear: total wisdom for the wisdom goal, combat value against the target monster for combat goals.
- **FR-003**: An artifact above the character's level MUST NOT be equipped.
- **FR-004**: A slot MUST keep its worn artifact unless a bank artifact scores strictly higher (ties keep the worn piece).

**Uniqueness**

- **FR-005**: The same artifact code MUST NEVER be assigned to two artifact slots of one character, regardless of bank stock.
- **FR-006**: Artifacts already worn in any artifact slot MUST count as taken; a second copy MUST NOT be withdrawn or equipped.
- **FR-007**: When several distinct artifacts compete for fewer slots, the highest-scoring ones MUST be assigned first, each at most once.
- **FR-008**: The withdraw request MUST contain at most one unit of each artifact code.

**Fighter decision**

- **FR-009**: The fighter's wisdom and combat candidate sets MUST both include artifacts, and the final choice MUST remain subject to the simulator gate (win-rate floor and mean turns to win).
- **FR-010**: The combat-only path (raids, roaming combat) MUST include artifacts and MUST score them for combat.

**Surfaces**

- **FR-011**: The read-only gear plan MUST NOT list the same artifact as best for two slots.
- **FR-012**: The advisor's proposed sets MUST NOT contain the same artifact twice.

**Safety and observability**

- **FR-013**: When no artifact improves the worn loadout, the gearer MUST be a full no-op (no bank trip, no equip call).
- **FR-014**: Every equip trip MUST bank the replaced artifacts in the same trip.
- **FR-015**: The gearer MUST log each equipped artifact with its slot, like every other piece of gear.

### Key Entities *(include if feature involves data)*

- **Artifact**: a catalog item of type `artifact` with a level requirement and effects (wisdom, combat stats). Equippable in the artifact slots.
- **Artifact slot set**: the three slots `artifact1`, `artifact2`, `artifact3`; each holds at most one artifact and all three must be different.
- **Bank stock**: item code → available quantity. A quantity above one never authorizes a second copy on the same character.
- **Gear goal**: wisdom or combat; decides how items are scored.
- **Character loadout**: the item code worn in each equipment slot, artifacts included.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: With three distinct wisdom artifacts banked, the next wisdom pass wears all three (when each beats the worn piece) and the character's wisdom rises by exactly their sum.
- **SC-002**: In any run, zero characters wear the same artifact code in two slots, including when the bank holds several copies.
- **SC-003**: The wisdom XP multiplier (`1 + wisdom × 0.001`) improves by the equipped artifacts' total wisdom (e.g. +2% for 20 wisdom).
- **SC-004**: No extra bank trip or equip call happens when no artifact improves the loadout.
- **SC-005**: The fighter's artifact choice never drops the simulated win rate below the gate or increases mean turns to win.
- **SC-006**: Every gear-plan answer lists an artifact in at most one slot, and every advisor set contains each artifact at most once.

## Assumptions

- Official documentation states artifacts are special equipment with three slots, "each must be a different artifact"; uniqueness is therefore per character across artifact slots, not per bank stock.
- The shared bank is the source: the crew wears artifacts it already owns. Acquiring, crafting or buying artifacts is out of scope.
- Artifacts are ordinary catalog items with a level requirement and effects. Equip conditions beyond item level are handled exactly as for other gear today (level only).
- Only artifacts are unique: rings may still fill both ring slots from two banked copies, and utility slots, bags and runes remain outside the gearer's choices.
- Wisdom affects both crafting and gathering XP, as already modeled.
- The existing no-churn rule, single bank trip per gear pass and post-equip banking stay unchanged.
- The simulator is the arbiter of fighter gear, as the constitution requires; the advisor and the gear plan are read-only surfaces.
