"""Redis data types: strings, hashes, lists, sets, sorted sets, streams, bitmaps, HyperLogLog.

Author: Animesh Kumar Dubey

What it teaches
    Redis is not a "key-value store" in the sense of one opaque blob per key. Every key holds
    one typed value, and each type has its own commands that run on the server in O(1) or
    O(log n). Picking the right type is most of the design work in Redis:

    - string: bytes up to 512 MB. Counters (INCR), flags, serialized objects, locks (SET NX).
    - hash: a small map of field -> string. One object with fields you update one at a time.
    - list: a linked list of strings. Queues (LPUSH + RPOP), recent-items lists (LTRIM).
    - set: unordered unique strings. Tags, "who liked this", set algebra (SINTER, SUNION).
    - sorted set: unique strings ordered by a float score. Leaderboards, time indexes.
    - stream: an append-only log with ids, ranges and consumer groups. Event logs.
    - bitmap / HyperLogLog: compact tricks on top of strings for flags and unique counts.

How to run
    python redis/datatypes/datatypes.py          (REDIS_URL, default redis://localhost:6379/0)

Gotchas worth remembering
    - A command for the wrong type fails with WRONGTYPE; it never converts the value.
    - Commands that create a key (LPUSH, SADD, HSET ...) create it on demand, and Redis deletes
      a list, set, hash or sorted set automatically when its last element is removed.
    - KEYS pattern walks the whole keyspace in one blocking call. On a server with millions of
      keys it freezes every other client. Use SCAN, which walks in small steps (and can return
      the same key twice, so collect into a set).
    - Every key in this lesson starts with ``t:datatypes:`` because the server is shared; the
      reset only deletes keys with that prefix, never FLUSHALL.
"""

from __future__ import annotations

import os
import sys

import redis

DEFAULT_URL = "redis://localhost:6379/0"
PREFIX = "t:datatypes:"


def key(*parts) -> str:
    """Build a namespaced key: ``key("user", 1)`` -> ``t:datatypes:user:1``."""
    return PREFIX + ":".join(str(p) for p in parts)


def reset(r: redis.Redis) -> int:
    """Delete only this lesson's keys (SCAN + UNLINK), return how many were removed."""
    keys = list(r.scan_iter(match=PREFIX + "*", count=500))
    if keys:
        r.unlink(*keys)  # UNLINK frees memory in a background thread, DEL does it inline
    return len(keys)


def raw_client(r: redis.Redis) -> redis.Redis:
    """A second client on the same server that returns bytes instead of decoded text."""
    pool = r.connection_pool
    kwargs = {**pool.connection_kwargs, "decode_responses": False}
    return redis.Redis(connection_pool=redis.ConnectionPool(connection_class=pool.connection_class, **kwargs))


# --- strings -------------------------------------------------------------------------------

def set_if_absent(r: redis.Redis, k: str, value: str, ttl_seconds: int | None = None) -> bool:
    """SET k v NX [EX ttl]: True only for the first writer. The building block of locks."""
    return bool(r.set(k, value, nx=True, ex=ttl_seconds))


def set_if_present(r: redis.Redis, k: str, value: str) -> bool:
    """SET k v XX: update only an existing key (never resurrect a deleted one)."""
    return bool(r.set(k, value, xx=True))


def swap_value(r: redis.Redis, k: str, value: str) -> str | None:
    """SET k v GET: write and return the old value in one round trip (replaces GETSET)."""
    return r.set(k, value, get=True)


def increment(r: redis.Redis, k: str, by: int = 1) -> int:
    """INCRBY is atomic on the server, so two clients can never lose an increment."""
    return r.incrby(k, by)


def roundtrip_bytes(raw: redis.Redis, k: str, data: bytes) -> bytes:
    """Strings are binary safe: zero bytes, invalid UTF-8 and images survive unchanged."""
    raw.set(k, data)
    return raw.get(k)


# --- hashes --------------------------------------------------------------------------------

def save_user(r: redis.Redis, k: str, fields: dict) -> int:
    """HSET with many fields at once; returns how many fields were NEW (not updated)."""
    return r.hset(k, mapping=fields)


def add_points(r: redis.Redis, k: str, field: str, points: int) -> int:
    """HINCRBY changes one field atomically without reading the whole object."""
    return r.hincrby(k, field, points)


def load_user(r: redis.Redis, k: str) -> dict:
    """HGETALL returns every field as a string; types are the client's job."""
    return r.hgetall(k)


def expire_field_now(r: redis.Redis, k: str, field: str) -> int:
    """Redis 7.4 HEXPIREAT with a time in the past deletes the field at once (reply 2).

    Field-level TTL (HEXPIRE, HPEXPIRE, HTTL, HPERSIST) is new in 7.4: before it, only a whole
    key could expire, so per-field expiry meant one key per field.
    """
    return r.hexpireat(k, 1, field)[0]


# --- lists ---------------------------------------------------------------------------------

def enqueue(r: redis.Redis, k: str, *jobs: str) -> int:
    """LPUSH adds at the head; with RPOP at the tail the list is a FIFO queue."""
    return r.lpush(k, *jobs)


def dequeue(r: redis.Redis, k: str) -> str | None:
    """RPOP takes the oldest job. If the worker dies after this, the job is lost."""
    return r.rpop(k)


def claim_job(r: redis.Redis, queue: str, processing: str) -> str | None:
    """LMOVE queue processing RIGHT LEFT: the job moves atomically to a processing list.

    A crashed worker leaves the job in ``processing`` where a janitor can find it. BLMOVE is
    the blocking form that waits for a job instead of polling.
    """
    return r.lmove(queue, processing, "RIGHT", "LEFT")


# --- sets ----------------------------------------------------------------------------------

def set_algebra(r: redis.Redis, a: str, b: str) -> dict:
    """SINTER, SUNION, SDIFF run on the server. Sets are unordered, so sort for display."""
    return {
        "inter": sorted(r.sinter(a, b)),
        "union": sorted(r.sunion(a, b)),
        "diff": sorted(r.sdiff(a, b)),
    }


# --- sorted sets ---------------------------------------------------------------------------

def scores_between(r: redis.Redis, k: str, low: float, high: float) -> list:
    """ZRANGE k low high BYSCORE WITHSCORES (inclusive bounds; prefix with '(' to exclude)."""
    return r.zrange(k, low, high, byscore=True, withscores=True)


# --- streams -------------------------------------------------------------------------------

def append_event(r: redis.Redis, k: str, fields: dict, event_id: str = "*") -> str:
    """XADD with ``*`` lets the server make an id ``<ms>-<seq>``; explicit ids must grow."""
    return r.xadd(k, fields, id=event_id)


def trim_stream(r: redis.Redis, k: str, max_len: int) -> int:
    """XTRIM MAXLEN n keeps the newest n entries (``approximate=True`` is cheaper: ``~``)."""
    return r.xtrim(k, maxlen=max_len, approximate=False)


# --- keyspace ------------------------------------------------------------------------------

def scan_keys(r: redis.Redis, pattern: str) -> list[str]:
    """SCAN in steps; a key may come back twice during rehashing, hence the set."""
    return sorted(set(r.scan_iter(match=pattern, count=100)))


def demo(r: redis.Redis, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731

    p("== Strings ==")
    k = key("config", "mode")
    p("SET NX on a new key:", set_if_absent(r, k, "blue", ttl_seconds=60))
    p("SET NX again (key exists):", set_if_absent(r, k, "green"))
    p("SET XX on a missing key:", set_if_present(r, key("missing"), "x"))
    p("SET ... GET returns the old value:", swap_value(r, k, "red"), "-> now", r.get(k))
    p("SET without KEEPTTL dropped the TTL, TTL is now:", r.ttl(k))
    views = key("page", "home", "views")
    for _ in range(3):
        increment(r, views)
    p("INCR three times:", r.get(views), "(stored as a string, counted as a 64-bit integer)")
    r.set(key("name"), "asha")
    try:
        r.incr(key("name"))
    except redis.ResponseError as e:
        p("INCR on 'asha' fails:", e)
    blob = b"\x00\xffPNG\r\n\x1a\n"
    p("binary value survives:", roundtrip_bytes(raw_client(r), key("blob"), blob) == blob,
      "STRLEN", r.strlen(key("blob")))

    p("\n== Hashes ==")
    u = key("user", 1)
    p("HSET new fields:", save_user(r, u, {"name": "Asha", "city": "Pune", "points": 10}))
    p("HSET again (all updates, nothing new):", save_user(r, u, {"city": "Delhi", "points": 10}))
    p("HINCRBY points +5:", add_points(r, u, "points", 5))
    p("HGETALL:", dict(sorted(load_user(r, u).items())))
    r.hset(u, "session", "abc")
    p("HEXPIRE session 600s (1 = set):", r.hexpire(u, 600, "session"), "HTTL in (0, 600]:",
      0 < r.httl(u, "session")[0] <= 600)
    p("HEXPIREAT in the past (2 = deleted now):", expire_field_now(r, u, "session"),
      "fields left:", sorted(r.hkeys(u)))
    p("HTTL of a field without a TTL is -1, of a missing field -2:", r.httl(u, "name", "nope"))

    p("\n== Lists as a queue ==")
    q, work = key("jobs"), key("jobs", "processing")
    p("LPUSH 3 jobs, length:", enqueue(r, q, "job1", "job2", "job3"))
    p("LRANGE 0 -1 (head first):", r.lrange(q, 0, -1))
    p("RPOP gives the oldest:", dequeue(r, q))
    p("LMOVE into processing:", claim_job(r, q, work), "| queue:", r.lrange(q, 0, -1),
      "| processing:", r.lrange(work, 0, -1))
    r.lrem(work, 1, "job2")  # the worker finished job2: remove it from processing
    p("after LREM the empty list is gone, EXISTS:", r.exists(work))

    p("\n== Sets ==")
    a, b = key("likes", "asha"), key("likes", "tom")
    r.sadd(a, "redis", "postgres", "kafka")
    r.sadd(b, "redis", "mongodb", "kafka", "kafka")  # duplicates are ignored
    p("SCARD tom (kafka added twice):", r.scard(b))
    for name, members in set_algebra(r, a, b).items():
        p(f"S{name.upper()}:", members)
    p("SISMEMBER asha redis:", bool(r.sismember(a, "redis")))

    p("\n== Sorted sets ==")
    z = key("latency")
    r.zadd(z, {"api": 12.5, "db": 40, "cache": 0.8, "auth": 25})
    p("ZRANGE 0 -1 WITHSCORES:", r.zrange(z, 0, -1, withscores=True))
    p("ZRANGE 10 30 BYSCORE:", scores_between(r, z, 10, 30))
    p("ZRANGE (12.5 30 BYSCORE (exclusive low):", scores_between(r, z, "(12.5", 30))
    p("ZRANK db (0-based, lowest first):", r.zrank(z, "db"), "| ZREVRANK db:", r.zrevrank(z, "db"))

    p("\n== Streams ==")
    s = key("events")
    for i, action in enumerate(["login", "view", "buy", "logout"], start=1):
        append_event(r, s, {"user": "asha", "action": action}, event_id=f"{i}-0")
    p("XLEN:", r.xlen(s))
    p("XRANGE - + COUNT 2:", r.xrange(s, "-", "+", count=2))
    try:
        append_event(r, s, {"action": "late"}, event_id="2-0")
    except redis.ResponseError as e:
        p("XADD with an older id fails:", e)
    p("XTRIM MAXLEN 2 removed:", trim_stream(r, s, 2), "| left:", [eid for eid, _ in r.xrange(s)])

    p("\n== Bitmaps and HyperLogLog ==")
    bm = key("active", "2026-12-17")
    for user_id in (1, 5, 5, 42):
        r.setbit(bm, user_id, 1)  # one bit per user id: 1 million users fit in 125 KB
    p("BITCOUNT active users:", r.bitcount(bm), "| GETBIT 5:", r.getbit(bm, 5), "| GETBIT 6:", r.getbit(bm, 6))
    hll = key("visitors")
    r.pfadd(hll, *[f"ip-{i}" for i in range(10_000)])
    r.pfadd(hll, *[f"ip-{i}" for i in range(5_000)])  # repeats do not count
    est = r.pfcount(hll)
    p("PFCOUNT of 10000 distinct within 2%:", abs(est - 10_000) <= 200,
      "| memory is at most 12 KB whatever the count")

    p("\n== Keyspace ==")
    for k2 in (key("config", "mode"), u, q, a, z, s, hll):
        p(f"TYPE {k2.removeprefix(PREFIX)}:", r.type(k2))  # HyperLogLog is a string underneath
    p("OBJECT ENCODING of the small hash:", r.object("encoding", u),
      "(listpack: compact until 128 fields; 'ex' because a field had a TTL)")
    r.set(key("temp"), "x", ex=100)
    p("TTL no expiry -> -1:", r.ttl(u), "| missing key -> -2:", r.ttl(key("nope")),
      "| with EX 100 in (0, 100]:", 0 < r.ttl(key("temp")) <= 100)
    found = scan_keys(r, key("likes", "*"))
    p("SCAN MATCH likes:*:", [f.removeprefix(PREFIX) for f in found])
    p("SCAN ... TYPE zset:", sorted(x.removeprefix(PREFIX) for x in set(r.scan_iter(match=PREFIX + "*", _type="zset"))))


def main() -> None:
    r = redis.Redis.from_url(os.environ.get("REDIS_URL", DEFAULT_URL), decode_responses=True)
    reset(r)
    demo(r, sys.stdout)


if __name__ == "__main__":
    main()
