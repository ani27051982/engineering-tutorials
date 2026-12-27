# Change streams and vector similarity

Author: Animesh Kumar Dubey

A **change stream** lets an application subscribe to changes in a collection, a database or
a whole deployment. Under the hood it reads the replica set's **oplog**, the log of every
write that secondaries replicate from, and returns each insert, update, replace and delete
as an event document. It is how you keep a cache, a search index, an analytics store or
another service in sync without polling, and because every event has a **resume token** a
consumer can stop and continue exactly where it left off. The second half of this lesson
stores small hand-made **embeddings** on products and ranks them by cosine similarity inside
an aggregation pipeline, the brute-force version of what Atlas Vector Search does with an
index.

| File | [`changestreams.py`](changestreams.py) |
|---|---|
| Data | orders written during the demo; 10 products with 4-dimensional embeddings |
| Database | `t_mongodb_changestreams` |
| Tests | `tests/unit/test_mongodb_changestreams.py`, `tests/integration/test_mongodb_changestreams_integration.py`, golden `mongodb-changestreams.txt` |

## How it works

### Watching

```python
with db.orders.watch([{"$match": {"operationType": {"$in": ["insert", "update", "delete"]}}}],
                     full_document="updateLookup", max_await_time_ms=200) as stream:
    ...writes...
    events = read_events(stream, 3)        # exactly 3 events, or TimeoutError after 10 s
```

The server fixes the stream's starting point when `watch()` returns, so writes made after
it are guaranteed to appear. `read_events` calls `try_next()`, which returns `None` when
nothing arrived within `max_await_time_ms`, so the demo reads a known number of events
with a deadline instead of blocking forever. That makes the output deterministic.

An event looks like this (the demo prints only the stable parts):

```
{ _id: { _data: "8263..." },               <- the resume token
  operationType: "update",
  clusterTime: Timestamp(...), wallTime: ISODate(...),
  ns: { db: "t_mongodb_changestreams", coll: "orders" },
  documentKey: { _id: 100 },
  updateDescription: { updatedFields: { status: "shipped" }, removedFields: ["total"], truncatedArrays: [] },
  fullDocument: null }                      <- with updateLookup: the document as it is NOW
```

| Option | Effect |
|---|---|
| pipeline (`$match`, `$project`, ...) | filters events on the server; the replace and the write to another collection never reach the client |
| `full_document="updateLookup"` | update events carry the current document, looked up when the event is read: it may include later changes, or be `null` if the document was deleted since (the demo shows `full=None`) |
| `full_document="whenAvailable"` / `"required"` | the exact post-image, from stored images |
| `full_document_before_change="required"` | the pre-image; needs `collMod` with `changeStreamPreAndPostImages: {enabled: true}` (6.0+) |
| `resume_after=token` | continue after that event |
| `start_after=token` | like `resume_after`, but also works after an `invalidate` event (collection dropped or renamed) |
| `start_at_operation_time=ts` | start at a cluster time, inclusive; the demo takes it from `session.operation_time` after a write |
| `db.watch()`, `client.watch()` | every collection of a database, or of the deployment |
| `show_expanded_events=True` | also DDL events such as `createIndexes` (6.0+) |

### Resuming

The demo reads one of three inserts, saves `stream.resume_token`, closes the stream, writes
a fourth document while nobody listens, and reopens with `resume_after=token`: it receives
the second, third and fourth inserts, nothing twice and nothing lost. Store the token
**after** processing each event and the consumer survives restarts. A crash between the two
delivers that event again, so either make the processing safe to repeat or save the token next
to the processed data in the same transaction. The token is only good while its event is
still in the oplog: if the consumer is down longer than the oplog window, resuming fails
and it must resync.

### Vector similarity without a vector index

Each product has a 4-number embedding on the axes reading, computing, furniture, sound
(real embeddings come from a model and have hundreds of dimensions). Cosine similarity is

    cosine(a, q) = (a . q) / (|a| * |q|)

and `cosine_expression()` builds it as an aggregation expression: `$zip` pairs the two
arrays element by element, `$reduce` adds up the products (the dot product) and the
squares (for `$sqrt` of the norm). The query's norm is computed once in Python. Then
`$sort` by score and `$limit`. Filtering first (`category: "Electronics"`) scores fewer
documents, like the `filter` of `$vectorSearch`.

This is an exact (brute-force) search: every document is scored on every query. It is
fine for a few thousand vectors and the right tool for checking an index's results. For
millions, use an approximate index.

### `$vectorSearch` (not run here)

Atlas Vector Search (and self-managed deployments that run the separate `mongot` search
process) build an HNSW index and answer with `$vectorSearch`. This plain `mongod` rejects
the stage with `SearchNotEnabled` (the demo shows it). The index definition and the query
for the same products would be:

```json
{
  "fields": [
    {"type": "vector", "path": "embedding", "numDimensions": 4, "similarity": "cosine"},
    {"type": "filter", "path": "category"}
  ]
}
```

```python
db.products.aggregate([
    {"$vectorSearch": {
        "index": "product_embeddings",
        "path": "embedding",
        "queryVector": [0.0, 0.3, 0.9, 0.2],
        "numCandidates": 60,          # how many neighbours the HNSW search explores
        "limit": 3,
        "filter": {"category": "Electronics"}}},     # optional pre-filter on indexed fields
    {"$project": {"name": 1, "score": {"$meta": "vectorSearchScore"}}},
])
```

`$vectorSearch` must be the first stage of the pipeline. `"exact": true` (instead of
`numCandidates`) runs an exact nearest-neighbour search.

## Syntax side by side

| | MongoDB | PostgreSQL | Redis |
|---|---|---|---|
| subscribe to changes | change streams (`watch()`) | logical decoding / `LISTEN`-`NOTIFY` | keyspace notifications, Streams |
| resume after a restart | resume token | replication slot position (LSN) | stream entry id |
| exact vector search | `$reduce`/`$zip` pipeline (this lesson) | `ORDER BY embedding <=> q` without an index | `FT.SEARCH` with a FLAT index |
| approximate vector index | `$vectorSearch` (Atlas / mongot) | pgvector HNSW / IVFFlat ([`../../postgresql/pgvector`](../../postgresql/pgvector)) | HNSW in Redis Search ([`../../redis/vectorsearch`](../../redis/vectorsearch)) |

## Run it

```bash
python mongodb/changestreams/changestreams.py
DBS=mongodb python -m pytest -q tests -k mongodb_changestreams
```

## When to use it

- Change streams: cache invalidation, syncing to a search engine or warehouse, reacting
  to new orders, audit trails. Prefer them to polling with `find({updated_at: {$gt: ...}})`.
- Pipeline cosine scoring: small collections, prototypes, and validating a vector index.
- `$vectorSearch`: semantic search and RAG over large collections on Atlas.

## Common mistakes

- Running change streams on a standalone server (they need a replica set or sharded cluster).
- Treating the `updateLookup` document as the state right after that update.
- Saving the resume token before the event is processed (an event is lost on a crash) or
  never saving it (every restart starts from "now").
- Filtering on `fullDocument` and wondering why deletes never arrive.
- Waiting on `next()` in a test or script with no deadline: use `try_next()` and a timeout.
- Comparing vectors from different embedding models, or forgetting that cosine ignores
  length while Euclidean distance does not.
