# src/main/kotlin/com/tellenn/artifacts/models/

## Responsibility

Plain deserialization models for the Artifacts MMO HTTP API (plus a few DTOs of our own). No Spring
beans, no logic beyond trivial helpers (`RaidInstance.isFinished()`): passive carriers between
`clients/` (producer) and `services/`, `jobs/`, `services/battlesim/` (consumers).

## Design

- **27 files, one API resource per file.** Nested schemas stay co-located with their owner:
  `Effect`/`ItemCraft`/`RecipeIngredient` in `ItemDetails.kt`, `Access`/`Conditions`/`Transition`
  in `MapData.kt`, `Content`/`EventMap` in `EventData.kt`, `RaidSchedule`/`RaidInstance` in
  `Raid.kt`, `SeasonInfo`/`Reward` in `ServerStatus.kt`. Central models: `ArtifactsCharacter`,
  `ItemDetails`, `MapData`, `MonsterData`, `GEOrder`, `Raid`, `Cooldown`, `Event`/`EventData`.

### Serialization contract — verified, contradicts AGENTS.md

AGENTS.md claims this folder has **no Jackson annotations** and that mapping relies on field names.
The code says otherwise:

- `@param:JsonProperty("snake_case")` appears in **25 of 27 files** (69 annotated properties in
  `ArtifactsCharacter.kt` alone): mapping is explicit `JsonProperty` ↔ camelCase.
- Only `GatheringTaskStatus.kt` and `MerchantOffer.kt` are annotation-free (bar one unused import
  in `TransitionMapper.kt`): internal DTOs of our own status REST API. Those two plus
  `TransitionMapper` are the only `data class`.

The **real** fragility is the opposite of what AGENTS.md describes:

- Production uses `jacksonObjectMapper()` (`clients/BaseArtifactsClient.kt`, duplicated in
  `services/WebSocketService.kt`) registering only `JavaTimeModule`, so
  `FAIL_ON_UNKNOWN_PROPERTIES` keeps its default **`true`** — nothing in `src/main` disables it
  (only `CraftLevelingServiceTest` does). A field **added** server-side therefore throws
  `UnrecognizedPropertyException`; a **renamed/removed** field yields `null`/`0`, or
  `MissingKotlinParameterException` when non-nullable. `GEOrder.kt` documents this in its KDoc
  ("l'ObjectMapper échoue sur un champ inconnu"); no `@JsonIgnoreProperties(ignoreUnknown = true)`
  exists in the folder.

### Nullability and numeric types

- Required identity fields are non-nullable (`code`, `name`, `level`, `hp`): a missing property
  throws instead of silently becoming zero. Optional fields are `T?` and often defaulted
  (`ItemDetails.recyclable = false`, `Raid.status = null`), keeping partial payloads survivable.
- `Int` for counters/prices; `Long` for raid HP (`totalHp`, `remainingHp`); `Instant` for
  timestamps (`Cooldown`, `Event`, `GEOrder`, `ServerStatus`) — hence `JavaTimeModule`.
  `ArtifactsCharacter` is the only `data class` with `var` fields: sync services refresh it in
  place, so mutation is deliberate.

## Flow

1. **Deserialization** — `clients/*Client` call `objectMapper.readValue<T>(...)` with a mapper built
   in the base client (not injected by Spring). `clients/responses/*ResponseBody` are the real
   top-level targets (`data: { character, cooldown, … }`).
2. **Persistence** — some models double as Mongo read targets: `ItemDetails`, `MapData`,
   `MonsterData` go straight into `mongoTemplate.find(..., X::class.java)` in `ItemMongoClient`,
   `MapMongoClient`, `MonsterRepository` (no `@Document` needed). `TransitionMapper` is the
   exception — a real `@Document` with `@Id` living here instead of `db/documents/`.
3. **Sync & consumption** — `services/sync/*` write these shapes into Mongo (schema drift surfaces
   there first), and `services/battlesim` converts them to its own domain objects
   (`Combatant.fromMonster(MonsterData)`, `CombatEffectResolver` → `ItemDetails`).

## Integration

- `ArtifactsCharacter` → `BaseArtifactsClient`, all `*ResponseBody`, every `jobs/`, `battlesim`;
  `Cooldown` → all `clients/responses/*` + the base client's cooldown registry.
- `ItemDetails` → `ItemClient`, `ItemRepository`/`ItemMongoClient`, `CrafterJob`, `AlchemistJob`,
  `EquipmentService`, `CombatEffectResolver`.
- `MonsterData` → `MonsterClient`, `MonsterRepository`, `MonsterService`, `BattleService`,
  `Combatant`; `MapData` → `MapClient`, `MapRepository`, `MovementService`, `MapSyncService`;
  `GEOrder` → `GrandExchange*`; `Raid` → `RaidClient`, `RaidService`, `RaidFightService`.
