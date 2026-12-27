"""Rate limiting and distributed locks with Redis.

Author: Animesh Kumar Dubey

What it teaches
    Three classic rate limiters, from simplest to smoothest, and a distributed lock:

    - Fixed window: INCR a counter per (client, window) and let it EXPIRE. One key, O(1),
      but a client can send twice the limit across a window boundary.
    - Sliding window log: a sorted set of request times; drop the old ones, count the rest.
      Exact, but memory grows with the limit (one entry per request).
    - Token bucket: a bucket refills at a steady rate and each request takes a token. Allows
      short bursts up to the bucket size and a steady average. Done in Lua so the
      read-compute-write is atomic.
    - Lock: SET key token NX PX ttl, and release with a Lua compare-and-delete so a client can
      only delete its own lock.

How to run
    python redis/ratelimiting/ratelimiting.py    (REDIS_URL, default redis://localhost:6379/0)

    The limiters take ``now`` as an argument (seconds or milliseconds) so the demo and the
    tests run on a fake clock and print the same thing every time. In production pass
    ``time.time()``, or read the clock inside the script with ``redis.call('TIME')`` so every
    application server agrees on the time.

Gotchas worth remembering
    - INCR then EXPIRE as two separate calls: if the client dies in between, the counter never
      expires. With one key per window it stays in memory forever; with one key per user the
      user is blocked forever. Send both in one MULTI.
    - Check-then-act ("count, and if below the limit add") is a race unless it runs as one
      atomic unit on the server: a Lua script or a WATCH transaction.
    - Lua numbers become Redis integers on the way out: ``return 2.5`` arrives as 2. Return
      fractional values as strings.
    - A lock with a TTL is a lease, not a mutex: if the holder pauses longer than the TTL
      (GC, swap, a slow network) the lock expires and a second client gets it while the first
      still thinks it holds it. Only a fencing token checked by the resource closes that gap,
      and only if it is handed out together with the lock: a paused holder that asks for its
      number later would get a higher one than the new holder.
"""

from __future__ import annotations

import os
import sys
import time
import uuid

import redis

DEFAULT_URL = "redis://localhost:6379/0"
PREFIX = "t:ratelimiting:"


def key(*parts) -> str:
    return PREFIX + ":".join(str(p) for p in parts)


def reset(r: redis.Redis) -> int:
    keys = list(r.scan_iter(match=PREFIX + "*", count=500))
    if keys:
        r.unlink(*keys)
    return len(keys)


# --- fixed window --------------------------------------------------------------------------

def window_key(client: str, window_s: int, now: float) -> str:
    """One counter per client and window number: ``...:fw:<client>:<now // window>``."""
    return key("fw", client, int(now // window_s))


def fixed_window_allow(r: redis.Redis, client: str, limit: int, window_s: int, now: float) -> tuple[bool, int]:
    """INCR + EXPIRE NX in one MULTI/EXEC. Returns (allowed, count in this window)."""
    k = window_key(client, window_s, now)
    pipe = r.pipeline(transaction=True)
    pipe.incr(k)
    pipe.expire(k, window_s * 2, nx=True)  # NX: only the first request sets the TTL
    count = pipe.execute()[0]
    return count <= limit, count


# --- sliding window log --------------------------------------------------------------------

SLIDING_LOG_LUA = """
-- KEYS[1] = the log, ARGV = now_ms, window_ms, limit, request_id
local now, window, limit = tonumber(ARGV[1]), tonumber(ARGV[2]), tonumber(ARGV[3])
redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - window)
local used = redis.call('ZCARD', KEYS[1])
if used < limit then
  redis.call('ZADD', KEYS[1], now, ARGV[4])
  redis.call('PEXPIRE', KEYS[1], window)
  return {1, used + 1}
end
return {0, used}
"""


def sliding_log_allow(r: redis.Redis, client: str, limit: int, window_ms: int, now_ms: int,
                      request_id: str | None = None) -> tuple[bool, int]:
    """Exact sliding window: allowed if fewer than ``limit`` requests in (now - window, now].

    The member must be unique per request (two requests in the same millisecond would
    otherwise be one member). Returns (allowed, requests counted in the window).
    """
    rid = request_id or uuid.uuid4().hex
    allowed, used = r.eval(SLIDING_LOG_LUA, 1, key("log", client), now_ms, window_ms, limit, rid)
    return bool(allowed), used


# --- token bucket --------------------------------------------------------------------------

TOKEN_BUCKET_LUA = """
-- KEYS[1] = bucket hash {tokens, ts}; ARGV = capacity, refill_per_s, now_ms, cost
local capacity = tonumber(ARGV[1])
local rate = tonumber(ARGV[2])
local now = tonumber(ARGV[3])
local cost = tonumber(ARGV[4])
local state = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(state[1]) or capacity      -- a new bucket starts full
local ts = tonumber(state[2]) or now
if now > ts then
  tokens = math.min(capacity, tokens + (now - ts) / 1000 * rate)
  ts = now
end
local allowed = 0
if tokens >= cost then
  tokens = tokens - cost
  allowed = 1
end
redis.call('HSET', KEYS[1], 'tokens', tokens, 'ts', ts)
-- an idle bucket refills completely in capacity / rate seconds; after that it can go
redis.call('PEXPIRE', KEYS[1], math.ceil(capacity / rate * 1000) + 1000)
return {allowed, tostring(tokens)}   -- tostring: a Lua 2.5 would arrive as the integer 2
"""


def token_bucket_allow(r: redis.Redis, client: str, capacity: int, refill_per_s: float,
                       now_ms: int, cost: int = 1) -> tuple[bool, float]:
    """Take ``cost`` tokens if available. Returns (allowed, tokens left)."""
    allowed, left = r.eval(TOKEN_BUCKET_LUA, 1, key("bucket", client), capacity, refill_per_s, now_ms, cost)
    return bool(allowed), float(left)


# --- distributed lock ----------------------------------------------------------------------

RELEASE_LUA = """
if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('DEL', KEYS[1])
end
return 0
"""

ACQUIRE_FENCED_LUA = """
-- KEYS[1] = lock, KEYS[2] = fence counter (it never expires), ARGV = token, ttl_ms
if redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then
  return redis.call('INCR', KEYS[2])
end
return false   -- arrives as nil: the lock is taken
"""

EXTEND_LUA = """
if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('PEXPIRE', KEYS[1], ARGV[2])
end
return 0
"""


def acquire_lock(r: redis.Redis, name: str, ttl_ms: int, token: str | None = None) -> str | None:
    """SET lock token NX PX ttl. Returns the token (proof of ownership) or None if taken."""
    token = token or uuid.uuid4().hex
    return token if r.set(key("lock", name), token, nx=True, px=ttl_ms) else None


def release_lock(r: redis.Redis, name: str, token: str) -> bool:
    """Delete the lock only if it still holds OUR token (GET + DEL atomically in Lua)."""
    return r.eval(RELEASE_LUA, 1, key("lock", name), token) == 1


def extend_lock(r: redis.Redis, name: str, token: str, ttl_ms: int) -> bool:
    """Renew the lease, again only if it is still ours."""
    return r.eval(EXTEND_LUA, 1, key("lock", name), token, ttl_ms) == 1


def naive_release(r: redis.Redis, name: str) -> int:
    """The bug this lesson warns about: DEL without checking whose lock it is."""
    return r.delete(key("lock", name))


def acquire_fenced(r: redis.Redis, name: str, ttl_ms: int, token: str) -> int | None:
    """Take the lock and a fencing token in one step; None if the lock is taken.

    The number only grows, so the protected resource can reject writes with an older one.
    """
    return r.eval(ACQUIRE_FENCED_LUA, 2, key("lock", name), key("fence", name), token, ttl_ms)


def demo(r: redis.Redis, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731

    p("== Fixed window: 3 requests per 10 s ==")
    base = 1_700_000_000  # fake clock, epoch seconds, at the start of a window
    for t in (0, 1, 2, 3, 9.9):
        allowed, count = fixed_window_allow(r, "asha", 3, 10, base + t)
        p(f"t={t:>4}: allowed={allowed!s:5} count={count}")
    allowed, count = fixed_window_allow(r, "asha", 3, 10, base + 10)
    p(f"t=  10: allowed={allowed!s:5} count={count}  (new window, new key)")
    ttl = r.ttl(window_key("asha", 10, base + 10))
    p("the window key has a TTL:", 0 < ttl <= 20)
    burst = [fixed_window_allow(r, "tom", 3, 10, base + t)[0] for t in (7, 8, 9, 10, 11, 12)]
    p("boundary burst, tom at t=7..12:", burst, "->", sum(burst), "requests in 6 s with a limit of 3 per 10 s")

    p("\n== Sliding window log: 3 requests per 10 000 ms ==")
    now = 1_700_000_000_000
    for i, t in enumerate((0, 1000, 2000, 3000, 10_500, 11_000, 12_100)):
        allowed, used = sliding_log_allow(r, "asha", 3, 10_000, now + t, request_id=f"req{i}")
        p(f"t={t:>6} ms: allowed={allowed!s:5} in window={used}")
    p("entries kept in the sorted set:", r.zcard(key("log", "asha")))

    p("\n== Token bucket: capacity 5, refill 2 tokens/s ==")
    for t, cost in ((0, 1), (0, 1), (0, 1), (0, 1), (0, 1), (0, 1), (500, 1), (2000, 1), (2000, 4), (2250, 1), (10_000, 1)):
        allowed, left = token_bucket_allow(r, "asha", 5, 2, now + t, cost)
        p(f"t={t:>6} ms cost {cost}: allowed={allowed!s:5} tokens left={left:g}")
    p("bucket hash fields:", sorted(r.hkeys(key("bucket", "asha"))))

    p("\n== Distributed lock ==")
    a = acquire_lock(r, "report", 10_000, token="token-A")
    p("A acquires:", a is not None)
    p("B acquires while A holds it:", acquire_lock(r, "report", 10_000, token="token-B"))
    p("B releases with the wrong token:", release_lock(r, "report", "token-B"), "| lock still A's:",
      r.get(key("lock", "report")) == "token-A")
    p("A extends its lease:", extend_lock(r, "report", "token-A", 20_000))
    p("A releases:", release_lock(r, "report", "token-A"), "| releasing twice:", release_lock(r, "report", "token-A"))

    p("\n== Lock expiry gotcha ==")
    first = acquire_fenced(r, "job", 50, token="token-A")
    time.sleep(0.15)  # A is paused (GC, swap, network) longer than its 50 ms lease
    second = acquire_fenced(r, "job", 10_000, token="token-B")
    p("lease expired, B acquires:", second is not None)
    p("A wakes up; safe release refuses (not A's any more):", release_lock(r, "job", "token-A"))
    p("A naive DEL would delete B's lock, keys deleted:", naive_release(r, "job"))
    p("lock key exists after the naive DEL:", r.exists(key("lock", "job")), "(B is now unprotected)")
    p("fencing tokens for A then B:", first, second, "-> storage rejects A's late write with", first)


def main() -> None:
    r = redis.Redis.from_url(os.environ.get("REDIS_URL", DEFAULT_URL), decode_responses=True)
    reset(r)
    demo(r, sys.stdout)


if __name__ == "__main__":
    main()
