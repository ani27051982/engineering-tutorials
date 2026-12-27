"""Caching with Redis: TTLs, cache-aside, write-through, write-behind, stampede protection.

Author: Animesh Kumar Dubey

What it teaches
    A cache keeps a copy of slow data close to the application. The hard parts are not the
    GET and SET but the questions around them: how long a copy may live (TTL), who fills the
    cache (the application on a miss = cache-aside, or every write = write-through), what
    happens when a popular key expires and a thousand requests miss at once (a stampede), and
    what Redis throws away when memory is full (the eviction policy).

How to run
    python redis/caching/caching.py              (REDIS_URL, default redis://localhost:6379/0)

Gotchas worth remembering
    - A plain SET removes the key's TTL. Use KEEPTTL if you only want to change the value.
    - EXPIRE on a key that does not exist does nothing and returns 0.
    - On a write, delete the cached copy rather than overwrite it: two writers that both SET
      the cache can finish in the opposite order to their database writes and leave a stale
      copy forever (until the TTL). Deleting makes the next reader load the truth.
    - Cache "not found" too (a short-lived sentinel), or a flood of requests for ids that do
      not exist goes straight to the database every time (cache penetration).
    - The eviction policy is server configuration (maxmemory-policy). This lesson only reads
      it; changing it on a shared server would change it for everyone.
"""

from __future__ import annotations

import json
import math
import os
import sys
import threading
import time
import uuid

import redis

DEFAULT_URL = "redis://localhost:6379/0"
PREFIX = "t:caching:"
NOT_FOUND = "__not_found__"  # sentinel cached for missing rows


def key(*parts) -> str:
    return PREFIX + ":".join(str(p) for p in parts)


def reset(r: redis.Redis) -> int:
    keys = list(r.scan_iter(match=PREFIX + "*", count=500))
    if keys:
        r.unlink(*keys)
    return len(keys)


class SlowDatabase:
    """A stand-in for the real database: a dict plus a counter of how often it was asked.

    ``delay`` makes each load sleep, so concurrent readers really overlap in the stampede demo.
    The counter is thread safe because the stampede demo calls it from many threads.
    """

    def __init__(self, rows: dict, delay: float = 0.0):
        self.rows = dict(rows)
        self.delay = delay
        self.loads = 0
        self.writes = 0
        self._lock = threading.Lock()

    def load(self, row_id):
        with self._lock:
            self.loads += 1
        if self.delay:
            time.sleep(self.delay)
        return self.rows.get(row_id)

    def save(self, row_id, value) -> None:
        with self._lock:
            self.writes += 1
        self.rows[row_id] = value


# --- TTL basics ----------------------------------------------------------------------------

def ttl_report(r: redis.Redis, k: str) -> str:
    """Describe a TTL without printing a number that changes every second."""
    ttl = r.pttl(k)
    if ttl == -2:
        return "missing"
    if ttl == -1:
        return "no expiry"
    return "expires"


# --- cache-aside ---------------------------------------------------------------------------

def cache_aside_get(r: redis.Redis, db: SlowDatabase, row_id, ttl: int = 300, miss_ttl: int = 30):
    """Read through the cache: GET, and on a miss load from the database and SET with a TTL.

    Returns (value, "hit" | "miss"). Missing rows are cached as NOT_FOUND with a shorter TTL.
    """
    k = key("product", row_id)
    cached = r.get(k)
    if cached is not None:
        return decode(cached), "hit"
    value = db.load(row_id)
    if value is None:
        r.set(k, NOT_FOUND, ex=miss_ttl)
    else:
        r.set(k, json.dumps(value, sort_keys=True), ex=ttl)
    return value, "miss"


def update_and_invalidate(r: redis.Redis, db: SlowDatabase, row_id, value) -> None:
    """Cache-aside write: change the database first, then DELETE the cached copy."""
    db.save(row_id, value)
    r.delete(key("product", row_id))


# --- write-through and write-behind --------------------------------------------------------

def write_through(r: redis.Redis, db: SlowDatabase, row_id, value, ttl: int = 300) -> None:
    """Every write goes to the database and then the cache, so reads after it always hit."""
    db.save(row_id, value)
    r.set(key("product", row_id), json.dumps(value, sort_keys=True), ex=ttl)


def write_behind(r: redis.Redis, row_id, value) -> None:
    """Write to the cache now and queue the database write (fast, but can lose writes).

    MULTI/EXEC (transaction=True) makes the cache write and the queue entry all-or-nothing.
    """
    pipe = r.pipeline(transaction=True)
    pipe.set(key("product", row_id), json.dumps(value, sort_keys=True))
    pipe.rpush(key("writebehind"), json.dumps({"id": row_id, "value": value}, sort_keys=True))
    pipe.execute()


def flush_write_behind(r: redis.Redis, db: SlowDatabase, batch: int = 100) -> int:
    """The background flusher: drain the queue into the database, return rows written.

    Entries leave the queue only after they are saved. A pop first would lose the whole batch
    if the flusher crashed; this way the next run saves the batch again, which is harmless
    because each entry holds the full row. Run ONE flusher: two would trim each other's unsaved
    entries and could write an older row over a newer one.
    """
    written = 0
    queue = key("writebehind")
    while True:
        items = r.lrange(queue, 0, batch - 1)
        if not items:
            return written
        for item in items:
            entry = json.loads(item)
            db.save(entry["id"], entry["value"])
            written += 1
        r.ltrim(queue, len(items), -1)  # new entries arrive at the other end, so they stay


# --- stampede protection -------------------------------------------------------------------

def decode(cached: str):
    """A cached string back to the value; None for the NOT_FOUND sentinel."""
    return None if cached == NOT_FOUND else json.loads(cached)


def get_with_lock(r: redis.Redis, db: SlowDatabase, row_id, ttl: int = 300, miss_ttl: int = 30,
                  lock_ms: int = 5000, wait_step: float = 0.01, max_wait: float = 5.0):
    """Cache-aside where only ONE caller rebuilds a missing key; the others wait for it.

    The lock is a plain SET NX PX with a random token, released only by its owner (a Lua
    compare-and-delete, see redis/ratelimiting). If the rebuild takes longer than ``max_wait``
    the waiters give up and load the database themselves rather than fail.
    """
    k = key("product", row_id)
    cached = r.get(k)
    if cached is not None:
        return decode(cached)
    lock_key, token = k + ":lock", uuid.uuid4().hex
    if r.set(lock_key, token, nx=True, px=lock_ms):
        try:
            cached = r.get(k)  # look again: another caller may have finished just before we got the lock
            if cached is not None:
                return decode(cached)
            value = db.load(row_id)
            if value is None:
                r.set(k, NOT_FOUND, ex=miss_ttl)
            else:
                r.set(k, json.dumps(value, sort_keys=True), ex=ttl)
            return value
        finally:
            r.eval(RELEASE_LUA, 1, lock_key, token)
    deadline = time.monotonic() + max_wait
    while time.monotonic() < deadline:
        time.sleep(wait_step)
        cached = r.get(k)
        if cached is not None:
            return decode(cached)
    return db.load(row_id)


RELEASE_LUA = """
if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('DEL', KEYS[1])
end
return 0
"""


def should_refresh_early(ttl_left: float, compute_time: float, beta: float, rand: float) -> bool:
    """Probabilistic early expiration ("XFetch", Vattani et al., VLDB 2015).

    Each reader refreshes the value BEFORE it expires with a probability that grows as the
    expiry gets closer: refresh when ``compute_time * beta * -ln(rand) >= ttl_left``. One
    reader usually refreshes early, so the key never expires under load and nobody waits.
    ``rand`` is uniform in (0, 1]; it is a parameter so the decision is testable.
    """
    return compute_time * beta * -math.log(rand) >= ttl_left


def stampede(r: redis.Redis, db: SlowDatabase, row_id, readers: int, use_lock: bool) -> int:
    """Start ``readers`` threads at the same moment on a cold key; return database loads."""
    r.delete(key("product", row_id))
    start = threading.Barrier(readers)
    before = db.loads

    def reader():
        start.wait()
        if use_lock:
            get_with_lock(r, db, row_id)
        else:
            cache_aside_get(r, db, row_id)

    threads = [threading.Thread(target=reader) for _ in range(readers)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    return db.loads - before


def eviction_policy(r: redis.Redis) -> str:
    """CONFIG GET maxmemory-policy: read only. Never CONFIG SET on a shared server."""
    return r.config_get("maxmemory-policy")["maxmemory-policy"]


def demo(r: redis.Redis, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731

    p("== TTLs ==")
    k = key("session", "asha")
    r.set(k, "token-1", ex=60)
    p("SET EX 60:", ttl_report(r, k), "| TTL in (0, 60]:", 0 < r.ttl(k) <= 60)
    r.set(k, "token-2", keepttl=True)
    p("SET KEEPTTL keeps it:", ttl_report(r, k))
    r.set(k, "token-3")
    p("plain SET drops it:", ttl_report(r, k))
    p("PEXPIRE 1500 ms:", r.pexpire(k, 1500), "| PTTL in (0, 1500]:", 0 < r.pttl(k) <= 1500)
    p("PERSIST removes the TTL:", r.persist(k), "->", ttl_report(r, k))
    p("EXPIRE on a missing key returns:", r.expire(key("nope"), 10))
    p("EXPIRE NX only sets a TTL if there is none:", r.expire(k, 30, nx=True), r.expire(k, 99, nx=True))
    r.set(key("short"), "x", px=30)
    time.sleep(0.1)
    p("a key with PX 30 after 100 ms:", ttl_report(r, key("short")))

    p("\n== Cache-aside ==")
    db = SlowDatabase({1: {"name": "Keyboard", "price": 49}, 2: {"name": "Mouse", "price": 19}})
    for row_id in (1, 1, 2, 1, 99, 99):
        value, how = cache_aside_get(r, db, row_id)
        p(f"get {row_id}: {how:4} -> {value}")
    p("database loads for 6 reads:", db.loads, "(1 and 2 once each, 99 once: NOT_FOUND is cached too)")
    update_and_invalidate(r, db, 1, {"name": "Keyboard", "price": 45})
    p("after update + DEL, next read:", cache_aside_get(r, db, 1))

    p("\n== Write-through and write-behind ==")
    db = SlowDatabase({})
    write_through(r, db, 3, {"name": "Monitor", "price": 199})
    p("write-through: db writes", db.writes, "| cache hit right away:", cache_aside_get(r, db, 3)[1])
    db = SlowDatabase({})
    for price in (10, 11, 12):
        write_behind(r, 4, {"name": "Cable", "price": price})
    p("write-behind, 3 writes: db writes before flush", db.writes, "| queued:", r.llen(key("writebehind")))
    p("flushed:", flush_write_behind(r, db), "| db now has", db.rows[4], "| db writes", db.writes)
    p("(until the flush those writes exist only in Redis: losing Redis without AOF loses them)")

    p("\n== Stampede on a cold key, 20 readers at once ==")
    db = SlowDatabase({7: {"name": "Laptop", "price": 999}}, delay=0.2)
    p("without a lock, database loads:", stampede(r, db, 7, 20, use_lock=False))
    p("with SET NX lock, database loads:", stampede(r, db, 7, 20, use_lock=True))
    p("lock key cleaned up:", r.exists(key("product", 7, "lock")) == 0)
    p("early refresh, 50 s left of a 1 s rebuild, rand 0.5:", should_refresh_early(50, 1, 1.0, 0.5))
    p("early refresh, 0.5 s left of a 1 s rebuild, rand 0.5:", should_refresh_early(0.5, 1, 1.0, 0.5))


def main() -> None:
    r = redis.Redis.from_url(os.environ.get("REDIS_URL", DEFAULT_URL), decode_responses=True)
    reset(r)
    demo(r, sys.stdout)
    print("\n== Server settings (vary by server, not part of the golden output) ==")
    print("maxmemory-policy:", eviction_policy(r))
    print("maxmemory:", r.config_get("maxmemory")["maxmemory"], "(0 = no limit)")


if __name__ == "__main__":
    main()
