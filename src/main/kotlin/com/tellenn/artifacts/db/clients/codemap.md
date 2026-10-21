# src/main/kotlin/com/tellenn/artifacts/db/clients/

## Responsibility

Read-side query facades that mimic the Artifacts HTTP API shape (`ArtifactsArrayResponseBody`:
data + total + page + size + pages) but answer from MongoDB. They exist so callers can swap
"ask the API" for "ask the local replica" without changing call sites. Low level is
`MongoTemplate` / repository interfaces — no HTTP, no OkHttp here.

## Design

Three components, only one of which is live:

- **`MapMongoClient`** (live): `getMaps(name, content_type, content_code, x, y, page, size)` and
  `getMapById(mapId)`. Hybrid strategy: with any filter it builds a `MongoTemplate` `Query`
  (regex on `name`, equality on `x`/`y`, `interactions.content.type` / `.content.code`), applies
  `PageRequest.of(page - 1, size, Sort.by(ASC, "name"))`, then runs a **second** `count` query;
  with no filter it falls back to `mapRepository.findAll(pageable)`.
- **`DatabaseClient`** (effectively dead): same `getItems` shape as `ItemMongoClient` but only one
  filter is honoured (first non-null of name → type → subtype → level → tradeable), and
  `getItemDetails(code)` uses `itemRepository.findById(code)` — broken, `ItemDetails` has no
  `@Id`, so `_id` is a generated `ObjectId` and the lookup always throws `NoSuchElementException`.
- **`ItemMongoClient`** (unused): richer `getItems` adding `minLevel`/`maxLevel` via a
  `MongoTemplate` range query; zero call sites outside this package.

Shared conventions/quirks: `page` is 1-based at the boundary and converted with `page - 1`;
the count query mutates the paged `Query` with `query.skip(-1).limit(-1)`; `Sort` is always by
`name` (so `MapData`/`ItemDetails` documents must carry a `name` field); total pages are computed
manually as `count / size + (count % size > 0 ? 1 : 0)`.

## Flow

Caller → client → single `MongoTemplate.find` + `MongoTemplate.count` (or one repository call) →
`ArtifactsArrayResponseBody`. Purely read-only: nothing here writes, and no caching or projection
is applied — full documents are fetched, including nested `interactions`/`effects` arrays.

Because filters are built with `Criteria.where("...")`, they bypass Spring Data field mapping:
paths must match the **persisted** names (`interactions.content.code`, not the Kotlin
`MapContent` accessor). Note the divergence with `MapRepository.findByCellContentType`, which
queries a `cells.content.type` path that does not exist on `MapData`.

No indexes back these queries (none are declared in the module): every filtered `find` and every
`count` is a collection scan, and each page request costs two of them.

## Integration

- `MapMongoClient` — `services/MapService` (`getMaps`, `getMapById` for pathfinding and teleport
  resolution), `services/TeleportService` (`getMapById` to read `region`), `services/ResourceService`.
- `DatabaseClient` — only `examples/DatabaseClientExample`, itself guarded by
  `@Profile("db-client-example")`.
- `ItemMongoClient` — no consumers; safe to treat as legacy duplication of `DatabaseClient`.
