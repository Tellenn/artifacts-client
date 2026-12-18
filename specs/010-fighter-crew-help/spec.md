# Feature Specification: Fighter helps the crew mid-task

**Feature Branch**: `n/a` (no branch hook configured; feature directory `specs/010-fighter-crew-help`)

**Created**: 2026-12-18

**Status**: Draft

**Input**: User description: "Cloud is sometime doing tasks when he could help the crafter, when he sees that he can help, he should prioritize helping, event in the middle of a task. Can we make changes so that Cloud doesn't ignore the crafter for long ?"

## Clarifications

### Session 2026-12-18

- Q: When the task's kills are already done (only the reward trip remains), does Cloud yield to crew work? → A: No - he finishes the task first (collect the reward, bank), then helps; he still yields while any fight remains.
- Q: Whose crew work counts as help? → A: Any crew member's combat chunk, not only the crafter's (the pool is shared; Cloud is the crew's only combat supplier).

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Cloud yields to crew work in the middle of a task (Priority: P1)

As the crew operator, when the crafter is waiting on a material only Cloud can produce (a monster drop), Cloud leaves his task at the next safe point, serves the need, and then goes back to the same task. He does not stay on the task for the rest of the pass while the crafter waits.

**Why this priority**: the crafter's craft is blocked until the material lands. Cloud's task is repeatable and its progress survives on the game server, so a short detour costs little and unblocks the whole crew. This is the complaint itself.

**Independent Test**: start a fighter task pass with fights remaining, queue a monster-drop work chunk mid-pass, and observe that the task pass unwinds after at most one completed action; the next pass serves the chunk and reports progress; the following pass resumes the same task with no task coin spent and no redraw.

**Acceptance Scenarios**:

1. **Given** Cloud is mid-task (walking, fighting or resting) and a servable monster-drop chunk appears, **When** the current action completes, **Then** the task pass unwinds and the next pass serves the chunk before the task.
2. **Given** Cloud is mid-task and no servable chunk exists, **Then** he keeps working the task normally, with no added unwind.
3. **Given** a chunk appeared and was claimed, completed or expired before Cloud's next pass, **Then** he serves nothing and resumes the task without failing.
4. **Given** Cloud served the chunk, **Then** the next task pass resumes the same task with its progress kept; no task coin is spent and no redraw happens.
5. **Given** the task's kills are already done (only the trip to the master and the reward remain), **Then** Cloud finishes and collects the task before helping; the yield rule applies while any fight remains.
6. **Given** Cloud is already serving a chunk, **Then** the in-flight chunk is continued and no new yield decision displaces it.

---

### User Story 2 - The crafter's wait is bounded whatever the wake hint did (Priority: P1)

As the crew operator, Cloud notices the crafter's need even when the one-shot wake hint did not reach him - the chunk was queued while he already held another chunk, the hint was consumed by another activity, or no hint was set at all - so the crafter never waits a whole task pass because a hint was lost.

**Why this priority**: the hint is best-effort; the guarantee must come from Cloud looking at the shared work himself, otherwise the same complaint returns whenever the hint misses.

**Independent Test**: queue a monster-drop chunk with no wake hint (and again after consuming the hint with another activity) while Cloud runs a task: the yield still happens within one completed action.

**Acceptance Scenarios**:

1. **Given** a monster-drop chunk queued with no wake hint, **When** Cloud is mid-task, **Then** he still yields within one completed action.
2. **Given** the hint was consumed by another activity (event, group-up, manual order) that did not serve the chunk, **When** Cloud is back on his task, **Then** he still yields within one completed action.
3. **Given** the chunk is locked by another character, **Then** Cloud does not unwind: it is already covered.
4. **Given** Cloud already failed to serve this chunk's item, **Then** he does not unwind for it again before a restart.

---

### User Story 3 - Helping never costs the task or the crew's rules (Priority: P2)

As the crew operator, helping is a detour, never a reset: Cloud keeps his task, never claims work he cannot finish, and the crew's existing priority ladder still holds (manual order, raid, world event and group-up first).

**Why this priority**: an over-eager helper that cancels tasks, claims impossible chunks or preempts a raid would trade one problem for several.

**Independent Test**: with an unwinnable monster-drop chunk open, Cloud keeps his task; with a manual order queued, the order runs first; after a failed help, Cloud resumes the task without looping on the same chunk.

**Acceptance Scenarios**:

1. **Given** a chunk Cloud cannot serve (no winnable monster, skill too low), **Then** he neither claims it nor unwinds; the chunk stays open for someone able.
2. **Given** a higher-priority lane is active (manual order, raid, world event, group-up), **Then** it runs before the help, as today.
3. **Given** serving the chunk fails, **Then** he returns to the task and does not retry the same item until restart.
4. **Given** Cloud has no task, **Then** the pass serves the pool first as today, then draws a task.
5. **Given** the help pass ends, **Then** the next pass re-checks the pool once before resuming the task, and no immediate re-yield loop happens on the same chunk.

---

### Edge Cases

- **Resting when work appears**: the rest action completes (one action), then Cloud yields; the bound is one action, not one fight.
- **Walking to the task monster when work appears**: every step is an action, so he yields at the next step, not after the whole walk.
- **Local simulation gate (no action in flight)**: the gate is local and bounded; the check happens before the next game action.
- **The chunk's item is already marked unservable by Cloud**: no yield (existing memory), the chunk stays for someone else.
- **Chunk expires or is completed elsewhere before Cloud serves it**: next pass finds nothing and resumes the task.
- **Cloud's bag is full or he is wounded when the chunk appears**: the help pass handles it as it does today (bank and rest), then serves.
- **Several servable chunks**: Cloud serves one at a time; the pool keeps the rest for the following checks.
- **Task complete, reward uncollected**: no yield - Cloud collects the reward and banks first, then helps; with any fight remaining he yields.
- **Fight in flight kills the monster**: the action completes, its loot is kept, then the yield.
- **Cloud cannot beat the chunk's monster**: no claim, no yield; the chunk stays open (never dropped or locked by him).

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: During a task pass, Cloud MUST re-check the shared work pool between game actions (at every safe point), not only at the start of the pass.
- **FR-002**: When an open chunk he can serve exists, he MUST end the task pass at that safe point so the next pass serves the chunk first; he MUST NOT wait for the task pass to end. Exception: when the task's kills are already done (only the reward trip remains), he MUST finish and collect the task first, then help.
- **FR-003**: The check MUST NOT unwind for work he cannot serve: no winnable monster, skill or level gate, chunk already locked by another character, or item he already failed to serve.
- **FR-004**: The task MUST survive the yield: no cancel, no redraw, no task coin spent. The next task pass resumes the same task with the progress the game server holds.
- **FR-005**: After serving (success or failure), the following pass MUST return to the task.
- **FR-006**: The guarantee MUST NOT depend on the one-shot wake hint: a chunk with no hint, or whose hint was consumed elsewhere, is still noticed within one completed action.
- **FR-007**: The existing priority ladder MUST be unchanged: manual order, raid, world event and group-up run before the help, and the endgame step keeps its own material-work rule; no new priority level is introduced.
- **FR-008**: The action in flight MUST complete, and its result (loot, kill progress, task completion, bank deposit) MUST be kept - never abandoned.
- **FR-009**: A failed serve MUST NOT be retried by Cloud for the same item until restart.
- **FR-010**: The objective label MUST state what runs: the help names the item and the requester, the task says it does a task.
- **FR-011**: The behavior MUST ship with deterministic tests covering the yield, the no-yield cases (unservable, locked, already failed) and the task resumption.
- **FR-012**: The help trigger MUST apply to any crew member's open combat chunk, not only the crafter's: the pool is shared and Cloud is the crew's only combat supplier.

### Key Entities *(include if feature involves data)*

- **Work chunk**: a crew material need; carries its requester, item, quantity, goal, state (open or locked), claimant and banked progress.
- **Task**: the fighter's upstream task (type, target, progress, total), kept across passes by the game server.
- **Safe point**: the boundary between two game actions, where a pass can unwind without abandoning the in-flight call.
- **Pass**: one self-contained activity cycle of a character (the unit the crew's priority ladder orders).

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: In 100% of runs where a servable chunk appears mid-task, Cloud starts serving it after at most one completed action, instead of after the task pass.
- **SC-002**: 0 task coins spent and 0 task redraws caused by helping.
- **SC-003**: 0 chunks claimed by Cloud that he cannot serve, and 0 chunks dropped by a yield he cannot act on.
- **SC-004**: After any help, 100% of following task passes resume the same task (same task code, progress not lower).
- **SC-005**: With no servable chunk, the pool causes 0 unwinds.
- **SC-006**: The higher-priority lanes still win 100% of their scenarios (manual order, raid, world event, group-up) - no regression.
- **SC-007**: The crafter's wait for a fighter-only material is bounded by one completed action of Cloud plus the serve itself in 100% of runs, never by the remaining task duration.

## Assumptions

- **"Help" is what the fighter can already serve today**: an open work chunk only combat can supply (a monster drop), at a monster he clears the ≥90% simulation gate against. Gatherable chunks stay the gatherers'; the fighter does not gather.
- **The pool is the crafter's request channel**: any crew member's combat chunk counts as help (clarified 2026-12-18), the crafter being the main requester. The fighter never needs to know the crafter's internal state, only the shared work.
- **The task is kept upstream across passes**: yielding loses no intent (roadmap #1: the game server is the persistence layer).
- **"Within one action" is the bound**: the in-flight action always completes (constitution IV), so the worst case is that action's own duration; no new priority level is invented, the help runs inside the fighter's job pass under the existing ladder.
- **The existing wake hint stays as a fast path**: this feature adds Cloud's own check as the guarantee, it does not remove the hint.
- **The help is served by the existing combat-chunk lane**: same claim, delivery, release and failure rules - no parallel way of serving combat work.
- **If the gap turns out to be a lost wake hint**, the change follows the project's bug policy (a `docs/bugs.md` entry and a regression test); otherwise it is a feature pinned by the tests above.
