# pgvector: similarity search inside PostgreSQL

Author: Animesh Kumar Dubey

An embedding model turns a piece of text (or an image, or a product) into a vector: a list of
numbers placed so that things with similar meaning end up close together. Searching by
meaning then becomes "find the stored vectors nearest to the query's vector". pgvector adds a
`vector` type, distance operators and two approximate nearest-neighbour (ANN) index types to
PostgreSQL, so semantic search runs as an ordinary `ORDER BY ... LIMIT` query that can join and
filter your other tables. This lesson uses hand-made 3-dimensional vectors (books, gadgets,
furniture) for the seed's ten products, so every distance and ranking is deterministic and
easy to reason about; real embeddings have hundreds or thousands of dimensions.

| Script | [`postgresql.sql`](postgresql.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (products) plus a `product_embeddings` table it creates |
| Checked results | [`expected.json`](expected.json); plans, settings and the extension version are printed with `-- show:` |
| Needs | the `pgvector/pgvector:pg17` image (pgvector 1.0) from [`../../docker-compose.yml`](../../docker-compose.yml) |

## How it works

```sql
CREATE EXTENSION vector;
CREATE TABLE product_embeddings (product_id int PRIMARY KEY, embedding vector(3));
SELECT product_id FROM product_embeddings ORDER BY embedding <=> '[1, 0.2, 0]' LIMIT 3;
```

The lesson creates the extension in its own schema, because the runner's `search_path` is
`"<lesson schema>, public"` and `CREATE EXTENSION` uses the first schema. An extension exists
once per database, so a real application installs it once (in `public` or an `extensions`
schema on everyone's `search_path`). For the same reason the script ends with
`DROP EXTENSION vector CASCADE`: a copy left in the lesson's schema would block
`CREATE EXTENSION vector` everywhere else in the database.

| Operator | Distance | Use with | Index operator class |
|---|---|---|---|
| `<->` | Euclidean (L2) | vectors where length means something | `vector_l2_ops` |
| `<=>` | cosine distance = 1 - cosine similarity | most text embeddings | `vector_cosine_ops` |
| `<#>` | negative inner product | unit-length vectors (fastest) | `vector_ip_ops` |
| `<+>` | taxicab (L1) | | `vector_l1_ops` |

- Smaller is closer for every operator. `<#>` is negated because PostgreSQL index scans only
  support ascending order; multiply by -1 to show the real inner product.
- Cosine compares direction only. The lesson shows L2 and cosine disagreeing for a short query
  vector: L2 prefers the short USB-C hub vector, cosine prefers the headphones. For unit-length
  vectors (many models return them, or use `l2_normalize`) L2, cosine and inner product all give
  the same order.
- `vector(3)` enforces the dimension; vectors from a different model cannot be mixed in by accident.
- `AVG(embedding)` gives a centroid, `+ - *` work element-wise, `vector_dims` and `vector_norm`
  describe a vector.

### Indexes

Without an index the search is exact: every row is compared with the query. That is fine up to
tens of thousands of rows. Beyond that, an ANN index trades a little recall (it may miss some
true neighbours) for a lot of speed. Each index serves one distance operator.

| | HNSW | IVFFlat |
|---|---|---|
| Structure | layered "small world" graph | k-means clusters ("lists") |
| Build parameters | `m` (links per node per layer, default 16), `ef_construction` (candidate list while building, default 64) | `lists` (start with rows / 1000, or sqrt(rows) above 1 million) |
| Query parameter | `hnsw.ef_search` (candidate list per query, default 40) | `ivfflat.probes` (lists to search; pgvector 1.0 default -1 = sqrt(lists)) |
| Build | slower, more memory, can be built on an empty table | faster, but must be built after loading representative data |
| Speed / recall | better | worse |

Raising `m`, `ef_construction`, `ef_search` or `probes` improves recall and costs speed. The
planner uses a vector index only for `ORDER BY <operator> LIMIT n` with the index's operator,
in ascending order. The lesson prints the plans with sequential scans disabled, because ten rows
are always cheaper to scan.

### Filtering

`WHERE` clauses and joins work as usual, but an ANN index first finds candidates and the filter
then removes some, which could leave fewer than `LIMIT` rows. pgvector 0.8 added iterative index
scans that keep searching until enough rows pass; pgvector 1.0 enables them by default for HNSW
(`hnsw.iterative_scan = strict_order`). Other options: a B-tree index on a selective filter column
(exact search on the few matching rows), a partial HNSW index per frequent filter value, or list
partitioning per tenant. For a distance threshold, put it outside a `MATERIALIZED` CTE that does
the `ORDER BY ... LIMIT`, as the lesson does.

### Smaller vectors

`halfvec` stores 2-byte floats (half the size, about three significant digits, indexable up to
4,000 dimensions), `binary_quantize` turns a vector into one bit per dimension for a fast first
pass, and `sparsevec` stores only non-zero elements.

## How this is used for RAG and semantic search

Retrieval-augmented generation (RAG) lets a language model answer from your documents instead of
from memory:

1. **Chunk** each document into passages of a few hundred words.
2. **Embed** every chunk with an embedding model and store `(document_id, chunk_text, embedding)`
   in a table with a `vector(n)` column, where `n` is the model's dimension.
3. **Index** the column with HNSW using the operator class the model is meant for (usually cosine).
4. At question time, **embed the question** with the same model and run
   `ORDER BY embedding <=> $1 LIMIT 5`, adding `WHERE` filters for tenant, language,
   permissions or date.
5. Put the retrieved chunks into the model's prompt and let it answer, citing them.

Keeping vectors in PostgreSQL means one transaction can update a document and its embeddings,
permissions are enforced with the same SQL, and keyword search (`tsvector`) can be combined with
vector search ("hybrid search", for example by merging the two rankings with reciprocal rank
fusion). Semantic product search, "more like this" recommendations, de-duplication and
clustering use exactly the same queries.

## Comparison with the other databases

| | PostgreSQL + pgvector | MySQL 8.4 | Oracle 23ai | SQL Server 2022 | Redis Stack 7.4 | MongoDB 8.0 |
|---|---|---|---|---|---|---|
| Vector type | `vector`, `halfvec`, `sparsevec`, `bit` | none (MySQL 9.x added `VECTOR`, without ANN indexes in Community) | `VECTOR` | none (added in SQL Server 2025 and Azure SQL) | vector field in a hash or JSON document | arrays of numbers |
| Nearest neighbours | `ORDER BY v <=> q LIMIT k` | | `ORDER BY VECTOR_DISTANCE(v, q, COSINE) FETCH APPROX FIRST k ROWS ONLY` | | `FT.SEARCH ... KNN` | `$vectorSearch` (Atlas) |
| ANN indexes | HNSW, IVFFlat | | HNSW (in-memory neighbour graph), IVF (neighbour partitions) | | HNSW, FLAT | Atlas Vector Search index |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=postgresql/pgvector DB=postgresql
make check LESSON=postgresql/pgvector
```

## When to use it

- Semantic search, RAG retrieval, recommendations and de-duplication when your data already lives
  in PostgreSQL and millions (not billions) of vectors are enough.
- When you need filters, joins, transactions and permissions around the search.
- A dedicated vector database can make sense at very large scale or very high query rates, at the
  cost of keeping two systems in sync.

## Common mistakes

- Mixing vectors from two embedding models (or two versions of one) in the same column.
- Indexing with `vector_l2_ops` and querying with `<=>`: the index is silently not used.
- Building IVFFlat on an empty or tiny table, so the clusters do not represent the data.
- `ORDER BY embedding <=> $1` without `LIMIT`: no index can help and every row is sorted.
- Forgetting the tie-breaker and the trade-off: ANN results can differ from exact results, and
  can change after the index is rebuilt.
- Zero vectors with cosine distance: the distance is undefined (NaN) and they are not indexed.
