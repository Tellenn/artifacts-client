# jobs — autonomous character behaviors

## Responsibility

One job per character role. A job is the *default behavior* of a character thread: an
infinite loop that decides what the character does when it is not on a mission.
Five jobs exist, mapped from `CharacterConfig.job` in `config/CharacterConfig.kt`:
`crafter` (Renoir), `fighter` (Cloud), `alchemist` (Aerith), `miner` (Kepo),
`woodworker` (Gustave).

## Design

- `GenericJob.kt:26` is a concrete `@Component` base class (not abstract, no interface). It
  holds shared collaborators (`MapService`, `MovementService`, `BankService`,
  `CharacterService`, `AccountClient`, `TaskService`) and reusable helpers: `init(name)` (`:40`,
  unequip tutorial `wooden_stick` for non-fighters → bank → empty inventory → rest),
  `catchBackCrafter(character)` (`:52`, monster tasks up to the crafter's floor craft level),
  `poolSkillsFor(skill, level)` (`:75`, own skill + `"mob"` once maxed),
  `isCrafterMaxLevel()` (`:78`) and `craftBasicMaterialFromBank(...)` (`:85`, miner/woodworker).
- Each subclass is `@Component`, takes base collaborators as *non-val* parameters, forwards
  them to `GenericJob(...)`, and adds its own services. Contract is not an interface:
  `fun run(characterName: String)`, no return value, expected never to return.
- **Mutable state lives on the singleton bean**: every job declares
  `lateinit var character: ArtifactsCharacter` (`CrafterJob.kt:59`, `MinerJob.kt:45`,
  `WoodworkerJob.kt:45`, `AlchemistJob.kt:45`, `FighterJob.kt:33`); helpers assign
  `character = ...` and return it, so the field is re-read implicitly. Consequences: the bean
  is stateful and non-reentrant, a helper called before `init` throws
  `UninitializedPropertyAccessException`, and a second thread would see a foreign character.
  `CrafterJob` adds `eventBasedItemCodes`, `raidRewardItemCodes`,
  `consecutiveInventoryFullFailures`.
- Loop shape: `init` → `do { ... } while (true)`, `continue` = "cycle done". Startup is
  staggered by `sleep()` prologues: crafter 1 s (`:69`), alchemist 2 s (`:49`), miner 3 s
  (`:50`), woodworker 4 s (`:49`), fighter none.

## Flow

Per-cycle priority, highest first (all jobs share the pattern):

1. `isCrafterMaxLevel()` → `achievementService.executeAchievement(character, <job>)`, `continue`.
2. Pool work: `gatheringWorkerService.hasOpenTasks(...)` → `workOpenTasks(...)`; `continue`
   only when `produced > 0` (`MinerJob.kt:60-67`, `WoodworkerJob.kt:60-67`,
   `AlchemistJob.kt:57-62`, `FighterJob.kt:44-49`).
3. Job-specific body:
   - **CrafterJob** (`:73-103`): bank-slot purchase → `cleanUpBank()` → `claimPendingItems()`
     → unique artifacts → `runLevelingCycle()`. The leveling cycle (`:113`) publishes
     shortfalls to the gathering pool, crafts bank items while waiting, then crafts until a
     level-up; on `CharacterInventoryFullException` it backs off exponentially
     (`crafterInventoryFullBackoffMillis`, 1 s → 60 s) instead of spinning.
   - **MinerJob/WoodworkerJob**: catch up to crafter level, stock one intermediate item
     (stop at 100 in bank), else craft to level up, else monster task cycle.
   - **AlchemistJob**: `cookEasyItemsInBank()` → `restockTeleportPotions()` → potion stock
     (target 400) or alchemy/fishing/cooking leveling.
   - **FighterJob** (`:35-56`): `init` → achievements → pool → `monsterTaskWorkerService.runCycle`.
4. Never swallow `InterruptedException`: the mission framework interrupts threads and jobs
   must exit through their catch blocks.

## Integration

- Instantiated and driven only by `services/ThreadService.runDefaultBehavior` (`:94-107`,
  `when (config.job.lowercase())`), one raw `Thread` per character. Unknown job →
  `UnknownJobException`.
- Consumed services: `GatheringService`, `GatheringWorkerService`, `BankService`,
  `MovementService`, `ItemService`, `TaskService`, `MonsterTaskWorkerService`,
  `AchievementService`, `CharacterContextService`, `CraftLevelingService`, `BossFightService`,
  `RaidService`, `EventService`, `UniqueArtifactService`, `CraftedItemRepository`, `ItemRepository`.
- **Circular dependency (real, must be preserved):** `ThreadService → jobs → BossFightService /
  MerchantOrderService / GrandExchangeOrderService → ThreadService`, broken by `@param:Lazy` on
  the five jobs in `ThreadService`'s constructor. Do not add a `ThreadService` reference to a
  job without the same treatment.
- Jobs read the global mutable `AppConfig.maxLevel` (set once by `MainRuntime`), so
  level-dependent branches are not unit-testable in isolation.
