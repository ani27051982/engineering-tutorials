# Vector search with Redis Search: HNSW and FLAT indexes, KNN, hybrid filters, range queries

Author: Animesh Kumar Dubey

An embedding turns a piece of content into a list of numbers so that similar content gets
nearby vectors. Vector search finds the stored vectors closest to a query vector: the
building block of semantic search, recommendations and retrieval-augmented generation (RAG).
Redis Stack's Search module indexes a vector stored in a hash field, keeps the index up to
date on every `HSET`, and answers k-nearest-neighbour (KNN) queries that can be combined with
ordinary TAG, NUMERIC and TEXT filters. The lesson uses eight movies with hand-made
four-number embeddings (space, romance, crime, comedy), so every result can be predicted by
eye and checked with numpy.

| Script | [`vectorsearch.py`](vectorsearch.py) (Python, redis-py, numpy) |
|---|---|
| Keys and indexes | hashes `t:vectorsearch:movie:<id>`, indexes `t_vectorsearch_idx` (HNSW) and `t_vectorsearch_flat_idx` (FLAT), both `PREFIX 1 t:vectorsearch:` |
| Tests | `tests/unit/test_redis_vectorsearch.py` (bytes, query text, cosine maths), `tests/integration/test_redis_vectorsearch_integration.py`, golden output `tests/regression/golden/redis-vectorsearch.txt` |

## How it works

**The index.**

```
FT.CREATE t_vectorsearch_idx ON HASH PREFIX 1 t:vectorsearch: SCHEMA
  title TEXT  genre TAG  year NUMERIC SORTABLE
  embedding VECTOR HNSW 10 TYPE FLOAT32 DIM 4 DISTANCE_METRIC COSINE M 16 EF_CONSTRUCTION 200
```

The number after `HNSW` counts the attribute tokens that follow (5 name/value pairs = 10).
Every hash whose key starts with the prefix is indexed when it is written; there is no
separate insert into the index. `FT.INFO` reports `num_docs`, `percent_indexed` (1.0 when a
background scan of existing keys has finished) and `hash_indexing_failures`.

**The vector format.** A `FLOAT32` vector is stored as raw bytes: `DIM` little-endian 32-bit
floats, `np.asarray(v, dtype="<f4").tobytes()`, 16 bytes for 4 dimensions. A vector of the
wrong length is **not** an error on `HSET`: the hash is stored but left out of the index, and
`hash_indexing_failures` goes up (the demo's "Broken" movie). `to_bytes` checks the length in
the client to catch this early.

**KNN query.**

```
FT.SEARCH t_vectorsearch_idx "*=>[KNN 3 @embedding $vec AS score]"
  PARAMS 2 vec <16 bytes> SORTBY score RETURN 4 title genre year score DIALECT 2
```

`$vec` is a query parameter, which needs `DIALECT 2` or later. With `COSINE` the score is a
**distance**, `1 - cosine similarity`: 0 means the same direction, 1 unrelated, 2 opposite.
Sort ascending. For the query `[1, 0, 0, 0]` (pure space) the nearest are Star Voyage (0.008),
Moon Colony (0.025) and Galaxy Lovers (0.307), and numpy computes the same distances.

**Hybrid query.** A filter before `=>` restricts the candidates first and KNN ranks only what
matches: `(@genre:{romance})=>[KNN 2 ...]` returns the two romance movies closest to a space
vector. `(@genre:{scifi|comedy} @year:[2014 +inf])=>[KNN 3 ...]` matches only two movies, so
it returns two. Redis chooses between filtering first (brute force over the matches) and
searching the graph in batches, depending on how selective the filter is.

**Range query.** `@embedding:[VECTOR_RANGE 0.1 $vec]=>{$YIELD_DISTANCE_AS: score}` returns every
vector within a distance instead of a fixed count.

**HNSW or FLAT.** FLAT compares the query with every vector: exact, O(n). HNSW walks a layered
proximity graph: approximate, but sub-linear, tuned with `M` (links per node), `EF_CONSTRUCTION`
(build effort) and `EF_RUNTIME` (search effort, default 10). On eight movies both return the
same neighbours, which the demo and the tests check. The FLAT index is created after the
movies exist, so its documents are added by a background scan: `create_index` waits until
`FT.INFO` shows `percent_indexed` 1 and `indexing` 0, otherwise an early query could miss
documents (an intermittent test failure taught this one).

## Syntax side by side

| | Redis Search | PostgreSQL + pgvector | Oracle 23ai | MongoDB 8.0 |
|---|---|---|---|---|
| Vector column | hash field, `VECTOR` in the index schema | `vector(4)` | `VECTOR(4, FLOAT32)` | array field |
| Index | `HNSW` or `FLAT` in `FT.CREATE` | `USING hnsw (embedding vector_cosine_ops)` or `ivfflat` | `CREATE VECTOR INDEX ... ORGANIZATION INMEMORY NEIGHBOR GRAPH` (HNSW) | Atlas Vector Search index (Atlas; not in the 8.0 Community server used here) |
| KNN query | `*=>[KNN 3 @embedding $vec AS score]` | `ORDER BY embedding <=> $1 LIMIT 3` | `ORDER BY VECTOR_DISTANCE(v, :q, COSINE) FETCH APPROX FIRST 3 ROWS ONLY` | `$vectorSearch` aggregation stage |
| Filter | TAG / NUMERIC / TEXT before `=>` | ordinary `WHERE` | ordinary `WHERE` | `filter` inside `$vectorSearch` |
| Distance | `COSINE`, `L2`, `IP` | `<=>` cosine, `<->` L2, `<#>` negative inner product | `COSINE`, `EUCLIDEAN`, `DOT`, ... | `cosine`, `euclidean`, `dotProduct` |

SQL Server 2022 has no vector type; vectors there are stored as JSON or binary and compared
in application code. Redis is attractive when the vectors are already next to cached data and
queries must be answered in milliseconds; a relational database is attractive when the
vectors must join and filter against the rest of the data transactionally.

## Run it

```bash
python3 redis/vectorsearch/vectorsearch.py
DBS=redis python3 -m pytest -q tests -k redis_vectorsearch
```

Needs Redis Stack (or Redis 8, where Search is built in); plain Redis 7.4 without the Search
module answers `unknown command 'FT.CREATE'`.

## When to use it

- Semantic search and RAG retrieval over up to millions of vectors that fit in memory.
- Recommendations ("more like this") combined with business filters (in stock, region, year).
- Low-latency lookups next to a Redis cache. For vectors that need transactions and joins with
  relational data, pgvector or Oracle 23ai vectors keep everything in one database.

## Common mistakes

- Storing the vector as JSON text or float64 bytes in a `FLOAT32` field: the document is
  silently not indexed. Check `hash_indexing_failures`.
- Reading a COSINE score as a similarity (bigger is better). It is a distance.
- Forgetting `DIALECT 2` with `PARAMS`, or forgetting `SORTBY score` and relying on the
  default order.
- Returning the vector field with `decode_responses=True`: its bytes are not valid UTF-8.
- Querying an index created over existing data before its background scan has finished.
- Creating the index under a name that exists (`Index already exists`); drop it first.
  `FT.DROPINDEX` keeps the hashes unless you add `DD`.
- Mixing embedding models: vectors from different models are not comparable, even when they
  have the same number of dimensions.
