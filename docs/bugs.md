# Bug log

One entry per bug, newest first. The rule (see AGENTS.md): a bug fix lands
with its entry here **and** a unit or integration test that would have
caught it. Entry format: symptom, root cause, fix, regression test. Entries
marked **OPEN** are captured (the API error log, `api_errors`) but not fixed
yet.

## 2026-12-10 — The manual-wait test raced virtual time against the HTTP dispatcher

- **Symptom:** the pipeline failed intermittently in `ManualTaskServiceTest`
  "a wait returns the order as soon as it ends": expected `DONE` but was
  `RUNNING`.
- **Root cause:** the test started `await` (a 250 ms poll loop under a 60 s
  timeout) on `runTest`'s virtual-time dispatcher while `step` was suspended
  on the HTTP engine's own dispatcher. With the test coroutine parked, the
  scheduler fast-forwarded through the whole poll loop to the 60 s timeout,
  so `await` returned the latest report (`RUNNING`) before the step ended.
- **Fix:** the waiter runs on `Dispatchers.Default`, so its polling and
  timeout use real time like production; the report state is synchronized,
  so this only removes the virtual-time race.
- **Regression test:** the same test, now stable over 20 consecutive runs
  (it failed in the pipeline before the change).

## 2026-12-10 — Gatherers filled the bag to the last slot, then could not craft

- **Symptom:** the gatherer roles (miner, woodworker, alchemist) gathered
  until the inventory was completely full and stopped there: the craft that
  should turn the haul into bars/planks had no room for its output, so the
  pass failed and the next one had nothing left to gather.
- **Root cause:** `ProductionService.work` gathered to 100% of the bag
  (`GatheringService.gatherUntilFull`) before crafting; a craft needs free
  slots for what it produces.
- **Fix:** a gather-then-craft pass now stops gathering at
  `ProductionService.CRAFT_FILL_PERCENT` (80%) of the bag via
  `GatheringService.gatherUntil(target)`, keeping the remaining fifth for the
  crafted output; gather-only passes still fill the bag (they bank right
  after, nothing needs room).
- **Regression test:** `GatheringServiceTest` "gathering stops at the
  requested slot target, not the full bag"; `ProductionServiceTest` "a full
  pass walks, gathers to 80 percent, crafts and banks without calling the
  API itself" (4 gathers of a 5-slot bag, the plain pass still 5).

## 2026-12-10 — 499 cooldown races: retries kept losing, then a blind 10-minute wait

- **Symptom:** after a restart, the boot/passes kept failing with
  `499 The character is in cooldown: 29.76 seconds remaining`, each retry
  seeing a full ~30s cooldown again, then waiting 10 minutes before retrying.
- **Root cause:** the timegate only remembered cooldowns from *successful*
  actions; a 499's pending cooldown was waited but never stored, so the next
  action raced it again. Team fights made it worse: the fight action cools
  down only the leader, while the game cools every participant, whose gates
  never learned it. On top of that the job/boot retry was blind (10 minutes)
  even when a 499 stated the exact remaining time.
- **Fix:** `CharacterTimegate` records the 499 cooldown on the gate (atomic
  max-merge, kept even when the retries are exhausted) and retries up to 5
  times; `CombatService.fightTeam` reads each participant's cooldown back and
  records it; `JobEngine` retries a 499 after the stated cooldown (+1s)
  instead of the 10-minute delay; every retried 429 attempt is now recorded in
  `api_errors` (not just the first).
- **Regression test:** `CharacterTimegateTest` "a 499 cooldown is remembered
  even when the retries are exhausted" and "a cooldown recorded from outside
  the gate delays the next action"; `CombatServiceTest` "a team fight records
  each participant's cooldown on their timegate"; `JobEngineTest` "a 499 pass
  failure retries after the cooldown, not the 10-minute delay";
  `RateLimitRetryTest` "retries are bounded and every 429 attempt is recorded".

## 2026-12-10 — Fight results failed to decode: `character_name` read as `characterName`

- **Symptom:** on the sandbox server, the fighter's combat pass failed with
  `Field 'characterName' is required for type ... CharacterMultiFightResult,
  but it was missing at path: $.data.fight.characters[0]` and retried in 10m.
- **Root cause:** the API field is `character_name` (see
  `CharacterMultiFightResultSchema` in the OpenAPI spec), but the Kotlin
  property `characterName` had no `@SerialName`, so kotlinx-serialization
  looked for a literal `characterName` key.
- **Fix:** `@SerialName("character_name")` on
  `CharacterMultiFightResult.characterName`.
- **Regression test:** `GameApiRealPayloadTest` "fight action payload decodes
  character_name".

## 2026-12-08 — OPEN: group-up marks a character ready while it is still at the bank

- **Symptom:** a group-up call never fights: the leader keeps waiting for a
  participant that never comes back to the boss tile, and the call expires
  after 30 minutes.
- **Root cause:** `GroupUpService.prepare` calls
  `TaskGearService.equipFightGear`, which (when the bank holds an upgrade)
  travels to the nearest bank to withdraw, equip and deposit — and leaves the
  character there. Ready is then marked without re-traveling to the call tile.
- **Fix:** none yet — re-travel to the call tile after gearing (the raid
  preparation in `RaidService.prepare` already does this).
- **Regression test:** none yet (pending the fix).

## 2026-12-07 — Flaky task test: the sim gate's concurrent fetches raced

- **Symptom:** `TaskManagementServiceTest` failed intermittently on the exact
  call chain: `characters/Cloud` and `monsters/chicken` swapped places.
- **Root cause:** `BattleSimulator.fetchBattleData` fetches the character,
  the monster and the utilities concurrently, so their request order is not
  deterministic; the test asserted one exact order.
- **Fix:** the test canonicalizes the concurrent pair
  (`simFetchOrderCanonical`) before comparing.
- **Regression test:** the same tests, now order-independent.

## 2026-12-07 — Boot failed with 497: starter-stick unequip on a full bag

- **Symptom:** the boot's bank-normalization failed with `497 The
  character's inventory is full` (caught by the API error log:
  `POST my/Kepo/action/unequip {"slot":"weapon"}`), so the crew never started.
- **Root cause:** `JobInitializer` unequipped the creation-only starter stick
  *before* depositing; with every inventory slot occupied the unequip has
  nowhere to put the stick.
- **Fix:** bank first (freeing slots), then unequip the stick, then bank again.
- **Regression test:** `JobInitializerTest` "a full inventory is banked
  before the starter stick is unequipped".

## 2026-12-07 — 429 rate limit on the parallel bank read during boot

- **Symptom:** captured by the new API error log: `GET my/bank/items` →
  `429 Rate limit exceeded: 10 per 1 second` while the boot routine ran the
  crew in parallel.
- **Root cause:** no global rate-limit pacing (roadmap #2 deliberately
  skipped it for 5 characters); the account-wide bank read paginates while
  five characters act at once.
- **Fix:** `RateLimitPacer` (roadmap #13): every call waits on one shared
  gate. A 429 is recorded once in `api_errors` (the alert), all callers are
  parked until the window resets (`Retry-After`, else `X-RateLimit-Reset-*`,
  else exponential backoff) and the call retries up to 3 times; exhausted
  window headers also pace proactively before the next request.
- **Regression test:** `RateLimitRetryTest` "a 429 parks the parallel calls
  too instead of letting them spam" (plus the pacer unit tests in
  `RateLimitPacerTest`).

## 2026-12-07 — Restart during a cooldown hit 499 (no memory across processes)

- **Symptom:** the first action after a restart failed with `499 The
  character is in cooldown` even though the timegate is supposed to pace
  every action.
- **Root cause:** `CharacterTimegate.readyAt` is in-memory; a fresh process
  knows nothing of cooldowns started by the previous one, so the first
  action per character can race a live cooldown (the boot routine then
  retries the whole sequence 10 minutes later).
- **Fix:** `CharacterTimegate` retries a 499 after waiting the remaining
  seconds parsed from the error message (capped at 3 retries, 1s fallback).
- **Regression test:** `CharacterTimegateTest` "a 499 cooldown rejection
  waits the remaining seconds and retries".

## 2026-12-07 — Deployment Mongo env vars used the Boot 3 property names

- **Symptom:** the local app ignored `SPRING_DATA_MONGODB_URI` and wrote to
  Mongo's default `test` database.
- **Root cause:** Spring Boot 4 binds Mongo under `spring.mongodb.*`
  (`MongoProperties` is `@ConfigurationProperties("spring.mongodb")`);
  `spring.data.mongodb.*` no longer binds, and `docker-compose.yml` still
  used the old env names.
- **Fix:** compose sets `SPRING_MONGODB_URI` / `SPRING_MONGODB_DATABASE`.
- **Regression test:** `DeploymentConfigTest` "docker compose uses the
  Spring Boot 4 mongo property names".

## 2026-12-07 — Empty inventory slots sent to the bank (live 422)

- **Symptom:** against the live game, the boot routine's bank-normalization
  failed with `422 invalid payload`; the crew never started.
- **Root cause:** the game lists **every** inventory slot, empty ones with a
  blank code and zero quantity. `BankService.depositAll` checked
  `inventory.isNotEmpty()` (always true) and sent every slot as a deposit
  item.
- **Fix:** `InventorySlot.isOccupied` (blank code / zero quantity = empty)
  and filters in `BankService.depositAll` and `ProductionService` material
  math.
- **Regression test:** `BankServiceTest` "empty inventory slots are never
  sent to the bank".

## 2026-12-07 — Bag-capacity checks counted listed slots (gatherers would never gather)

- **Symptom:** latent (found by the same live payload): `gatherUntilFull`
  and the crafter's gather loop compared `inventory.size` with
  `inventoryMaxItems`; with every slot listed the bag always read as full,
  so they gathered nothing.
- **Root cause:** same API-shape assumption as the entry above.
- **Fix:** count occupied slots (`it.isOccupied`) in `GatheringService` and
  `CraftProgressionService`.
- **Regression test:** `GatheringServiceTest` "listed empty slots are free
  space, not a full bag".

## 2026-12-07 — Roster rename left stale references (suite red at HEAD)

- **Symptom:** after `Gustave` → `Tellenn` (the name was taken in-game), the
  suite failed in five classes still expecting `Gustave`.
- **Root cause:** the rename was committed without a full-suite run and
  without grepping every reference.
- **Fix:** update tests, comments and docs to `Tellenn`.
- **Regression test:** the suite itself pins the roster names
  (`CharacterInitializerTest` roster constants, the report/job tests using
  roster names); the practice is to run `./mvnw test` after any rename.
