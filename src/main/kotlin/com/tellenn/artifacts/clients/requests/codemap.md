# src/main/kotlin/com/tellenn/artifacts/clients/requests/

## Responsibility

- Outbound request DTOs for POST bodies: 6 classes only (`ChangePasswordRequest`, `CombatRequest`, `CreateCharacterRequest`, `EquipRequest`, `SimulationBattleRequest`, `UnequipRequest`).
- A partial extraction: most POST bodies in `clients/` are still inline JSON string literals, so this folder is not the single source of payload shapes.

## Design

- Plain classes, not `data class`, no base class, no interface, no builder, no validation — immutability comes only from `val` properties.
- `@param:JsonProperty` is the sole Jackson coupling, used to pin snake_case wire keys (`old_password`, `new_password`, and the `characters`/`monster`/`iterations` names of the simulation payload).
- Defaults exist only on `UnequipRequest.quantity = 1`; all other constructor parameters are mandatory.
- `SimulationBattleRequest` embeds `List<ArtifactsCharacter>` straight from `models/`, leaking a domain model into a transport payload (its `utility1SlotQuantity`/`utility2SlotQuantity` fields are mutated by `SimulateClient` before serialization).
- `ChangePasswordRequest` is dead code (`@Suppress("unused")`, zero call sites); `CombatRequest` only carries `participants`.
- `CharacterClient.equipItem`/`unequipItem`/`destroy` are the only call sites serializing a collection of these objects: `objectMapper.writeValueAsString(listOf(request))` — array for `/action/equip`, `/action/unequip`, `/action/delete`; object for `/action/use` (`SimpleItem`), raw string for `/action/move` and GE actions.

## Flow

- Client method instantiates the request → `objectMapper.writeValueAsString(req)` using `BaseArtifactsClient.objectMapper` (`jacksonObjectMapper()` + `JavaTimeModule`) → `sendPostRequest(path, body)`.
- `sendPostRequest` applies `body.trimIndent().toRequestBody("application/json; charset=utf-8")`, so pretty-printed literals pass through unchanged.
- Bodies that skip this folder: `"""{"id": "$orderId", "quantity": $quantity}"""` (`GrandExchangeClient`), `"{\"map_id\": $mapId}"` (`MovementClient`), `"{\"quantity\":" + amount + "}"` (`BankClient`), and `""`/`"{}"` for no-argument actions (`TaskClient`, `CharacterClient.rest`, `BankClient.buyBankExpansion`).
- No response coupling: clients deserialize independently into `clients/responses/` types.

## Integration

- Referenced by `AccountClient` (`CreateCharacterRequest`), `CharacterClient` (`EquipRequest`, `UnequipRequest`), `BattleClient` (`CombatRequest`), `SimulateClient` (`SimulationBattleRequest`).
- Depends on `models.ArtifactsCharacter` and Jackson annotations only; knows nothing about Spring, OkHttp, services or jobs.
- Not covered by dedicated tests; payload shape is validated indirectly through integration behaviour and the API's `422` responses.
