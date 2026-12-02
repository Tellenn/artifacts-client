# AGENTS.md — artifacts-client

Spring Boot **4.2.0** + Kotlin **2.4.21** application (Java 25), using Spring Data MongoDB.
Fresh scaffold — the real product grows from here.

## Commands

```bash
./mvnw test          # run tests (no local MongoDB required for contextLoads)
./mvnw package        # build jar in target/
docker build -t artifa .   # multi-stage Docker build (Temurin JDK 25 -> JRE 25)
docker run -p 8080:8080 artifa   # needs MongoDB reachable at localhost:27017 (from the container's view)
```

The Maven wrapper is script-only (`.mvn/wrapper/maven-wrapper.properties`); no system Maven needed.

## Layout

- `src/main/kotlin/com/tellenn/artifacts/` — application code (`ArtifaApplication.kt`)
- `src/test/kotlin/` — tests
- `src/main/resources/application.yaml` — config (`spring.application.name: artifa`)
- `pom.xml` — single source of build truth
- `docs/` — shared project docs: start at `docs/README.md` (architecture, game-API
  reference, domain object catalog in `docs/objects.md`, feature roadmap in
  `docs/roadmap.md`). Update docs in the same change as behaviour they describe.

## Conventions

- Kotlin, tab indentation.
- Lombok is wired in via the `kotlin-maven-lombok` compiler plugin; prefer plain Kotlin over annotations where either works.
- MongoDB repositories live under the `com.tellenn.artifacts` package so repository scanning finds them.
- Strict JSR-305 nullability is enforced (`-Xjsr305=strict`).

## Notes

- Dependency versions are **frozen**: direct deps carry explicit `<version>` tags in `pom.xml` (Kotlin ones via the pinned `kotlin.version` property, 2.4.21), and the `spring-boot-starter-parent` 4.2.0 BOM pins all transitives. Bumping anything is a deliberate pom edit, never a silent drift.
- Running the app or integration tests against a real database needs MongoDB on `localhost:27017` (no server is started by the build).
