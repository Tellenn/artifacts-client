# AGENTS.md — artifacts-client

Spring Boot **4.2.0** + Kotlin **2.4.21** application (Java 25), using Spring Data MongoDB.
Fresh scaffold — the real product grows from here.

## Commands

```bash
./mvnw test          # run tests (no local MongoDB required for contextLoads)
./mvnw package        # build jar in target/
docker build -t artifacts-client .   # multi-stage Docker build (Temurin JDK 25 -> JRE 25)
docker run -p 8080:8080 artifacts-client   # needs MongoDB reachable at localhost:27017 (from the container's view)
```

The Maven wrapper is script-only (`.mvn/wrapper/maven-wrapper.properties`); no system Maven needed.

## Layout

- `src/main/kotlin/com/tellenn/artifacts/` — application code (`ArtifactsClientApplication.kt`)
- `src/test/kotlin/` — tests
- `src/main/resources/application.yaml` — config (`spring.application.name: artifacts-client`)
- `pom.xml` — single source of build truth
- `docs/` — shared project docs: start at `docs/README.md` (architecture, game-API
  reference, domain object catalog in `docs/objects.md`, feature roadmap in
  `docs/roadmap.md`). Update docs in the same change as behaviour they describe.

## Conventions

- Kotlin, tab indentation.
- Lombok is wired in via the `kotlin-maven-lombok` compiler plugin; prefer plain Kotlin over annotations where either works.
- MongoDB repositories live under the `com.tellenn.artifacts` package so repository scanning finds them.
- Strict JSR-305 nullability is enforced (`-Xjsr305=strict`).

## Bugs

- **Every bug gets logged and pinned.** A bug fix lands with (a) an entry in
  [`docs/bugs.md`](docs/bugs.md) (symptom, root cause, fix) and (b) a unit or
  integration test that would have caught it. No fix without the test.
- **Fixtures mirror the real payload shape.** When the live API disagrees
  with a test fixture (e.g. it lists every inventory slot, empty ones with a
  blank code), fix the fixture first: faithful fixtures are what turn a live
  bug into a caught one.
- **Renames are repo-wide.** After renaming anything a test or doc mentions,
  grep every reference and run `./mvnw test` before committing.

### Recurring bug classes (check these first)

- **Bag/bank space.** Count occupied slots through `isOccupied`/`InventoryFill`,
  never `inventory.size` vs `inventoryMaxItems`; empty listed slots are not items.
- **Bag full mid-gather.** Bank what was gathered before giving up: a full bag
  must never become a retry loop or a stranded demand.
- **Withdrawals.** Clamp every withdrawal to the character's free space; a
  request bigger than the bag idles the character on 497.
- **Retries and timegates.** Retry a 499 by waiting the seconds parsed from the
  error, keep retries bounded, and avoid blind long sleeps.
- **Mongo dates.** `api_errors.occurredAt` is a BSON Date: filter with
  `ISODate(...)`, never a string (see the `server-mongo` skill).
- **Time-dependent tests.** Drive the clock explicitly (virtual time); never
  race real sleeps against the HTTP dispatcher or concurrent fetches.

## Simulation ground truth

- **The game is the oracle.** When the `/effects` or item catalog leaves a
  detail open (trigger timing, rounding, scope of a rune/potion effect), call
  the official `POST /simulation/fight` endpoint and pin the observed numbers
  in a unit test instead of guessing. Document any interpretation the catalog
  alone forced, and note that it is unverified.
- **The token comes from the environment.** `ARTIFACTS_API_TOKEN` is provided
  by the environment (IntelliJ run configuration or shell export). Never
  hardcode, print or commit it, and keep the token-less test context inert.

## Notes

- Dependency versions are **frozen**: direct deps carry explicit `<version>` tags in `pom.xml` (Kotlin ones via the pinned `kotlin.version` property, 2.4.21), and the `spring-boot-starter-parent` 4.2.0 BOM pins all transitives. Bumping anything is a deliberate pom edit, never a silent drift.
- Running the app or integration tests against a real database needs MongoDB on `localhost:27017` (no server is started by the build).
