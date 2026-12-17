# Connecting to Redis from Python (redis-py)

Author: Animesh Kumar Dubey

redis-py sends each command as a list of arguments in the RESP protocol, each argument
prefixed with its length, so there is nothing to escape: any bytes are a value. The
mistakes that look like injection in Redis are elsewhere: Lua built from text, keys built
from unchecked input, and `KEYS *` in production. This lesson covers connection settings,
an atomic Lua script that takes input only through `KEYS` and `ARGV`, hashes into
dataclasses, `MULTI`/`EXEC` (which has no rollback) and `WATCH`, error handling and the two
pool classes. Every key starts with `t_connect_python:`, and the lesson deletes only those
(with `SCAN`, never `FLUSHDB`).

| File | What it shows |
|---|---|
| [`redis.py`](redis.py) | `REDIS_URL`, `decode_responses`, a registered Lua script (`EVALSHA`), binary-safe values, a pipeline, `MULTI`/`EXEC` without rollback, `WATCH` and `WatchError`, `ResponseError` (WRONGTYPE), `ConnectionPool` versus `BlockingConnectionPool` |

## How it works

1. **Connect.** `redis.Redis.from_url(url, decode_responses=True)`; the client is lazy, so
   `ping()` checks the server. Every `Redis` object owns a `ConnectionPool` and is safe to share.
2. **Arguments, not text.** `register_script` sends the Lua once and then calls it by SHA;
   the isbn, title and price arrive as `ARGV`, so a title with a quote cannot change the
   script. The lesson builds the same script with an f-string and the quote in
   "Hacker's Delight" breaks it.
3. **Hashes into objects.** `HGETALL` returns strings only; `from_hash` converts year and
   price back. A missing key is an empty dict, not an error. A pipeline fetches several
   hashes in one round trip.
4. **Transactions.** `MULTI`/`EXEC` runs the queued commands back to back, but a command that
   fails at run time does not undo the others. `WATCH` gives optimistic locking: `EXEC`
   fails with `WatchError` if the key changed, and the caller retries.
5. **Errors.** Redis has no constraints; the script returns 0 for a duplicate and the code
   raises its own `DuplicateBook`. `ResponseError` carries the server's message (`WRONGTYPE ...`).
6. **Pools.** `ConnectionPool(max_connections=2)` raises `MaxConnectionsError` at once
   when all are in use; `BlockingConnectionPool(timeout=0.2)` waits, then raises
   `ConnectionError("No connection available.")`.

Note: the file is called `redis.py`, the same name as the package; the lesson removes its
own folder from `sys.path` before `import redis` so the package, not the file, is imported.

## Comparison with the other clients

| Topic | Python (redis-py) | Node.js (node-redis) | Java (Jedis) |
|---|---|---|---|
| shared object | `Redis` with its pool | one client, one connection, pipelined | `JedisPool`, borrow and close |
| script | `register_script` (EVALSHA) | `eval` with `keys` and `arguments` | `eval` with key and argument lists |
| WATCH failure | `WatchError` | `WatchError` | `exec()` returns `null` |

## Run it

```bash
pip install -r requirements.txt                 # from databases/
python connect/python/redis/redis.py
make -C connect/python test DBS=redis
```

## When to use it

- `BlockingConnectionPool` in web apps: a short wait beats failing the request at the first busy moment.
- Lua or `WATCH` when a read and a write must be atomic; `MULTI` alone when they need not.

## Common mistakes

- Thinking `MULTI`/`EXEC` rolls back on error.
- Building Lua or key names from untrusted text.
- `KEYS pattern` on a large database (blocks the server); use `SCAN`.
- Forgetting `decode_responses=True` and then comparing bytes with strings.
- `FLUSHDB` in tests on a shared server.
