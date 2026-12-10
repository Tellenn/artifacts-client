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
- Databases on the server: `artifacts`, `beta-artifacts`, `test-artifacts` (plus `admin`, `config`, `local`).
- `artifacts` collections include: `monsterData`, `clientErrors`, `itemDetails`, `transition_mappers`,
	`effects`, `gathering_tasks`, `resources`, `craftedItems`, `mapData`, `raids`, `bankItems`, `server_versions`.

Useful snippets:

```bash
# list databases / collections
docker exec <c> mongosh --quiet --eval 'db.adminCommand({listDatabases:1}).databases.map(d=>d.name)'
docker exec <c> mongosh --quiet artifacts --eval 'db.getCollectionNames()'

# document counts per collection
docker exec <c> mongosh --quiet artifacts --eval 'db.getCollectionNames().map(n=>n+": "+db.getCollection(n).countDocuments()).join("\n")'

# inspect documents (always bounded)
docker exec <c> mongosh --quiet artifacts --eval 'JSON.stringify(db.itemDetails.find({}).limit(3).toArray(), null, 2)'

# filter by field
docker exec <c> mongosh --quiet artifacts --eval 'JSON.stringify(db.itemDetails.find({code:"SOME_CODE"}).toArray(), null, 2)'

# aggregate
docker exec <c> mongosh --quiet artifacts --eval 'JSON.stringify(db.mapData.aggregate([{$group:{_id:"$type", n:{$sum:1}}}]).toArray())'

# indexes
docker exec <c> mongosh --quiet artifacts --eval 'JSON.stringify(db.itemDetails.getIndexes())'
```

## clientErrors (the error log)

Every failed API call is persisted in `artifacts.clientErrors`. Document shape:

```
{ clientType, endpoint, requestMethod, requestParams, responseBody,
  errorCode, errorMessage, character, stackTrace, timestamp, _class }
```

- **`timestamp` is a BSON `Date`, not a string.** Filter with `ISODate(...)`.
  Comparing it to a string (e.g. `{$gte:"2026-12-10"}`) silently matches
  nothing, because BSON sorts Date below String. If a date filter returns
  `[]` while documents visibly exist, this is the first thing to check.
- Error codes seen in practice: `429` rate limit, `494` name already in use,
  `497` inventory full, `404` not found, `478` missing items, `496`
  conditions not met, `499` cooldown, `500`/`502` server errors.

```bash
# volume per day (most recent first)
docker exec <c> mongosh --quiet artifacts --eval 'JSON.stringify(db.clientErrors.aggregate([{$group:{_id:{$substr:["$timestamp",0,10]}, n:{$sum:1}}},{$sort:{_id:-1}},{$limit:10}]).toArray())'

# breakdown by code + endpoint for a period
docker exec <c> mongosh --quiet artifacts --eval 'JSON.stringify(db.clientErrors.aggregate([{$match:{timestamp:{$gte:ISODate("2026-12-10T00:00:00Z")}}},{$group:{_id:{code:"$errorCode",endpoint:"$endpoint"}, n:{$sum:1}}},{$sort:{n:-1}},{$limit:10}]).toArray())'

# most recent error of one code, without the huge character payload
docker exec <c> mongosh --quiet artifacts --eval 'JSON.stringify(db.clientErrors.find({errorCode:494},{_id:0,endpoint:1,errorMessage:1,responseBody:1,timestamp:1}).sort({timestamp:-1}).limit(3).toArray())'
```

## Cleanup / retention

`clientErrors` is an append-only log and grows forever. Before deleting:

1. Agree on the exact filter with the user (retention window or error codes).
2. Archive into the same DB first (reversible, no host disk needed):

```bash
docker exec <c> mongosh --quiet artifacts --eval 'db.clientErrors.aggregate([{$match:{timestamp:{$lt:ISODate("2026-11-10T00:00:00Z")}}},{$out:"clientErrors_archive_20261110"}]).toArray().length'
```

3. Delete only the same filter, and report `deletedCount`:

```bash
docker exec <c> mongosh --quiet artifacts --eval 'JSON.stringify(db.clientErrors.deleteMany({timestamp:{$lt:ISODate("2026-11-10T00:00:00Z")}}))'
```

Cleaning the log does not fix the underlying errors: check the breakdown first
(an active retry loop shows up as one endpoint+code repeating every minute).

## Safety rules

- **Read-only by default.** Never run `insert*`, `update*`, `delete*`, `drop*`, `$out`/`$merge`, or index
  creation without explicit user confirmation of the exact operation.
- **Never dump whole collections.** `clientErrors` alone has 20k+ documents: always use `countDocuments()`,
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
