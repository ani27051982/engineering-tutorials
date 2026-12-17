# Connecting to MongoDB from Python (pymongo)

Author: Animesh Kumar Dubey

A `MongoClient` is not one connection: it is a thread-safe object that monitors the
servers of a deployment and keeps a pool of connections to each. An application creates
one client at start-up and shares it. This lesson connects to the one-member replica set
from `databases/docker-compose.yml`, shows why a filter built from untrusted input is the
MongoDB form of injection, maps documents to dataclasses (with `Decimal128` for money), runs
a multi-document transaction, handles duplicate-key errors and sizes the pool. Everything
lives in the database `t_connect_python`.

| File | What it shows |
|---|---|
| [`mongodb.py`](mongodb.py) | `MONGODB_URL`, `serverSelectionTimeoutMS`, a unique index, operator injection (`{"$ne": None}`) and the fix (type check plus `$eq`), `re.escape` for regex input, `Decimal128`, `with_transaction`, `DuplicateKeyError` and `BulkWriteError` (code 11000), `maxPoolSize` with 20 threads |

## How it works

1. **Connect.** The URL holds hosts, replica set name and options; the client connects lazily,
   so `client.admin.command("ping")` is how you find out at start-up that the server is reachable.
2. **Filters from input.** A JSON body such as `{"title": {"$ne": null}}` decoded into a dict
   and dropped into `find({"title": value})` turns the value into an operator that matches
   every document. Check the type and wrap it: `{"title": {"$eq": value}}`. Text inside a
   `$regex` must go through `re.escape`.
3. **Documents to objects.** `to_document` / `from_document` convert between the dataclass and
   BSON; `Decimal` is stored as `Decimal128`, because a BSON double would turn 39.99 into a
   binary fraction.
4. **Transactions** need a replica set. `session.with_transaction(callback)` commits, or
   aborts and re-raises, and retries on transient errors; every operation inside must pass
   `session=`.
5. **Errors.** A unique index violation raises `DuplicateKeyError` (code 11000); in
   `insert_many(ordered=False)` every duplicate is reported in `BulkWriteError.details["writeErrors"]`.
6. **Pool.** `MongoClient(maxPoolSize=2)`: 20 threads share two connections per server and
   wait (`waitQueueTimeoutMS`) for one to come free.

## Comparison with the SQL lessons

| Topic | SQL drivers | pymongo |
|---|---|---|
| injection | values pasted into SQL text | dicts or operators pasted into a filter |
| unique violation | constraint, driver error code | unique index, code 11000 |
| transaction | always available | needs a replica set or sharded cluster |
| money | `NUMERIC` to `Decimal` | `Decimal128` to `Decimal` (by hand) |
| pool | separate library or SQLAlchemy | built into `MongoClient` |

## Run it

```bash
pip install -r requirements.txt                 # from databases/
python connect/python/mongodb/mongodb.py
make -C connect/python test DBS=mongodb
```

## When to use it

- One `MongoClient` per process, created at start-up and closed at shutdown.
- Transactions only where several documents must change together; a single-document update is already atomic.

## Common mistakes

- Creating a client per request: every one starts its own monitoring threads and pool.
- Passing request JSON straight into a filter.
- Forgetting `session=` on one operation inside a transaction: it runs outside it.
- Storing money as a double.
