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
