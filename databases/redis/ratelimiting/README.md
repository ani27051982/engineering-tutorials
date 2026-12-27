# Rate limiting and distributed locks with Redis

Author: Animesh Kumar Dubey

A rate limiter answers "may this client make another request now?" for many application
servers at once, so the counter has to live somewhere they all share and change atomically:
Redis. This lesson builds the three classic limiters (fixed window, sliding window log, token
bucket) and then the other everyday coordination primitive, a lock with a lease, including the
two bugs that make naive locks unsafe and the debate around the multi-node Redlock algorithm.
The limiters take the current time as an argument so the demo runs on a fake clock and prints
the same result every time.

| Script | [`ratelimiting.py`](ratelimiting.py) (Python, redis-py, Lua) |
|---|---|
| Keys used | `t:ratelimiting:*` only |
| Tests | `tests/unit/test_redis_ratelimiting.py` (window keys, Lua sources use only `KEYS`), `tests/integration/test_redis_ratelimiting_integration.py`, golden output `tests/regression/golden/redis-ratelimiting.txt` |

## How it works

**Fixed window.** One counter per client and window: key `...:fw:<client>:<now // window>`.
`INCR` it and allow the request while the count is at most the limit. The counter needs a TTL
so old windows disappear. `INCR` and `EXPIRE ... NX` go in one `MULTI/EXEC`; as two separate
calls, a client that dies between them leaves a counter that never expires. The weakness is
the boundary: with 3 per 10 s, a client can send 3 at t=7..9 and 3 more at t=10..12, six
requests in six seconds, which the demo shows.

**Sliding window log.** A sorted set per client whose members are request ids and scores are
timestamps. Each check removes entries older than the window (`ZREMRANGEBYSCORE`), counts the
rest (`ZCARD`) and adds the new request (`ZADD`) only if there is room. Exact, but memory grows
with the limit, and the count-then-add must be atomic, so it runs as one Lua script. Request
ids must be unique: two requests in the same millisecond with the same member would count once.

**Token bucket.** A hash `{tokens, ts}` per client. On each request the script adds
`elapsed * rate` tokens (capped at the capacity), then takes `cost` tokens if there are enough.
It allows bursts up to the capacity and a steady average of `rate` per second. The script
returns the remaining tokens with `tostring`: a Lua number in a reply is converted to an
integer, so 1.5 tokens would arrive as 1.

| Limiter | Memory per client | Accuracy | Bursts |
|---|---|---|---|
| Fixed window | 1 counter | up to 2x the limit at a boundary | yes, at boundaries |
| Sliding window log | 1 entry per request in the window | exact | no |
| Token bucket | 2 numbers | exact average | up to the capacity, by design |

**Locks.** `SET lock:<name> <token> NX PX <ttl>` acquires a lock only if nobody holds it, with
a lease that ends by itself if the holder dies. The token is a random value that proves
ownership. Release and extend are Lua scripts that compare the token first:

```lua
if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
return 0
```

**Lock expiry gotcha.** In the demo, A holds a 50 ms lease and pauses for 150 ms (think GC
pause, swapping, a slow network). The lease expires, B acquires the lock, and A wakes up still
believing it holds it. The safe release refuses to delete B's lock; a naive `DEL` deletes it,
leaving B unprotected. Even with a safe release, A may already be writing to the shared
resource. The fix is a **fencing token**: a number that only grows (`INCR`), handed out with
each acquisition and sent with every write; the resource rejects a write whose token is older
than one it has already seen. `acquire_fenced` does the `SET NX PX` and the `INCR` in one Lua
script. As two calls they leave a gap: A can pause between them, and when it wakes up it gets a
higher number than B, so the resource accepts the wrong one. The script uses two keys, so on a
cluster both names need the same hash tag (call it with the name `{job}`). The number grows only
as long as Redis keeps its data: a crash that loses the last writes hands the same number out again.

## Redlock, and why it is debated

A lock on one Redis server fails if that server fails (and with asynchronous replication a
replica promoted after a crash may not know the lock existed). Redlock, described in the Redis
documentation, uses N independent masters, usually 5:

1. Read the current time.
2. Try `SET NX PX` with the same random token on all N servers, each with a short timeout.
3. The lock is held if a majority (3 of 5) said yes and the time spent is less than the TTL.
   Its validity is the TTL minus the time spent minus an allowance for clock drift.
4. Otherwise, or when done, release on all N servers with the compare-and-delete script.

Martin Kleppmann's critique ("How to do distributed locking", 2016) argues that Redlock is
unsafe for correctness because it relies on timing assumptions: bounded network delays,
bounded process pauses and clocks that do not jump. A pause longer than the validity breaks
mutual exclusion exactly like the single-server gotcha above, and Redlock produces no fencing
token to protect the resource. Salvatore Sanfilippo (antirez) replied ("Is Redlock safe?")
that the algorithm's assumptions are reasonable for practical systems and that the time
checks after acquiring reduce the risk. The usual conclusion: use a single Redis lock (or
Redlock) for **efficiency** locks, where a rare double execution only costs some work; for
**correctness** locks, use a consensus system (ZooKeeper, etcd) or the database itself, with
fencing tokens. This lesson does not run Redlock (there is one server here); the redis-py
`Lock` class and libraries such as `pottery` implement the single-node and multi-node forms.

## Syntax side by side

| | Redis | PostgreSQL | MySQL | SQL Server | Oracle |
|---|---|---|---|---|---|
| Named lock | `SET k token NX PX ttl` | `pg_try_advisory_lock(key)` | `GET_LOCK(name, timeout)` | `sp_getapplock` | `DBMS_LOCK.REQUEST` |
| Released when the holder dies | at TTL expiry | when the session ends | when the session ends | session or transaction end | session end (or transaction, by option) |
| Rate limiting | INCR / sorted set / Lua | possible with a counters table, but every request becomes a write | same | same | same |

## Run it

```bash
python3 redis/ratelimiting/ratelimiting.py
DBS=redis python3 -m pytest -q tests -k redis_ratelimiting
```

In production pass `time.time()` (or call `redis.call('TIME')` inside the script so that all
application servers use one clock).

## When to use which

- Fixed window: simple quotas ("1000 calls per hour") where the boundary burst is acceptable.
- Sliding log: small limits that must be exact (login attempts, SMS sends).
- Token bucket: API limits that should allow short bursts but cap the average.
- Redis lock: avoid duplicate work (one cron instance, one cache rebuild). Not for protecting
  money or data integrity without fencing.

## Common mistakes

- `INCR` and `EXPIRE` as two separate calls.
- Reading a count and then writing in a second round trip without a script or `WATCH`.
- Releasing a lock with `DEL` instead of compare-and-delete.
- A lock without a TTL: one crashed holder blocks everyone forever.
- Asking for the fencing token in a second call after the lock.
- A lease shorter than the work it protects, with no renewal (`extend_lock`) and no fencing.
- Returning fractional numbers from Lua as numbers instead of strings.
