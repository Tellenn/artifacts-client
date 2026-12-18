# Data model: Fighter helps the crew mid-task

No new persisted entity: the feature adds transient, in-memory state to existing objects.

## Existing entities used

### Work chunk (`engine/InterCharacterBus.kt`)

| Field | Type | Use |
|---|---|---|
| `id` | Long | Identity; the guard never claims, it only reads |
| `requester` | String | Who asked (crafter, alchemist, ...) |
| `itemCode` | String | Classified as monster drop or not (cached) |
| `quantity` | Int | Total need |
| `goal` | String? | The final item the material serves |
| `state` | OPEN / LOCKED | Only OPEN chunks are claimable |
| `claimedBy` | String? | A locked chunk is covered, including by Cloud himself |
| `banked` / `carried` | Int | Progress, untouched by the guard |
| `createdAt` | Instant | 30-minute expiry, untouched |

Rules used: OPEN is claimable; LOCKED is covered; expiry is lazy. No field changes.

### Task (upstream `Character` data)

Fields used: `task`, `taskType`, `taskProgress`, `taskTotal`. Rules: kept by the game server across passes; complete when `taskProgress >= taskTotal`; a yield never cancels or redraws it. When the kills are done, the reward trip runs before any help.

## New transient objects

### Standing interrupt (`api/InterruptFlag.kt`)

| Field | Type | Notes |
|---|---|---|
| `character` | String | Key of the owning character |
| `reason` | String | Shown in the `PassInterrupted` log |
| `applies` | `() -> Boolean` | Evaluated by the timegate before each action |

Lifetime: registered by the owning pass, evaluated before every action, cleared in a `finally` at pass end. In memory only; a restart clears it. A predicate error is treated as "does not apply" and logged, never breaking the action.

### Crew-help guard (`pilot/jobs/`, owned by `FighterJob`)

| Field | Type | Notes |
|---|---|---|
| `state` | ACTIVE / PAUSED / CLEARED | PAUSED before the reward trip; CLEARED at pass end |
| `predicate` | `CombatChunkWork.canServe(character)` | Cheap, in memory |

Transitions: ACTIVE at task-cycle start → PAUSED just before `finishTask` → CLEARED in `finally`; re-created on the next pass. After a transient serve failure the guard is not armed for that task pass, so the retry happens at the next pass instead of a tight interrupt loop.

### Combat capability cache (`CombatChunkWork`)

- `itemCode -> isMonsterDrop: Boolean` - computed once from the resource catalog; the catalog is static per process.
- `unservable: character -> item codes` - existing memory of permanent failures.

## Validation rules

- The guard never claims, locks, drops or completes a chunk.
- The guard never fires for a chunk locked by anyone, including Cloud.
- The guard never fires for a task whose kills are done.
- Nothing is written to MongoDB.

## State transitions

```text
Task pass with the guard:

START -> guard ACTIVE
  -> action boundary: servable work? yes -> PassInterrupted -> guard CLEARED
     -> next pass serves the chunk -> task resumes
  -> task kills done -> guard PAUSED -> finishTask (collect + bank) -> pass ends
  -> no work -> task continues/completes -> guard CLEARED (finally)
```
