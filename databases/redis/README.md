# Redis lessons (Python, redis-py)

Author: Animesh Kumar Dubey

Redis is an in-memory data structure server: every key holds a typed value (string, hash,
list, set, sorted set, stream, ...) and every type has atomic server-side commands. These
lessons teach Redis 7.4 (Redis Stack, with the Search and JSON modules) from the data types up
to the jobs Redis is usually hired for: caching, leaderboards, messaging, rate limiting and
locks, transactions, persistence and scaling, and vector search. Each lesson is one runnable
Python file whose functions are small enough to read in one go and are exercised by the tests.

| Topic | What it teaches | File |
|---|---|---|
| [`datatypes`](datatypes) | strings (SET NX/XX/EX/GET, INCR, binary safety), hashes and 7.4 field expiry, lists as queues, sets, sorted sets, streams, bitmaps, HyperLogLog, TYPE / TTL / SCAN vs KEYS | [`datatypes.py`](datatypes/datatypes.py) |
| [`caching`](caching) | EXPIRE / PEXPIRE / PERSIST / KEEPTTL, cache-aside with a counting fake database, negative caching, write-through vs write-behind, stampede protection with a lock and with early refresh, eviction policies | [`caching.py`](caching/caching.py) |
| [`leaderboards`](leaderboards) | ZINCRBY, top N with ZRANGE ... REV, 1-based ranks, players around me, tie ordering and tie-breaking scores, competition rank, daily and weekly boards with ZUNIONSTORE | [`leaderboards.py`](leaderboards/leaderboards.py) |
| [`messaging`](messaging) | pub/sub with polling and a callback thread, pattern subscriptions, why pub/sub loses messages, streams with consumer groups: XREADGROUP, XACK, XPENDING, XCLAIM / XAUTOCLAIM after a crash | [`messaging.py`](messaging/messaging.py) |
| [`ratelimiting`](ratelimiting) | fixed window, sliding window log, token bucket in Lua, distributed lock with SET NX PX and compare-and-delete, lock expiry and fencing tokens, Redlock and its critique | [`ratelimiting.py`](ratelimiting/ratelimiting.py) |
| [`transactions`](transactions) | MULTI / EXEC, WATCH with a conflicting write and a retry loop, no rollback (runtime error vs EXECABORT), Lua with EVAL / EVALSHA / SCRIPT LOAD, Redis Functions | [`transactions.py`](transactions/transactions.py) |
| [`persistence`](persistence) | RDB vs AOF vs both, BGSAVE and LASTSAVE, replication role and WAIT, Sentinel and Cluster (docker-compose sketches), CRC16 hash slots and hash tags | [`persistence.py`](persistence/persistence.py) |
| [`vectorsearch`](vectorsearch) | FT.CREATE with a VECTOR field (HNSW and FLAT, COSINE), FLOAT32 bytes, KNN with PARAMS and DIALECT 2, hybrid TAG / NUMERIC filters, VECTOR_RANGE | [`vectorsearch.py`](vectorsearch/vectorsearch.py) |

## How to run

Start Redis Stack (from `databases/`) and install the Python packages once:

```bash
docker compose up -d redis              # redis/redis-stack-server:7.4.0-v1 on localhost:6379
python3 -m pip install -r requirements.txt
```

Run a lesson (each file has its own `main()`): it deletes only its own keys, then prints the
walkthrough. `REDIS_URL` picks another server (default `redis://localhost:6379/0`).

```bash
python3 redis/datatypes/datatypes.py
REDIS_URL=redis://otherhost:6379/0 python3 redis/caching/caching.py
```

Run the tests (unit tests need no server; integration and regression tests are skipped unless
`redis` is in `DBS`):

```bash
DBS=redis python3 -m pytest -q tests -k redis          # everything for Redis
python3 -m pytest -q tests/unit -k redis               # no server needed
make golden                                            # rewrite golden outputs after an intended change, then review the diff
```

Conventions every lesson follows, because the server may be shared:

- keys start with `t:<topic>:` and the reset deletes only those, with `SCAN` (never `KEYS` or
  `FLUSHALL`); search indexes are named `t_<topic>_...`, Lua function libraries `t_<topic>`;
- server configuration is only read (`CONFIG GET`), never changed; nothing runs `REPLICAOF`;
- the demo output contains no timestamps, generated ids, timings or random values, so it can be
  compared with a golden file (`tests/regression/golden/redis-<topic>.txt`). Values that depend
  on the server (eviction policy, persistence settings) are printed by `main()` after the demo.

## Which data type for which job

| Job | Data type | Key commands | Lesson |
|---|---|---|---|
| Counter, rate-limit window | string | `INCR`, `INCRBY`, `EXPIRE NX` | [`datatypes`](datatypes), [`ratelimiting`](ratelimiting) |
| Cached value or serialized object | string | `SET ... EX`, `GET`, `KEEPTTL` | [`caching`](caching) |
| Lock or "first one wins" flag | string | `SET k token NX PX ttl` + Lua release | [`ratelimiting`](ratelimiting) |
| Object with independently updated fields | hash | `HSET`, `HINCRBY`, `HGETALL`, `HEXPIRE` | [`datatypes`](datatypes) |
| Simple FIFO job queue | list | `LPUSH`, `RPOP` / `LMOVE`, `BLMOVE` | [`datatypes`](datatypes) |
| Durable work queue, event log, fan-out | stream | `XADD`, `XREADGROUP`, `XACK`, `XAUTOCLAIM` | [`messaging`](messaging) |
| Broadcast "something changed" | pub/sub (not a type, nothing stored) | `PUBLISH`, `SUBSCRIBE`, `PSUBSCRIBE` | [`messaging`](messaging) |
| Unique members, tags, set algebra | set | `SADD`, `SISMEMBER`, `SINTER`, `SUNION`, `SDIFF` | [`datatypes`](datatypes) |
| Ranking, top N, sliding time window | sorted set | `ZADD`, `ZINCRBY`, `ZRANGE ... REV`, `ZREVRANK`, `ZREMRANGEBYSCORE` | [`leaderboards`](leaderboards), [`ratelimiting`](ratelimiting) |
| Yes/no per numeric id (daily active users) | bitmap (string) | `SETBIT`, `GETBIT`, `BITCOUNT` | [`datatypes`](datatypes) |
| Approximate count of unique items | HyperLogLog (string) | `PFADD`, `PFCOUNT`, `PFMERGE` | [`datatypes`](datatypes) |
| Token bucket, multi-step atomic logic | hash + Lua / Functions | `EVAL`, `EVALSHA`, `FCALL` | [`ratelimiting`](ratelimiting), [`transactions`](transactions) |
| Similarity search over embeddings | hash + Search index | `FT.CREATE ... VECTOR`, `FT.SEARCH ... KNN` | [`vectorsearch`](vectorsearch) |

Rule of thumb: if you find yourself reading a value, changing it in the application and writing
it back, look for the data type whose command does that change on the server.
