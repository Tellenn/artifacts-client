# Research: Fighter helps the crew mid-task

The Technical Context needs no `NEEDS CLARIFICATION` resolution (the stack is frozen and known); the decisions below are the design choices that turn the spec into an implementable shape.

## Decision 1 - Where the per-action check lives: a standing check on the shared interrupt seam

- **Decision**: extend `InterruptFlag` with **standing requests** (`character`, `reason`, `applies: () -> Boolean`) evaluated by `CharacterTimegate` before every action. The fighter's task cycle registers one whose predicate is "an open combat chunk I can serve exists", and clears it in a `finally`.
- **Rationale**: the timegate is the single choke point every game action passes through - walks, transitions, fights, rest, bank trips, task calls - so the "at most one completed action" bound holds exactly, with no call-site threading. It reuses the existing preemption seam instead of adding a priority or a parallel mechanism (constitution IV).
- **Alternatives considered**:
  - a probe threaded through the task cycle's own calls: misses nested movement legs and duplicates the seam at every call site;
  - bounded task passes (one kill per pass): the bound becomes a pass, not an action, violating FR-001, and re-runs the cycle's setup every kill;
  - bus listeners re-arming the wake hint on pool changes: still hint-based, and nothing re-arms when the hint was consumed elsewhere;
  - serving chunks inline inside the task pass: a second priority mechanism inside one pass.

## Decision 2 - What the guard considers servable (cheap predicate)

- **Decision**: an OPEN chunk, whose item only monsters drop (classification cached per item code), not locked by anyone, not in the fighter's unservable memory, and with no chunk lock held by the fighter himself. The expensive part - nearest winnable monster, travel, simulation gate - stays in `CombatChunkWork.serve`.
- **Rationale**: the predicate runs before every action, so it must be in memory and fast; the serve pass already gates winnability and releases/remembers unservable work.
- **Alternatives considered**: running the full gate inside the predicate (API-bound, would run per action).

## Decision 3 - No livelock: the predicate goes false after an attempt

- **Decision**: a permanent serve failure already marks the item unservable until restart. A transient failure releases the chunk; the guard is simply not re-armed for the following task pass, so the next serve attempt happens at the normal pass cadence instead of interrupting every action. The guard is also paused once the task's kills are done (reward trip) and cleared at pass end.
- **Rationale**: a standing interrupt that stays true without being served would starve the task forever.
- **Alternatives considered**: marking the item unservable on any failure (too harsh - loses the existing transient retry); a timer-based suppression (blind sleeps).

## Decision 4 - Keep the one-shot wake hint

- **Decision**: `InterCharacterBus.queueWork(wake)` stays as the fast path; the standing guard is the guarantee, not a replacement.
- **Rationale**: the hint is cheap and immediate; removing it would only widen the window.

## Decision 5 - Task integrity and the clarified reward rule

- **Decision**: yielding uses `PassInterrupted`; `JobEngine` already treats it as a non-failure (no retry delay). The task stays upstream: no cancel, no redraw, no coin. `TaskManagementService.cycle` suspends the guard just before `finishTask`, so a task whose kills are done is collected first.
- **Rationale**: the clarified answer in the spec; the game server keeps the task across the yield (roadmap #1).
- **Alternatives considered**: cancelling the task on yield (loses progress and coins).

## Decision 6 - Test strategy

- **Decision**: timegate unit tests with an explicit predicate and virtual time; fighter integration tests with the scripted MockEngine (`FighterJobTest`, `TaskManagementServiceTest`) asserting that the unwind happens before a scripted action and that the following pass serves the chunk and resumes the task. Deterministic, no real sleeps.
- **Rationale**: constitution VIII; the existing test seams already support it.

## Open questions

None - the spec's clarifications plus these decisions cover the design.
