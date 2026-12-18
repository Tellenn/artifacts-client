# Quickstart: Fighter helps the crew mid-task

## Prerequisites

- JDK 25 and the Maven wrapper (`./mvnw`); no MongoDB and no `ARTIFACTS_API_TOKEN` are needed for these tests (the test context is inert and the transport is mocked).
- `./mvnw test` is the gate.

## Validation scenarios

### 1. The timegate honours a standing check at every action

Command: `./mvnw test -Dtest=CharacterTimegateTest`

Expected: a registered standing check refuses the next action with `PassInterrupted` while its predicate is true; a false predicate lets the action run; clearing the standing request ends it; the one-shot interrupt behaviour is unchanged.

### 2. A mid-task chunk yields the pass and is served next

Command: `./mvnw test -Dtest=FighterJobTest`

Expected: with Cloud mid-task and a monster-drop chunk queued with no wake hint, the scripted task pass ends at the next action boundary; the next pass grinds the chunk; the pass after resumes the same task (same task code, no task/cancel call, no coin).

### 3. Unservable, locked or already-failed work never yields

Command: `./mvnw test -Dtest=FighterJobTest`

Expected: no `PassInterrupted` for a chunk with no winnable monster, a chunk locked by another character, or an item Cloud already failed; the task keeps running.

### 4. A completed task is collected before helping

Command: `./mvnw test -Dtest=TaskManagementServiceTest`

Expected: when the task's kills are done, the guard is suspended: Cloud walks to the master, completes and banks, and only then serves the pool (or the next pass does).

### 5. No new priority level

Command: `./mvnw test -Dtest=ManualTaskServiceTest,GroupUpServiceTest`

Expected: a manual order and a group-up still run before the fighter's help and task (no regression).

## Full gate

```bash
./mvnw test
```

## References

- Spec: [spec.md](./spec.md)
- Decisions: [research.md](./research.md)
- Entities: [data-model.md](./data-model.md)
- Interrupt seam: `src/main/kotlin/com/tellenn/artifacts/api/InterruptFlag.kt`
- Work pool: `src/main/kotlin/com/tellenn/artifacts/engine/InterCharacterBus.kt`
- Combat lane: `src/main/kotlin/com/tellenn/artifacts/pilot/jobs/CombatChunkWork.kt`
