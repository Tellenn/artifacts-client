# src/main/kotlin/com/tellenn/artifacts/config/

## Responsibility

Spring `@Configuration` beans (inbound HTTP security + CORS, STOMP/WebSocket broker), the
hard-coded character roster, and the `@ConfigurationProperties` class for crafting policy.
No business logic and no persistence here.

## Design

Five files, four of them Spring-configured:

- `CharacterConfig` — plain class (not a bean) with a companion object. The roster is hard-coded:
  `Renoir` (crafter, `robin_hood`), `Cloud` (fighter, `gold_founder`), `Aerith` (alchemist,
  `necromancer`), `Kepo` (miner, `vip_founder`), `Gustave` (woodworker, `zombie`). The `job`
  string is the dispatch key for `ThreadService.runDefaultBehavior`; an unknown value produces
  `UnknownJobException` at runtime, not at compile time. `skin` is only forwarded to sync
  (`CharacterSyncService`). `getPredefinedCharactersMap()` is defined but **never called**.
- `SecurityConfig` — `SecurityFilterChain` with `anyRequest().permitAll()`, CSRF disabled, and a
  `CorsConfigurationSource` registered on `/**` (origins: localhost:4200/8080/8081 and
  `https://ui-artifacts.tellenn.com`; all methods incl. `CONNECT`; headers `*`;
  `allowCredentials = true`; maxAge 3600).
- `WebSocketConfig` — `@EnableWebSocketMessageBroker`, simple broker on `/topic`, app prefix
  `/app`, STOMP endpoint `/ws` with SockJS and `setAllowedOriginPatterns("*")`.
- `CraftingProperties` — `@ConfigurationProperties("artifacts.crafting")`, bound by
  `@ConfigurationPropertiesScan` on the application. Defaults: 9 rare materials
  (gems, crystals, `enchanted_fabric`, `magical_cure`), `defaultRareReserve = 10`, per-code
  override map.
  Helpers `isRare()` / `reserveFloor()`.
- `WebConfig` — **entirely commented out** (dead file): the `WebMvcConfigurer` CORS block it
  contains is not active; CORS comes only from `SecurityConfig`.

Notable gaps: no authentication whatsoever despite `spring-boot-starter-security` being on the
classpath (`UserDetailsServiceAutoConfiguration` is excluded in `application.properties`);
`/actuator/health|info|prometheus` are exposed with `show-details=always` and are therefore
publicly readable; `/ws` accepts every origin, bypassing the CORS whitelist; `CraftingProperties`
has no validation annotations (a negative reserve is accepted silently).

## Flow

Nothing flows through this package at request time. Beans are created at startup: `SecurityConfig`
installs the filter chain and CORS rules for every inbound HTTP call (including `/actuator`),
`WebSocketConfig` wires STOMP, and `CraftingProperties` is injected where craft decisions are made.

## Integration

- `CharacterConfig` is consumed by `ThreadService` (thread per character), `MainRuntime`
  (startup), `services/sync/CharacterSyncService`, `services/WebSocketService`,
  `services/MaterialResponsibility`, `clients/ClientMetrics` and `clients/BaseArtifactsClient`
  (cooldown parsing + error context).
- `CraftingProperties` is consumed by `services/CraftLevelingService` (rare-material floor).
- `SecurityConfig`/`WebSocketConfig` govern access to every endpoint exposed by
  `controller/` (`/characters`, `/items`, `/bank/**`, `/gathering-tasks`, `/merchant/**`,
  `/grand-exchange/**`, `/simulate/**`) plus the STOMP feed `/topic/characters`.
