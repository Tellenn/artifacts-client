# examples — opt-in diagnostics, inactive by default

## Responsibility

A single sample `CommandLineRunner` demonstrating `db.clients.DatabaseClient` usage
(paging, filtering by name/type, `getItemDetails`). It is a developer scratchpad, not
production behavior.

## Design

- `DatabaseClientExample.kt:15` — `@Component` + `@Profile("db-client-example")`, implementing
  `CommandLineRunner`, so it only exists in the context when that profile is active.
  Constructor-injected `DatabaseClient`; SLF4J logger built via `LoggerFactory` (`:17`).
- `run(vararg args)` (`:19`) executes four demonstrations sequentially:
  1. `getItems(page = 1, size = 10)` — reads `total`/`page`/`pages`, logs each code/name/type (`:23-27`).
  2. `getItems(name = "sword", ...)` — name filter (`:30`).
  3. `getItems(type = "weapon", ...)` — type filter (`:37`).
  4. `getItemDetails(itemCode)` — full detail dump wrapped in `try/catch (e: Exception)` with
     `logger.error` (`:44-59`).
- The only defensive code is a fallback item code when the first page is empty (`:46`).
- No assertions, no return value: output is log lines only.

## Flow

Boot with `--spring.profiles.active=db-client-example` → Spring instantiates the bean →
`run` executes after context refresh → 4 read-only queries → log `"DatabaseClient example completed"` (`:61`).
The main application startup (`MainRuntime`) is **not** disabled by this profile, so both run.

## Integration

- Depends on `db/clients/DatabaseClient` (repository-backed queries) and on the root
  `TellennArtifactsClientApplication` component scan — it lives under
  `com.tellenn.artifacts.examples`, which is inside the scanned base package.
- Nothing imports or calls this class: it is inert unless the profile is enabled, and no
  test, job or service references it.
- Because it is a `CommandLineRunner` alongside `MainRuntime` (`ApplicationRunner`), enabling
  the profile in production would start the whole bot **and** run the example queries. Treat
  it as a template to copy, not a supported entry point.
- No circular dependency. The only coupling risk is the shared Spring context: any future
  `DatabaseClient` signature change silently invalidates this file at compile time (it is
  compiled, therefore it must keep building even though it never runs).
