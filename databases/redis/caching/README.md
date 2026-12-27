# Caching with Redis: TTLs, cache-aside, write-through, write-behind, stampedes, eviction

Author: Animesh Kumar Dubey

A cache keeps a copy of slow data in memory so most reads never reach the database. Redis is
the usual choice because a key can carry its own expiry and the server can evict keys when
memory runs out. The difficult parts are the policies around GET and SET: how long a copy may
live, who fills the cache, how writes keep it honest, what happens when a hot key expires
under load, and what Redis throws away when it is full. This lesson shows each with a fake
"slow database" that counts how often it was asked, so the effect of every pattern is a
number you can see.

| Script | [`caching.py`](caching.py) (Python, redis-py) |
|---|---|
| Keys used | `t:caching:*` only |
| Tests | `tests/unit/test_redis_caching.py` (cache logic against an in-memory fake), `tests/integration/test_redis_caching_integration.py`, golden output `tests/regression/golden/redis-caching.txt` |

## How it works

**TTLs.** `SET k v EX 60` (or `PX` in milliseconds) stores and expires in one command.
`EXPIRE` / `PEXPIRE` add a TTL later, `PERSIST` removes it, `TTL` / `PTTL` read it (`-1` no
expiry, `-2` no key). `EXPIRE ... NX` sets a TTL only if there is none (Redis 7). A plain
`SET` removes the TTL; `SET ... KEEPTTL` keeps it. Redis expires keys lazily on access and
with a background sampler, so an expired key is never returned even if its memory is freed a
little later.

**Cache-aside (lazy loading).** The application reads the cache; on a miss it loads from the
database and stores the result with a TTL. In the demo six reads cost three database loads.
Missing rows are cached too, as a `__not_found__` sentinel with a shorter TTL, otherwise
requests for ids that do not exist hit the database every time (cache penetration).

**Writes.** With cache-aside, update the database and then **delete** the cached key. Do not
write the new value into the cache: two concurrent writers can update the database in one
order and the cache in the other, leaving a stale value until the TTL.

| Pattern | Write path | Read after write | Risk |
|---|---|---|---|
| Cache-aside + delete | DB, then `DEL` | one miss, then fresh | a short window where a slow reader can re-cache old data (keep TTLs) |
| Write-through | DB, then `SET` cache | always a hit | every write pays for the cache, caches data nobody reads; two writers of one row at once can leave the older value in the cache until the TTL |
| Write-behind | `SET` cache + queue, DB later in a batch | always a hit | writes live only in Redis until flushed: losing Redis without AOF loses them |

The demo's write-behind puts the cache write and the queue entry in one `MULTI/EXEC` and a
flusher reads a batch with `LRANGE`, saves it and only then removes it with `LTRIM`. With `LPOP
key count` a flusher that crashes after the pop loses the whole batch. Saving first means a
batch can be saved twice after a crash, which is harmless here because each entry holds the full
row. It also needs a single flusher: two at once (a rolling deploy is enough) trim each other's
unsaved entries and can write an older row over a newer one. An entry the database always refuses
stops the queue, so after a few tries move it to a list of its own. Three writes to the same row
become three database writes here; a real flusher would also coalesce them.

**Stampede (dog-piling).** When a hot key expires, every concurrent request misses and all of
them run the expensive query. The demo starts 20 threads on a cold key: without protection
the database is asked 20 times. With a lock (`SET key:lock token NX PX 5000`) one thread
rebuilds while the others poll for the value, and the database is asked once. The winner looks in
the cache once more before it loads: it may have missed just before the previous rebuild ended.
The lock is released with a compare-and-delete Lua script so a slow rebuild cannot delete someone else's
lock (see [`../ratelimiting`](../ratelimiting)).

The alternative that avoids waiting is **probabilistic early refresh** ("XFetch", Vattani,
Chierichetti and Lowenstein, VLDB 2015): each reader refreshes before expiry with a probability
that rises as the expiry nears, `compute_time * beta * -ln(rand) >= ttl_left`. One reader
usually refreshes early and the key never actually expires under load.

**Eviction.** When `maxmemory` is reached Redis applies `maxmemory-policy`. The lesson only
reads it (`CONFIG GET maxmemory-policy`, printed by `main()` after the demo); it never sets it
on the shared server.

| Policy | Evicts | Use it when |
|---|---|---|
| `noeviction` (default) | nothing: writes fail with an OOM error | Redis is a primary store, losing keys is worse than failing writes |
| `allkeys-lru` | least recently used, any key | a pure cache: the usual choice |
| `allkeys-lfu` | least frequently used, any key | a cache with a stable set of popular keys |
| `allkeys-random` | random keys | access is uniform |
| `volatile-lru` / `volatile-lfu` / `volatile-random` | the same, but only keys with a TTL | one instance holds cache keys (with TTL) and keys that must stay (without) |
| `volatile-ttl` | keys with the shortest remaining TTL | TTLs reflect how valuable a key is |

LRU and LFU are approximations: Redis samples `maxmemory-samples` keys (default 5) and evicts
the best candidate among them. With a `volatile-*` policy and no keys that have a TTL, Redis
behaves like `noeviction`.

## Syntax side by side

| | Redis | Memcached | PostgreSQL / MySQL as a cache |
|---|---|---|---|
| TTL per entry | `EX`, `PX`, `EXPIRE`, field TTL with `HEXPIRE` (7.4) | per item | a column plus a cleanup job |
| Set if absent (locks) | `SET NX PX` | `add` | `INSERT ... ON CONFLICT DO NOTHING` |
| Eviction | configurable policy | LRU (slab classes) | none: the table grows |
| Data types | strings, hashes, sets, ... | strings only | rows |

In this repo, MongoDB TTL indexes (`expireAfterSeconds`) are the closest database-side
equivalent of a TTL, but expiry runs once a minute rather than exactly.

## Run it

```bash
python3 redis/caching/caching.py
DBS=redis python3 -m pytest -q tests -k redis_caching
```

## Trade-offs

- A short TTL means fresher data and more database load; a long TTL the reverse. Add a little
  random jitter to TTLs so keys written together do not expire together.
- Caching is only safe for data where a slightly stale answer is acceptable. For money or
  stock counts, read the source of truth.
- A lock against stampedes adds latency for the waiters; early refresh adds some extra loads
  but nobody waits. Very hot keys can combine both.

## Common mistakes

- Updating the cache with `SET` on writes instead of deleting it (stale data races).
- Not caching misses, so missing ids bypass the cache entirely.
- Keys without a TTL in a cache: the dataset grows until `noeviction` starts failing writes.
- A stampede lock without a TTL, or released with a plain `DEL`: a crashed or slow rebuilder
  blocks everyone, or deletes the next owner's lock.
- Popping write-behind entries before they are in the database: a crash in between loses them.
- Treating write-behind as durable: until the flush, the data exists only in Redis.
