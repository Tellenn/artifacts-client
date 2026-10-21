# src/main/kotlin/com/tellenn/artifacts/db/config/

## Responsibility

Single class, `MongoConfig`: tells Spring Data where the Mongo repository interfaces live so they
are discovered and proxied. Nothing else — connection settings come from
`application.properties` / `SPRING_DATA_MONGODB_*` env vars, and `MongoTemplate` comes from
Boot's auto-configuration (`MongoAutoConfiguration` + `MongoDataAutoConfiguration`).

## Design

```kotlin
@Configuration
@EnableMongoRepositories(basePackages = ["com.tellenn.artifacts.db.repositories"])
class MongoConfig
```

- `@EnableMongoRepositories` is partially redundant: `TellennArtifactsClientApplication` is a
  `@SpringBootApplication` in `com.tellenn.artifacts`, so Boot already scans that package. The
  explicit annotation only pins the base package.
- **No customisation at all**: no `MongoTemplate` bean, no `MongoCustomConversions`, no
  `@EnableMongoAuditing`, no `GridFsTemplate`, no `WriteConcern`/`ReadPreference`, no
  `@EnableTransactionManagement` config, no index bootstrap.
- Consequence: mapping is purely property-name based (documents carry almost no annotations), so
  a renamed Kotlin field silently changes the persisted field name; `Instant` relies on the
  default JSR-310 converters; `_id` typing is whatever the document declares.
- **No index creation anywhere** in the module: no `@Indexed`/`@CompoundIndex`, no
  `IndexOperations.ensureIndex`, no migration/init script. Production DB therefore starts from a
  bare Mongo with only the implicit `_id` index.

## Flow

Startup only: Boot creates the Mongo client from
`spring.data.mongodb.host/port/database` (defaults `localhost:27017`, database `artifacts`) or
from `SPRING_DATA_MONGODB_URI`; `MongoConfig` then triggers repository interface scanning before
the services/jobs that need them are instantiated. Runtime traffic goes
`Repository`/`MongoTemplate` → driver → Mongo, with nothing intercepted here.

Configuration inconsistency to be aware of: `docker-compose.yml` sets
`SPRING_DATA_MONGODB_URI=mongodb://mongo:27017/tellenn-artifacts` **and**
`SPRING_DATA_MONGODB_DATABASE=artifacts`; the URI's database segment wins, so the container writes
to `tellenn-artifacts` unless the URI is changed. The Compose Mongo service is a **standalone**
server (no `--replSet`), which means Mongo multi-document transactions are unavailable — the
`@Transactional` on `BankItemSyncService.syncAllItems` is therefore decorative, and atomicity
must come from the `findAndModify`/pipeline operations in `db/repositories`.

## Integration

No collaborator references `MongoConfig` directly. It is the wiring seam for the whole `db/`
package: every repository (`db/repositories/*`, injected into `services/` and `jobs/`) and every
`MongoTemplate`-based custom impl (`GatheringTaskRepositoryImpl`, `CraftedItemRepositoryImpl`) and
facade (`db/clients/ItemMongoClient`, `MapMongoClient`) depends on what it enables. Test slices
bypass it via `config/MongoTestBase` + `MongoTestConfiguration` (Testcontainers) rather than
overriding it.
