# src/main/kotlin/com/tellenn/artifacts/controller/

## Responsibility

Inbound HTTP adapters: translate REST calls from the dashboard (`ui-artifacts.tellenn.com`) into
calls on services, repositories or the Artifacts API clients, and shape the HTTP response. Seven
`@RestController` classes, no business logic (one exception, see Design).

## Design

- Constructor injection only, one collaborator set per controller. `@RequestMapping` is used for
  the three "command" controllers (`/bank`, `/merchant`, `/grand-exchange`); the others map
  absolute paths (`/characters`, `/items`, `/gathering-tasks`, `/simulate`).
- Command endpoints answer `ResponseEntity`: `202 ACCEPTED` (`{"status":"accepted"}`) when a mission
  was queued on a character thread, `409 CONFLICT` (`{"status":"rejected","reason":...}`), and
  `400 BAD_REQUEST` (`"invalid"`) for payload validation. Response DTOs are local data classes
  declared inside the controller file (`GeBuyRequest`, `GeSellRequest`, `GeCancelRequest`,
  `GeMissionResponse`, `MerchantBuyRequest`, `MerchantMissionResponse`).
- Read endpoints return domain/model objects directly (`BankItemDocument`, `ItemDetails`,
  `ArtifactsCharacter`, `MerchantOffer`, `GatheringTaskStatus`), i.e. Mongo documents leak into
  the HTTP contract.
- Notable deviations: (1) `ItemController` injects `ItemRepository` and returns `findAll()`
  directly — persistence in a controller, bypassing the service layer; (2) validation is manual
  `when`/`isBlank()` checks, no Bean Validation dependency exists; (3) there is **no
  `@ControllerAdvice`/`@ExceptionHandler`** anywhere, so a typed `ArtifactsApiException` thrown
  downward surfaces as a generic Spring 500; (4) no authentication/authorization at all
  (`SecurityConfig` permits everything); (5) `CharacterController.getAllItems()` is misnamed (it
  returns characters) and calls the live API on every request; (6) `GrandExchange` and `Merchant`
  missions are hard-wired to the `Aerith` trader inside the services, not visible from the API.

## Flow

```
HTTP GET  /characters              -> AccountClient.getCharacters() (live Artifacts API)
HTTP GET  /characters/objectives   -> CharacterContextService.getAllObjectives() (in-memory map)
HTTP GET  /items                   -> ItemRepository.findAll() (MongoDB, no service)
HTTP GET  /bank/items|/details     -> BankService.getAllItems() | getBankDetails()
HTTP GET  /gathering-tasks         -> GatheringTaskService.getQueueStatus() (Mongo queue)
HTTP GET  /merchant/offers         -> MerchantService.listBuyableItems() (NpcClient + EventClient)
HTTP POST /merchant/buy            -> MerchantOrderService.requestBuy -> ThreadService.assignMissionAsync
HTTP POST /grand-exchange/buy|sell|cancel -> GrandExchangeOrderService (pre-checks + async mission)
HTTP POST /simulate/{name}         -> AccountClient.getCharacter -> BattleSimulatorService.simulateWithApi (game API, rate-limited)
HTTP POST /simulate/local/{name}   -> AccountClient.getCharacter -> BattleSimulatorService.simulateLocally (Monte-Carlo, offline)
```

`useBankItems=true` makes `BattleSimulatorController` overlay the best bank equipment on the
character map (`EquipmentService.findBestEquipmentForMonsterInBank`) before simulating;
`includeLogs=false` (default) strips per-run logs from the local result.

## Integration

Consumers: the Angular dashboard over CORS-allowed origins, plus `/actuator/{health,info,prometheus}`.
`simulate/local` is safe to call in a loop (no network); `simulate` and `merchant/offers` consume
the external API quota; the `POST` commands share the single-thread-per-character invariant of
`ThreadService` (a second human mission is rejected with 409, not queued).

Existing tests: `BattleSimulatorControllerTest`, `GrandExchangeControllerTest`, `ItemControllerTest`
(the last one is a plain Mockito unit test, not an HTTP slice test).
