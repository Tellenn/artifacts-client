# Feature Specification: Combat Craft Advisor

**Feature Branch**: `001-combat-craft-advisor`

**Created**: 2026-12-18

**Status**: Draft

**Input**: User description: "I want to have a tool to help me get what item I could craft to win against a monster. It can be one thing, or multiples"

## Clarifications

### Session 2026-12-18

- Q: Among craftable options that clear the win gate, what should rank first? → A: Smallest winning set first, then fewest mean turns, then material availability.
- Q: Which craftable item types may the advisor propose? → A: Equipment and consumables (gear slots plus potion/food stacks).
- Q: Which encounters must the advisor cover in this version? → A: Solo 1v1 only; group bosses and raids are reported unsupported.

### Revision 2026-12-18

- Q: Should the pool be limited to what the crew can craft? → A: No.
  FR-003's craftable-only pool is superseded: the pool is the whole usable
  item catalog the character does not already own, sampled across each slot
  group's ladder, and craftability is an annotation
  (`craftableNow`/`craftSkill`/`recipe`/`missingMaterials`).
- Q: Among winners, what ranks first? → A: The weakest winning set (smallest
  set, then lowest total item level), then fewest mean turns, then material
  availability: the cheapest thing that wins, not the strongest.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Best single craft against a monster (Priority: P1)

As the crew operator, I name a monster and ask what one item I should craft to beat it. The tool answers with the best craftable item, the slot it goes in, the simulated win rate and the mean turns to win, so I stop guessing which upgrade matters.

**Why this priority**: It is the smallest useful slice: one monster in, one ranked answer out. It delivers value on its own and is the foundation every later story builds on.

**Independent Test**: Run the tool for a monster with a known craftable upgrade, then re-simulate the recommended loadout independently: the claimed win rate must clear the standard gate and match the reported number within sampling tolerance.

**Acceptance Scenarios**:

1. **Given** a monster and a fighter loadout, **When** at least one craftable item clears the win gate, **Then** the tool returns a ranked list whose first entry names the item, its slot, the win rate and the mean turns to win.
2. **Given** a monster and a fighter loadout, **When** no craftable item clears the gate, **Then** the tool explicitly says so and reports the closest attempt with its win rate.
3. **Given** a monster that is already beatable with the current loadout, **When** I ask for a craft, **Then** the tool says it is already winnable and only lists upgrades that improve the outcome.
4. **Given** an unknown monster code, **When** I ask, **Then** the tool fails with a clear "unknown monster" message and no recommendation.

---

### User Story 2 - Craft a combination when one item is not enough (Priority: P2)

As the crew operator, when no single item wins the fight, I want the tool to try small combinations (a weapon plus a potion, two gear pieces, a stack of consumables) and tell me the smallest set that wins. "It can be one thing, or multiples" is the whole point of this story.

**Why this priority**: It unlocks fights no single craft can win, but it costs more search time, so it comes after the single-item answer exists.

**Independent Test**: Find a monster where no single craftable item clears the gate but a pair does; the tool must return that pair, and re-simulating the pair must clear the gate.

**Acceptance Scenarios**:

1. **Given** a monster and a loadout, **When** only a pair of items clears the gate, **Then** the tool returns the pair, labelled as a set, with the combined win rate and each item's slot.
2. **Given** a candidate set, **When** two items compete for the same equipment slot, **Then** the set is never proposed.
3. **Given** a consumable, **When** it is part of a set, **Then** the recommendation names a stack size, not a single unit, and never proposes two stacks of the same consumable.
4. **Given** a bounded search, **When** the candidate space is truncated, **Then** the report states how many candidates were evaluated and that the result is a bounded best, not a proof.

---

### User Story 3 - Only recommend what the crew can really craft (Priority: P3)

As the crew operator, I want each recommendation annotated with whether I can craft it right now from the bank, or what materials are missing, so an answer never sends me after an item I cannot produce.

**Why this priority**: It turns a theoretical answer into an actionable one, but the P1/P2 answers are already useful without it.

**Independent Test**: Query an item the crew has no recipe for and one whose materials are absent from the bank: neither may appear as craftable-now, and the second must list its missing materials.

**Acceptance Scenarios**:

1. **Given** an item whose recipe the crew does not know or whose skill level is too low, **When** searching, **Then** it is never recommended.
2. **Given** a recommended item whose materials are all in the bank, **When** the report is produced, **Then** it is marked "craftable now".
3. **Given** a recommended item missing materials, **When** the report is produced, **Then** the missing materials and quantities are listed and the item is marked "needs acquisition".
4. **Given** an item already owned in the bank or worn, **When** searching, **Then** it is not proposed as something to craft.

---

### Edge Cases

- The monster is a boss or raid boss that needs a group: v1 covers solo fights only, so the tool reports the encounter as unsupported instead of pretending a 1v1 result.
- The monster cannot be fought at all (non-monster content code): clear error, no answer.
- The item catalog has no recipe for any candidate: the tool reports "nothing craftable" rather than an empty list.
- The character cannot equip a craftable item (level or requirement): it is excluded, not recommended.
- Several candidates tie on set size, turns and availability: the order is deterministic (item code).
- The gate is 100%: a candidate with a single loss in 30 battles is out. The report shows wins/battles next to the rate so the operator knows 30/30 is a sample, not proof of a guaranteed win.
- The bank read is unavailable: the tool still ranks by combat value but marks craftability as unknown for every entry.
- A consumable stack is partially available: the tool proposes the largest stack the crew can produce.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Users MUST be able to submit a query naming a monster, an optional crew member (default: the fighter), an optional maximum set size, and an optional "craftable now only" flag.
- **FR-002**: The system MUST resolve the monster against the game catalog and MUST reject unknown or non-fightable codes with a clear message.
- **FR-003**: The system MUST build its candidate pool only from items the crew can craft (recipe known, craft skill level sufficient) and the character can use (equipment slot exists and equip requirement met, or a consumable stack the character can carry).
- **FR-004**: The system MUST evaluate each candidate against the character's current loadout as a baseline, replacing only the slot the candidate occupies.
- **FR-005**: The system MUST evaluate single candidates first and then combinations up to the requested maximum set size (default 2), never combining two items for the same slot and never two stacks of the same consumable.
- **FR-006**: The system MUST classify a candidate as winning only when every simulated battle is won (100% wins over 30 battles), a deliberately stricter gate than the crew's ≥90% runtime gate so the advisor never recommends a craft that merely might win.
- **FR-007**: The system MUST rank winning candidates by smallest set size first (one item beats a pair that clears the same gate), then mean turns to win, then material availability, and MUST return the top results in a bounded list.
- **FR-008**: Each recommendation MUST report: the item or set, the slot(s) or consumable stack size, the win rate, the mean turns to win, and a craftability annotation (craftable now, or the missing materials with quantities).
- **FR-009**: When no candidate clears the gate, the system MUST say so explicitly and MUST report the best attempt with its win rate.
- **FR-010**: When the current loadout already clears the gate, the system MUST say the monster is already winnable and MUST only list upgrades that improve the outcome.
- **FR-011**: The system MUST be advisory only: it never crafts, equips, buys, moves or fights, and never mutates the character or the bank.
- **FR-012**: The system MUST produce a deterministic report for the same query and seed, and MUST allow a seed to be supplied for reproducibility.
- **FR-013**: The system MUST state the search bounds it applied (candidate count evaluated, set size, truncation) so a result is never mistaken for an exhaustive proof.
- **FR-014**: The system MUST report unsupported encounters (group-only bosses and raids) as unsupported rather than evaluating them as a solo fight.

### Key Entities *(include if data involved)*

- **Advisor query**: the monster, the crew member, the maximum set size, the craftable-now flag and the seed.
- **Monster**: the catalog entry the fight is simulated against (identity, level, combat stats, resistances).
- **Crew member**: the character whose live state is the baseline (level, equipment slots, carried consumables, skill levels).
- **Craftable item**: an item the crew can produce, with its type/slot, equip requirement, combat effects and recipe.
- **Recipe and materials**: the item's production inputs; combined with bank stock they decide "craftable now" versus "needs acquisition".
- **Bank stock**: the crew's shared items, used only to annotate availability.
- **Candidate outcome**: the simulated result of one item or set (win rate, mean turns, survival) against the monster.
- **Recommendation report**: the ranked list, the best attempt when nothing wins, the craftability annotations and the search bounds.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: For every monster in a pinned test sample where at least one craftable option clears the gate, the tool returns at least one winning recommendation (100% of such cases).
- **SC-002**: Every reported win rate is reproducible by an independent simulation of the same loadout within 5 percentage points, or exactly when the same seed is reused.
- **SC-003**: Zero recommendations contain an item the crew cannot craft or the character cannot equip, across the pinned sample.
- **SC-004**: An operator gets a single-item answer for a full equipment catalog in under 60 seconds, and a combination answer (set size 2) in under 5 minutes.
- **SC-005**: Identical queries with the same seed produce identical reports (100% determinism).
- **SC-006**: Every query that finds no winning option returns an explicit verdict plus the best attempt; no query ends silently.
- **SC-007**: The operator can tell, for every recommendation, whether it is craftable right now without opening another tool.

## Assumptions

- **Solo scope v1**: "win against a monster" means a 1v1 fight with the fighter. Bosses and raids that need a group are reported as unsupported; group fights are separate roadmap chapters.
- **"Craft" means the crew's own production** (the crafter's and the alchemist's recipes), not merchant purchases or Grand Exchange trades.
- **"Item" covers equipment and consumables**: potions and food are craftable and change a fight's outcome, so they are candidates; an equipped or carried stack is a finite resource.
- **The advisor is stricter than the runtime**: the crew fights at ≥90% over 30 battles, the advisor recommends only at 100% over 30 battles. The stricter gate is the point (a recommendation should be a sure thing), and a 30/30 sample still carries uncertainty that the report makes visible.
- **Baseline is the live state**: the character's current equipment and the cached bank state are the starting point; the advisor proposes deltas on top of them.
- **Advisory, not autonomous**: the operator decides and the existing manual lane executes; the advisor performs no game action.
- **Existing capabilities are reused**: the item catalog, recipe data, world/craft knowledge, bank cache and local battle simulator already exist in the project.
- **Search is bounded by design**: combinations are limited to a small set size so the answer stays fast; the report always states the bound.
