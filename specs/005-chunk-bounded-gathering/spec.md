# Feature Specification: Chunk-bounded gathering

**Feature Branch**: `n/a` (no branch hook configured; feature directory `specs/005-chunk-bounded-gathering`)

**Created**: 2026-12-18

**Status**: Draft

**Input**: User description:

> I'm seeing Renoir saying : "Je récolte iron_or pour Renoir 0/17) but he mined 41 iron_ore already, shouldn't he stop ?"

## Clarifications

### Session 2026-12-18

- Q: When a character already carries units of the chunk's item gathered before it claimed the chunk, do they count toward the remaining need? → A: Yes — every carried unit of the item counts (cap = quantity − banked − carried), whatever need gathered it.
- Q: For a chunk of a crafted item served by gathering and crafting, does the cap limit the crafts? → A: Yes — the crafts are capped at the chunk's remaining product units; surplus raw materials are banked at the end of the pass.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - A gatherer stops at the need, not at the bag (Priority: P1)

As the crew operator, when a character serves a shared work chunk of N units, it
gathers (or produces) only what the chunk still needs, then banks and completes
the chunk. It no longer fills its whole bag for a small remainder.

**Why this priority**: a 17-unit need should cost about 17 units of work, not a
whole bag. The surplus delays every other queued need, occupies the bag and
makes the character look stuck on one chunk while the crew waits.

**Independent Test**: queue a 17-unit chunk of a gatherable item, give the
character an empty bag whose capacity is far above 17 and run the gather pass:
it gathers 17 units (at most one gather action over), banks them and the chunk
disappears from the pool. Before the change it gathered up to the bag's unload
threshold.

**Acceptance Scenarios**:

1. **Given** a locked chunk needing 17 units and an empty 110-unit bag, **When** the pass serves it, **Then** gathering stops as soon as 17 units are carried and the chunk completes at the bank.
2. **Given** the character already carries 10 units of the chunk's item, **When** it serves the same 17-unit chunk, **Then** it gathers only 7 more.
3. **Given** the character carries at least 17 units already, **When** it serves the chunk, **Then** it gathers nothing, banks the units and completes the chunk.
4. **Given** a chunk of 80 units and a 100-unit bag, **When** the pass serves it, **Then** the existing unload-threshold behavior still applies (it gathers to the threshold, banks, and the chunk may span passes).
5. **Given** the bag fills with other items before the need is met, **When** the pass ends, **Then** the units gathered so far are banked and reported, and the next pass continues the same chunk.

---

### User Story 2 - The progress label shows the live work (Priority: P1)

As the crew operator watching the report, the objective label of a served chunk
shows the units already secured for it (banked plus carried), against the chunk
quantity, capped at that quantity: `Je récolte iron_ore pour Renoir (17/17)`,
never a stale `(0/17)` while the ore sits in the bag, and never `(41/17)`.

**Why this priority**: the label is the operator's only window into the pool; a
banked-only progress reads as "stuck at 0" for a whole pass and hides real work.

**Independent Test**: lock a 17-unit chunk, put 10 units in the character's bag
and read the objective: the label shows 10/17; after gathering 7 more, 17/17;
after banking, the chunk is gone.

**Acceptance Scenarios**:

1. **Given** a locked 17-unit chunk and 41 carried units, **When** the objective is read, **Then** the label reads 17/17 (capped), not 0/17 nor 41/17.
2. **Given** 10 banked and 5 carried units, **Then** the label reads 15/17.
3. **Given** an idle character, **Then** the label stays `Au repos`.
4. **Given** another character withdraws the same item from the bank mid-pass, **Then** the served chunk's progress neither resets nor stalls.

---

### Edge Cases

- **One action yields more than the need**: the overshoot is accepted; the chunk completes at the next bank and the surplus stays in the shared bank.
- **Carried stack shared with another need**: carried units count toward the served chunk; the surplus is banked and the requester's next reconcile sees it.
- **Chunk released, dropped, expired or completed elsewhere mid-pass**: reporting is a no-op, the pass still ends banked, nothing fails.
- **Monster-drop chunk**: the fighter path is unchanged.
- **Chunk served through a craft spec** (the chunk's item is the pass's product): the crafts are capped at the remaining product units and the surplus raw materials are banked at the end of the pass.
- **Bag capacity below the need**: the existing multi-pass behavior stands (bank at the unload threshold, keep the lock, continue next pass).
- **Character cannot gather the item (skill too low)**: unchanged, the chunk stays OPEN for someone able.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: While serving a claimed chunk, the units of the chunk's item produced in the pass MUST be capped at the chunk's remaining need (quantity − banked progress − units already carried).
- **FR-002**: Units of the chunk's item already carried MUST count toward that remaining need before any new work is started, regardless of when or for which need they were gathered.
- **FR-003**: When the carried units already meet the remaining need, the pass MUST skip gathering and go straight to banking and reporting, completing the chunk.
- **FR-004**: The cap MUST be re-checked between game actions; a single action that overshoots is allowed, and the overshoot MUST NOT be reported as chunk progress beyond the chunk quantity.
- **FR-005**: The objective label of a locked chunk MUST show min(quantity, banked + carried) / quantity.
- **FR-006**: Chunk delivery MUST be attributed from the serving character's own action results, so a concurrent bank withdrawal of the same item by another character cannot make the progress stall or reset.
- **FR-007**: A chunk whose need exceeds one bag MUST still span several passes: bank at the unload threshold, keep the lock, continue next pass.
- **FR-008**: A chunk released, dropped, expired or completed elsewhere mid-pass MUST cause no failure: the report is a no-op and the pass ends banked.
- **FR-009**: The behavior MUST hold for raw-resource chunks and for chunks served through a craft spec: for the latter, the cap applies to the chunk's (produced) item, so the crafts are limited to the remaining product units and the surplus raw materials are banked at the end of the pass.

### Key Entities

- **Work chunk**: a crew material need; carries its requester, item, quantity, banked progress, claimant and state (open or locked).
- **Bag**: what a character carries, in item units; the source of the "already mined" count.
- **Objective label**: the short per-character text rendered by the report front; kind, label and update time.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: For an empty bag and a chunk of N units with a bag capacity greater than N, at most N + (one gather action's yield − 1) units are gathered before the bank trip, instead of a whole bag.
- **SC-002**: Zero occurrences of a label showing 0/N while the character carries at least N units of the chunk's item.
- **SC-003**: The label never exceeds N/N.
- **SC-004**: In 100% of runs, a chunk already covered by carried units completes with zero gather actions.
- **SC-005**: Chunks larger than one bag still complete across passes (no regression).
- **SC-006**: A concurrent withdrawal of the same item by another character never prevents the served chunk from completing on its first bank (zero stalled chunks in that scenario).

## Assumptions

- The reported `iron_or` is read as `iron_ore`, the item code the game uses; the display may truncate it.
- The chunk quantity is the requester's remaining need at queue time, and the serving character's skill covers the item.
- The game can yield several units per gather action; the cap is enforced between actions, so one action of overshoot is acceptable.
- Over-delivered units are not lost: they stay in the shared bank and the requester's next reconcile sees them.
- Live progress is an estimate computed at read time from the bag and the pool; it is not persisted.
- This is a bug fix: per project policy it will be logged in `docs/bugs.md` and pinned by a regression test.
