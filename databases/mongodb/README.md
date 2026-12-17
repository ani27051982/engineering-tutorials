# MongoDB 8.0 with Python (pymongo)

Author: Animesh Kumar Dubey

Seven lessons on MongoDB, the document database, each a single runnable Python file with
a README. They use the same small shop as the SQL lessons ([`../sql/seed`](../sql/seed):
customers, products, orders), shaped the MongoDB way: the address lives inside the
customer and the line items inside the order. Integer `_id`s are the SQL primary keys, so
every number can be compared with the SQL lessons.

| Topic | What it teaches | File |
|---|---|---|
| [`crud`](crud) | insert, find with filters and projections, query operators, arrays, `$elemMatch`, paging, update operators, upsert, replace, delete, `find_one_and_update`, `bulk_write`, write concern | [`crud.py`](crud/crud.py) |
| [`schemadesign`](schemadesign) | embedding vs referencing, subset / extended reference / bucket / computed patterns, time series collections, the 16 MiB limit, `$jsonSchema` validation | [`schemadesign.py`](schemadesign/schemadesign.py) |
| [`indexes`](indexes) | single field, compound and the ESR rule, covered queries, multikey, text, TTL, unique, partial and hidden indexes, reading `explain()` | [`indexes.py`](indexes/indexes.py) |
| [`aggregation`](aggregation) | `$match`, `$group`, `$project`, `$unwind`, `$lookup`, `$facet`, `$bucket`, `$count`, `$out`, `$merge`, each with its SQL equivalent | [`aggregation.py`](aggregation/aggregation.py) |
| [`windowfunctions`](windowfunctions) | `$setWindowFields`: ranks, running totals, documents vs range windows, `$shift`, moving averages, `$densify` and `$fill` | [`windowfunctions.py`](windowfunctions/windowfunctions.py) |
| [`transactions`](transactions) | multi-document transactions, retries, read/write concerns, replica sets, read preference, sharding (with a docker-compose sketch) | [`transactions.py`](transactions/transactions.py) |
| [`changestreams`](changestreams) | `watch()`, filters, `updateLookup`, pre-images, resume tokens; cosine similarity in a pipeline and `$vectorSearch` syntax | [`changestreams.py`](changestreams/changestreams.py) |

A suggested order: crud, schemadesign, indexes, aggregation, windowfunctions,
transactions, changestreams.

## How to run

MongoDB runs as a **one-member replica set** (`rs0`) from [`../docker-compose.yml`](../docker-compose.yml),
because transactions and change streams need a replica set. From `databases/`:

```bash
make up                                            # or: docker compose up -d --wait mongodb
pip install -r requirements.txt                    # pymongo, pytest
python mongodb/crud/crud.py                        # any lesson: prints its walk-through
MONGODB_URL="mongodb://host:27017/?replicaSet=rs0" python mongodb/crud/crud.py

DBS=mongodb python -m pytest -q tests -k mongodb   # unit + integration + golden output
make golden DBS=mongodb                            # rewrite golden files after an intended change
```

Each lesson file has:

- a docstring that teaches the topic and lists its gotchas;
- small functions that each do one thing (the tests call them);
- `demo(db, out)`, which prints a deterministic walk-through (no ObjectIds, timestamps
  or timings), compared with `tests/regression/golden/mongodb-<topic>.txt`;
- `main()`, which connects with `MONGODB_URL` (default
  `mongodb://localhost:27017/?replicaSet=rs0&directConnection=true`), drops its own
  database `t_mongodb_<topic>` and runs `demo`.

## SQL to MongoDB vocabulary

| SQL | MongoDB |
|---|---|
| database | database |
| table | collection |
| row | document (BSON) |
| column | field (can hold a document or an array) |
| primary key | `_id` (always present, always unique-indexed) |
| foreign key | a reference field (`customer_id`), not enforced |
| child table (`order_items`) | an embedded array (`items`) |
| `CREATE TABLE`, `ALTER TABLE` | nothing needed; optional `$jsonSchema` validator |
| `INSERT` | `insert_one`, `insert_many` |
| `SELECT ... WHERE` | `find(filter, projection)` |
| `UPDATE ... SET` | `update_one` / `update_many` with `$set`, `$inc`, ... |
| `INSERT ... ON CONFLICT DO UPDATE` | `update_one(..., upsert=True)` |
| `DELETE` | `delete_one`, `delete_many` |
| `ORDER BY`, `LIMIT`, `OFFSET` | `sort()`, `limit()`, `skip()` |
| `GROUP BY`, aggregates | `aggregate([{"$group": ...}])` |
| `JOIN` | `$lookup` (or embedding, so no join is needed) |
| `UNION ALL` | `$unionWith` |
| window functions (`OVER`) | `$setWindowFields` |
| `CREATE TABLE AS SELECT`, `MERGE` | `$out`, `$merge` |
| view / materialised view | view (`create_collection(..., viewOn=...)`) / `$merge` into a collection |
| index | index (also multikey, text, TTL, partial, hidden, wildcard) |
| `EXPLAIN` | `explain()` |
| transaction (`BEGIN` ... `COMMIT`) | session + `start_transaction` / `with_transaction` |
| isolation level | read concern (`snapshot` inside transactions) |
| synchronous commit / replicas to wait for | write concern (`w`, `j`) |
| read replica routing | read preference |
| primary / standby | replica set primary / secondaries |
| partitioning across servers | sharding (shard key, chunks, `mongos`) |
| `LISTEN`/`NOTIFY`, logical decoding | change streams |
| pgvector | `$vectorSearch` (Atlas / mongot), or a `$reduce` pipeline for exact search |

## Versions

Written and tested against MongoDB 8.0 and pymongo 4.20. Everything used is in MongoDB 6.0
or later except where a lesson names the version.
