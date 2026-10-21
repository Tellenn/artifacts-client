# src/main/kotlin/com/tellenn/artifacts/services/ws/

## Responsibility

Internal one-way broadcast channel: turns internal application state (mostly character snapshots
read from API responses) into STOMP messages pushed to subscribers of the embedded Spring broker.
It holds no state, no history, no retry — a pure fire-and-forget fan-out.

## Design

- The package is a single class, `MessageService.kt:7-11`:
  `class MessageService(private val messagingTemplate: SimpMessagingTemplate)` with one method
  `sendCharacterMessage(message: String)` that calls
  `messagingTemplate.convertAndSend("/topic/characters", message)`.
- Payload is a `String`, not a DTO: the caller does the serialisation (`character.toString()` in
  `clients/BaseArtifactsClient.kt:54`, i.e. a Kotlin `Map` `toString()`, not JSON).
- Broker is configured in `config/WebSocketConfig.kt`: `@EnableWebSocketMessageBroker`,
  simple broker on `/topic`, app prefix `/app`, STOMP endpoint `/ws` with SockJS and
  `setAllowedOriginPatterns("*")`. So `/topic/characters` is a broadcast topic, no queue semantics.
- `MessageService` is injected through `clients/BaseClientDependencies.kt:12` rather than being
  called from a service, so every HTTP client (all subclasses of `BaseArtifactsClient`) gets the
  same singleton instance.
- No authentication, no topic validation, no backpressure handling: `convertAndSend` returns
  immediately even if nobody is subscribed, and exceptions bubble to the caller's `try/catch`
  (swallowed and logged at `warn` in `BaseArtifactsClient.kt:55-57`).
- Deliberately unrelated to the Artifacts MMO WebSocket client (`services/WebSocketService.kt`),
  which is an OkHttp consumer, not a Spring broker producer. The name collision is the main trap:
  `ws/` = outbound to browsers, `services/WebSocketService.kt` = inbound from the game server.

## Flow

Producer side:

1. An API call returns JSON (`responseBodyString`) in `BaseArtifactsClient` — see the two call sites
   `BaseArtifactsClient.kt:234` (standard request path) and `:294` (error/last-resort path).
2. `handleCharacter(responseBodyString)` (`BaseArtifactsClient.kt:48-58`) parses the envelope with
   Jackson into `Map<String, Any>`, digs `data.character`, returns early if absent or empty, then
   calls `messageService.sendCharacterMessage(character.toString())`.
3. `MessageService` publishes to `/topic/characters`; Spring's simple broker forwards to every
   open STOMP session subscribed to that destination.

Note the ordering effect: the broadcast happens *inside* the client call, on the character thread
that performed the action, so message order follows API call order per character, but interleaves
arbitrarily across the five character threads. There is no per-character topic, hence no way for a
subscriber to filter server-side — the UUID/name must be inside the payload string.

## Integration

- Trigger: `clients/BaseArtifactsClient.handleCharacter`, wired via `BaseClientDependencies`
  (component dependency holder, not a Spring config bean of `ws/`).
- Transport: `config/WebSocketConfig.kt` (`/ws` SockJS endpoint, `/topic` simple broker).
- Consumers: browser/UI STOMP clients of `/topic/characters`; within the JVM nothing subscribes, so
  the service has no test coverage and no in-repo callback path.
- Metrics are **not** produced here: `services/WebSocketService.recordIncomingEvent`
  (`services/WebSocketService.kt:386-392`) writes to `services/EventMetrics` (Micrometer,
  `artifacts_events` style counters) and excludes `grandexchange*` messages. `ws/` is therefore
  event *diffusion*, not metrics collection — do not route Prometheus concerns through it.
- Lifecycle: created by Spring, no connect/disconnect/shutdown logic; it lives and dies with the
  application context, unlike the game WebSocket client whose shutdown is explicit in
  `MainRuntime.cleanup()`.
