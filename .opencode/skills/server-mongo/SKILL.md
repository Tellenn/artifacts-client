---
name: server-mongo
description: Access and query the MongoDB running on the ubuntu server (via the ssh-mcp-server MCP connection). Use when the user asks to inspect, query, count, or debug server-side data, collections, or documents.
---

# Server MongoDB access

The production/dev MongoDB lives on the ubuntu server (`kyn@176.138.215.231`) and runs
inside Docker. There is no `mongosh` on the host: always query through the container.

## Access path

1. Use the `ssh-mcp-server` MCP tools (connection name `default`):
	- `execute-command` for queries
	- `read-file` / `write-file` / `upload` / `download` for files on the server
	- `job-start` + `job-status` for anything long-running
2. Find the Mongo container (name can change after redeploys):

```bash
docker ps --format '{{.Names}}\t{{.Image}}\t{{.Ports}}' | grep -i mongo
```

Currently: `artifacts-client-mongo-1` (image `mongo`, `0.0.0.0:27017->27017`). No auth is enabled.

## Query recipe

```bash
docker exec <container> mongosh --quiet <database> --eval '<javascript>'
```

- Wrap output in `JSON.stringify(...)` (or use `.forEach(printjson)`) so results are parseable.
- The running app's database is **`tellenn-artifacts`** (set by `SPRING_MONGODB_DATABASE`
  on the app container). Other databases present: `artifacts` (legacy deployment),
	`beta-artifacts`, `test-artifacts`, `artifacts-sandbox` (plus `admin`, `config`, `local`).
- `tellenn-artifacts` collections: `api_errors`, `bank_state`, `catalog_items`,
	`catalog_monsters`, `catalog_npc_items`, `catalog_npcs`, `catalog_resources`,
	`world_events`, `world_tiles`.
- The legacy `artifacts` database still holds the reference catalogs (`monsterData`,
	`itemDetails`, `mapData`, `raids`, ...).

Useful snippets:

```bash
# list databases / collections
docker exec <c> mongosh --quiet --eval 'db.adminCommand({listDatabases:1}).databases.map(d=>d.name)'
docker exec <c> mongosh --quiet tellenn-artifacts --eval 'db.getCollectionNames()'

# document counts per collection
docker exec <c> mongosh --quiet tellenn-artifacts --eval 'db.getCollectionNames().map(n=>n+": "+db.getCollection(n).countDocuments()).join("\n")'

# inspect documents (always bounded)
docker exec <c> mongosh --quiet tellenn-artifacts --eval 'JSON.stringify(db.world_events.find({}).limit(3).toArray(), null, 2)'

# aggregate
docker exec <c> mongosh --quiet tellenn-artifacts --eval 'JSON.stringify(db.world_events.aggregate([{$group:{_id:"$type", n:{$sum:1}}}]).toArray())'
```

## api_errors (the error log)

Every failed game API call is persisted in `tellenn-artifacts.api_errors`
(`ApiErrorRecord`, written by `GameApiHttp.recordFailure`). The legacy
`artifacts.clientErrors` collection belongs to an older deployment and is not
written anymore - look in `api_errors` first.

Document shape:

```
{ occurredAt, method, path, params, statusCode, errorCode, message,
  errorData, requestBody, responseBody, character, exception, stackTrace }
```

- **`occurredAt` is a BSON `Date`, not a string.** Filter with `ISODate(...)`.
  Comparing it to a string (e.g. `{$gte:"2026-12-10"}`) silently matches
  nothing, because BSON sorts Date below String. If a date filter returns
  `[]` while documents visibly exist, this is the first thing to check.
- Status codes seen in practice: `429` rate limit, `494` name already in use,
  `495`/`595` no path to the destination map, `496` conditions not met,
  `497` inventory full, `499` cooldown, `596` map blocked (e.g. a layer-less
  move resolved on the character's live layer), `598` bank not found, `404`,
  `478`, `500`, `502`.

```bash
# breakdown by status + path
docker exec <c> mongosh --quiet tellenn-artifacts --eval 'JSON.stringify(db.api_errors.aggregate([{$group:{_id:{code:"$statusCode",path:"$path"}, n:{$sum:1}}},{$sort:{n:-1}},{$limit:15}]).toArray())'

# errors for one character in a period
docker exec <c> mongosh --quiet tellenn-artifacts --eval 'JSON.stringify(db.api_errors.aggregate([{$match:{character:"Tellenn", occurredAt:{$gte:ISODate("2026-12-10T00:00:00Z")}}},{$project:{_id:0,occurredAt:1,path:1,statusCode:1,message:1}},{$sort:{occurredAt:-1}},{$limit:20}]).toArray())'

# most recent errors, without the large bodies
docker exec <c> mongosh --quiet tellenn-artifacts --eval 'JSON.stringify(db.api_errors.find({},{_id:0,occurredAt:1,path:1,statusCode:1,message:1}).sort({occurredAt:-1}).limit(10).toArray())'
```

## Cleanup / retention

`api_errors` is an append-only log. Before deleting:

1. Agree on the exact filter with the user (retention window or status codes).
2. Archive into the same DB first (reversible, no host disk needed):

```bash
docker exec <c> mongosh --quiet tellenn-artifacts --eval 'db.api_errors.aggregate([{$match:{occurredAt:{$lt:ISODate("2026-11-10T00:00:00Z")}}},{$out:"api_errors_archive_20261110"}]).toArray().length'
```

3. Delete only the same filter, and report `deletedCount`:

```bash
docker exec <c> mongosh --quiet tellenn-artifacts --eval 'JSON.stringify(db.api_errors.deleteMany({occurredAt:{$lt:ISODate("2026-11-10T00:00:00Z")}}))'
```

Cleaning the log does not fix the underlying errors: check the breakdown first
(an active retry loop shows up as one path+code repeating every minute).

## Safety rules

- **Read-only by default.** Never run `insert*`, `update*`, `delete*`, `drop*`, `$out`/`$merge`, or index
  creation without explicit user confirmation of the exact operation.
- **Never dump whole collections.** Always use `countDocuments()`,
  `find(...).limit(n)`, projections, or aggregation. Add `.maxTimeMS(5000)` when scanning large collections.
- **Never print secrets.** Project fields before printing documents if a collection could hold tokens,
  credentials, or personal data.
- Quote JS carefully: use single quotes around `--eval` and double quotes inside, or escape `$` in bash
  (single quotes avoid shell expansion entirely).
- Use `timeout` on `execute-command` for long queries (default 30s) or `job-start` for very long ones.

## Troubleshooting

- `mongosh: not found` on the host is expected: run it inside the container.
- If `docker exec` fails, check `docker ps -a` (container stopped?) and `docker logs <container>`.
- A query with no output may have failed silently: drop `--quiet` or add `--eval 'printjson(...)'` to see errors.
