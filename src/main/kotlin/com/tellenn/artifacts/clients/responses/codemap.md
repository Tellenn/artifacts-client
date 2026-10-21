# src/main/kotlin/com/tellenn/artifacts/clients/responses/

## Responsibility

- Deserialization targets for API answers (GET and POST): two generic envelopes plus one payload class per action (`BankItemTransaction`, `BankGoldTransaction`, `BankExtensionTransaction`, `CombatResponseBody`, `CraftingResponseBody`, `DataResponseBody`, `EquipmentResponseBody`, `GatheringResponseBody`, `GEBuyTransaction`, `MovementResponseBody`, `NpcMerchantTransaction`, `RestResponseBody`, `RewardDataResponseBody`, `SimulationResult`, `TaskDataResponseBody`, `TaskTradeResponseBody`, `TransitionResponseBody`, `UseItemResponseBody`, `ClaimPendingItemResponseBody`).
- Mirrors the wire schema, not the domain: these types are read once by a client method and never persisted.

## Design

- Envelopes: `ArtifactsResponseBody<T>(val data: T)` and `ArtifactsArrayResponseBody<T>(data: List<T>, total, page, size, pages)` — pagination metadata exists only in the array variant and is the sole driver of sync pagination.
- Payloads are plain classes with `@param:JsonProperty`; no `data class` means no `equals`/`hashCode`/`copy`, and tests cannot compare them by value.
- No shared base despite heavy duplication: `cooldown` + `character` are repeated in 16 classes instead of being carried by an envelope or an abstract body.
- Two files carry no Jackson annotation at all and rely on field-name matching: `MovementResponseBody` and `SimulationResult`/`CombatResult`/`CharResult`; `TransitionResponseBody` annotates only the nested `Transition`.
- `SimulationResult` is the only place with snake_case Kotlin properties (`final_hp`, `character_results`, `utility1_slot_quantity`) and imports `org.slf4j.helpers.Util` unused.
- Nullability encodes optional API fields: `UseItemResponseBody.cooldown`/`item`, `CombatResponseBody.fight`, `CraftingResponseBody.Details.xp`/`enhanced`/`gold`, `GETransactionOrder.createdAt` (the only `Instant`, hence `JavaTimeModule` in `BaseArtifactsClient`).
- Type inconsistencies on nominally identical fields: `NpcMerchantTransaction.Transaction.totalPrice` is `String` while `GETransactionOrder.totalPrice` is `Int`; `EquipmentResponseBody.items` is `Array<EquipmentSlotResponseBody>` where every other collection is `List`.
- Misleading property names: `TaskDataResponseBody.Task` maps `code → val items`, `TaskTradeResponseBody.Trade` maps `code → val items` and `quantity → val gold`.
- Some models are reused rather than duplicated here: `Cooldown`, `Destination`, `Conditions`, `SimpleItem`, `ArtifactsCharacter`, `ItemDetails` come from `models/`.

## Flow

- Client method calls `objectMapper.readValue<ArtifactsResponseBody<X>>(json)` (or the array variant); callers unwrap with `.data`, `.pages`, `.total`.
- Absent non-null field → Jackson `MissingKotlinParameterException`; unknown or renamed field → silently ignored (`jacksonObjectMapper` disables `FAIL_ON_UNKNOWN_PROPERTIES`), so schema drift surfaces as `null`/`0` instead of an error.
- Paginated retrieval is driven by `ArtifactsArrayResponseBody.pages` in `utils/PaginatedSyncUtils.syncAll`/`collectAll`, in `NpcClient.getAllNpcItems`, and by `response.pages > response.page` in `sync/BankItemSyncService`.
- No post-deserialization validation or normalization lives here; sanity checks (e.g. quantity clamping) belong to services.

## Integration

- Read exclusively by `clients/*`; then consumed by services — `BankService`, `TaskService`, `EquipmentService`, `MerchantService`, `services/battlesim/BattleSimulatorService` (`SimulationResult`) — and by sync services through `PaginatedSyncUtils`.
- `MovementResponseBody` is also constructed in tests (`BankServiceDepositCacheTest`) and `SimulationResult` is exposed by `BattleSimulatorController`.
- Depends on `models/`, Jackson annotations and `@param:JsonProperty` conventions only — no Spring, OkHttp or service imports.
