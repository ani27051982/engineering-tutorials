"""Transactions in Redis: MULTI/EXEC, WATCH (optimistic locking), Lua scripts, Functions.

Author: Animesh Kumar Dubey

What it teaches
    Redis runs one command at a time, so every single command is atomic. To make SEVERAL
    commands atomic there are three tools, and none of them is a SQL transaction:

    - MULTI ... EXEC queues commands and runs them back to back with nothing in between.
      There is no rollback: if one queued command fails at run time, the others still apply.
      You cannot read a value inside MULTI and decide what to do next, because every reply
      comes at EXEC.
    - WATCH key ... MULTI ... EXEC adds optimistic locking: if any watched key changed after
      WATCH, EXEC does nothing and returns nil, and the client retries. This is how you do a
      read-modify-write (check a balance, then move money).
    - Lua (EVAL / EVALSHA) and Redis Functions (FUNCTION LOAD / FCALL, Redis 7) run logic ON
      the server, atomically, with reads and decisions in the middle. Usually the simplest
      correct answer.

How to run
    python redis/transactions/transactions.py    (REDIS_URL, default redis://localhost:6379/0)

Gotchas worth remembering
    - Errors come in two kinds. A command the server rejects while queueing (unknown command,
      wrong number of arguments) aborts the whole transaction: EXEC answers EXECABORT. A
      command that fails while running (INCR on text) fails alone and the rest are applied.
    - A Lua script that fails half way keeps the writes it already made. Validate first,
      write last.
    - A long script blocks every other client: keep scripts short and bounded.
    - Declare every key a script touches in KEYS, never build key names inside the script:
      Redis Cluster routes the call by KEYS.
    - Script cache (SCRIPT LOAD) is lost on restart and is not part of the data; EVALSHA can
      answer NOSCRIPT at any time. Functions are stored with the data (RDB/AOF, replicas).
    - Never SCRIPT FLUSH or FUNCTION FLUSH on a shared server: they remove everybody's.
"""

from __future__ import annotations

import hashlib
import os
import sys

import redis

DEFAULT_URL = "redis://localhost:6379/0"
PREFIX = "t:transactions:"
LIBRARY = "t_transactions"  # function libraries are global on the server: prefix the name too


def key(*parts) -> str:
    return PREFIX + ":".join(str(p) for p in parts)


def reset(r: redis.Redis) -> int:
    keys = list(r.scan_iter(match=PREFIX + "*", count=500))
    if keys:
        r.unlink(*keys)
    try:
        r.function_delete(LIBRARY)
    except redis.ResponseError:
        pass  # library not loaded
    return len(keys)


class RawSession:
    """One dedicated connection that shows the server's own replies (QUEUED, nil, errors).

    redis-py's pipeline hides the protocol (it buffers MULTI and turns a nil EXEC into
    WatchError); this helper sends one command at a time so the lesson can show each reply.
    """

    def __init__(self, r: redis.Redis):
        self.pool = r.connection_pool
        self.conn = self.pool.get_connection()

    def call(self, *args):
        self.conn.send_command(*args)
        try:
            return self.conn.read_response()
        except redis.ResponseError as e:
            return e

    def close(self) -> None:
        self.pool.release(self.conn)


def show(reply) -> str:
    """Format a raw reply like redis-cli does."""
    if reply is None:
        return "(nil)"
    if isinstance(reply, Exception):
        return f"(error) {reply}"
    if isinstance(reply, list):
        return "[" + ", ".join(show(x) for x in reply) + "]"
    return str(reply)


# --- MULTI / EXEC --------------------------------------------------------------------------

def multi_exec(r: redis.Redis, k: str) -> list:
    """Three commands in one MULTI/EXEC; replies arrive together at EXEC."""
    pipe = r.pipeline(transaction=True)
    pipe.incr(k)
    pipe.incrby(k, 10)
    pipe.get(k)
    return pipe.execute()


def exec_after_conflict(r: redis.Redis, k: str, other: redis.Redis) -> list[str]:
    """WATCH k, another client writes k, then MULTI/SET/EXEC: EXEC replies nil."""
    s = RawSession(r)
    try:
        log = [f"WATCH -> {show(s.call('WATCH', k))}"]
        other.set(k, "changed by someone else")
        log.append(f"MULTI -> {show(s.call('MULTI'))}")
        log.append(f"SET -> {show(s.call('SET', k, 'mine'))}")
        log.append(f"EXEC -> {show(s.call('EXEC'))}")
        return log
    finally:
        s.close()


def transfer(r: redis.Redis, src: str, dst: str, amount: int, interfere=None, max_attempts: int = 5) -> int:
    """Move ``amount`` from src to dst with WATCH; retry on conflict. Returns attempts used.

    ``interfere(attempt)`` runs between the read and EXEC, so a demo or a test can simulate
    another client writing at the worst moment. Raises ValueError on insufficient funds and
    on an amount below 1: a negative one passes the balance check and takes money from dst.
    """
    if amount < 1:
        raise ValueError(f"amount must be at least 1: {amount}")
    for attempt in range(1, max_attempts + 1):
        with r.pipeline() as pipe:
            try:
                pipe.watch(src, dst)  # after WATCH the pipeline runs commands immediately
                balance = int(pipe.get(src) or 0)
                int(pipe.get(dst) or 0)  # not a number: stop now, EXEC would keep the DECRBY and fail the INCRBY
                if balance < amount:
                    raise ValueError(f"insufficient funds: {balance} < {amount}")
                if interfere:
                    interfere(attempt)
                pipe.multi()  # from here on commands are queued
                pipe.decrby(src, amount)
                pipe.incrby(dst, amount)
                pipe.execute()  # raises WatchError if src or dst changed since WATCH
                return attempt
            except redis.WatchError:
                continue
    raise RuntimeError(f"gave up after {max_attempts} conflicting attempts")


def runtime_error_in_multi(r: redis.Redis, text_key: str, a: str, b: str) -> list:
    """INCR on a text value fails AT EXEC; the SETs around it are still applied (no rollback)."""
    r.set(text_key, "hello")
    pipe = r.pipeline(transaction=True)
    pipe.set(a, "1")
    pipe.incr(text_key)
    pipe.set(b, "2")
    return pipe.execute(raise_on_error=False)


def queue_error_aborts(r: redis.Redis, a: str) -> list[str]:
    """A command rejected while queueing makes EXEC abort: nothing at all is applied."""
    s = RawSession(r)
    try:
        log = [f"MULTI -> {show(s.call('MULTI'))}"]
        log.append(f"SET a 1 -> {show(s.call('SET', a, '1'))}")
        log.append(f"SET (missing value) -> {show(s.call('SET', a))}")
        log.append(f"EXEC -> {show(s.call('EXEC'))}")
        return log
    finally:
        s.close()


# --- Lua -----------------------------------------------------------------------------------

RESERVE_LUA = """
-- KEYS[1] = stock counter, ARGV[1] = quantity. Returns the new stock, or -1 if not enough.
local stock = tonumber(redis.call('GET', KEYS[1]) or '0')
local want = tonumber(ARGV[1])
if want < 1 then   -- DECRBY by a negative number would add stock
  return redis.error_reply('quantity must be at least 1')
end
if stock < want then
  return -1
end
return redis.call('DECRBY', KEYS[1], want)
"""

PARTIAL_LUA = """
redis.call('SET', KEYS[1], 'written before the error')
return redis.call('INCR', KEYS[2])   -- fails: KEYS[2] holds text
"""


def reserve(r: redis.Redis, stock_key: str, qty: int) -> int:
    """Check-and-decrement in one atomic step (EVAL sends the whole script each time)."""
    return r.eval(RESERVE_LUA, 1, stock_key, qty)


def sha1(script: str) -> str:
    """The id EVALSHA uses: the SHA1 of the exact script text."""
    return hashlib.sha1(script.encode()).hexdigest()


# --- Functions (Redis 7) -------------------------------------------------------------------

FUNCTIONS = f"""#!lua name={LIBRARY}

local function reserve(keys, args)
  local stock = tonumber(redis.call('GET', keys[1]) or '0')
  local want = tonumber(args[1])
  if want < 1 then return redis.error_reply('quantity must be at least 1') end
  if stock < want then return -1 end
  return redis.call('DECRBY', keys[1], want)
end

local function stock(keys, args)
  return tonumber(redis.call('GET', keys[1]) or '0')
end

redis.register_function('{LIBRARY}_reserve', reserve)
redis.register_function{{function_name='{LIBRARY}_stock', callback=stock, flags={{'no-writes'}}}}
"""


def as_dict(flat) -> dict:
    """RESP2 returns maps as flat [k1, v1, k2, v2] lists (FUNCTION LIST, XINFO ...)."""
    return flat if isinstance(flat, dict) else dict(zip(flat[::2], flat[1::2]))


def load_functions(r: redis.Redis) -> str:
    """FUNCTION LOAD REPLACE: (re)install the library; returns its name."""
    return r.function_load(FUNCTIONS, replace=True)


def demo(r: redis.Redis, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731
    other = redis.Redis(connection_pool=r.connection_pool)  # "another client"

    p("== MULTI / EXEC ==")
    p("INCR, INCRBY 10, GET in one transaction:", multi_exec(r, key("counter")))
    s = RawSession(r)
    p("raw protocol: MULTI ->", show(s.call("MULTI")), "| INCR ->", show(s.call("INCR", key("counter"))),
      "| EXEC ->", show(s.call("EXEC")))
    p("DISCARD drops the queue: MULTI ->", show(s.call("MULTI")), "| SET ->", show(s.call("SET", key("x"), "1")),
      "| DISCARD ->", show(s.call("DISCARD")), "| x exists:", r.exists(key("x")))
    s.close()

    p("\n== WATCH: a conflicting write makes EXEC return nil ==")
    r.set(key("watched"), "original")
    for line in exec_after_conflict(r, key("watched"), other):
        p(line)
    p("value:", r.get(key("watched")))

    p("\n== WATCH retry loop: transfer 30 from alice to bob ==")
    alice, bob = key("acct", "alice"), key("acct", "bob")
    r.mset({alice: 100, bob: 0})
    attempts_log = []

    def interfere(attempt):
        attempts_log.append(attempt)
        if attempt == 1:
            other.incrby(alice, 5)  # a deposit lands between our read and our EXEC

    p("attempts needed:", transfer(r, alice, bob, 30, interfere=interfere))
    p("balances alice, bob:", r.get(alice), r.get(bob), "(the deposit of 5 was kept, not overwritten)")
    try:
        transfer(r, alice, bob, 1000)
    except ValueError as e:
        p("transfer 1000:", e)

    p("\n== No rollback ==")
    a, b, t = key("a"), key("b"), key("text")
    results = runtime_error_in_multi(r, t, a, b)
    p("SET a, INCR text, SET b ->", [show(x) for x in results])
    p("a and b were still written:", r.get(a), r.get(b))
    r.delete(a)
    for line in queue_error_aborts(r, a):
        p(line)
    p("a after EXECABORT:", r.get(a))

    p("\n== Lua scripts ==")
    stock = key("stock", "widget")
    r.set(stock, 5)
    p("EVAL reserve 3:", reserve(r, stock, 3), "| reserve 3 again:", reserve(r, stock, 3), "| stock:", r.get(stock))
    sha = r.script_load(RESERVE_LUA)
    p("SCRIPT LOAD returns the SHA1 of the text:", sha == sha1(RESERVE_LUA))
    p("EVALSHA reserve 1:", r.evalsha(sha, 1, stock, 1))
    p("SCRIPT EXISTS:", r.script_exists(sha))
    unknown = "-- " + PREFIX + " never loaded\nreturn 1"
    try:
        r.evalsha(sha1(unknown), 0)
    except redis.exceptions.NoScriptError as e:
        p("EVALSHA of a script the server never saw:", e)
    reserve_script = r.register_script(RESERVE_LUA)  # EVALSHA; on NOSCRIPT it loads the script and retries
    p("register_script() call:", reserve_script(keys=[stock], args=[1]))
    r.set(key("text2"), "not a number")
    try:
        r.eval(PARTIAL_LUA, 2, key("partial"), key("text2"))
    except redis.ResponseError as e:
        p("script failed:", str(e).split(" script:")[0])
    p("but its first write stayed:", r.get(key("partial")))

    p("\n== Redis Functions ==")
    p("FUNCTION LOAD REPLACE:", load_functions(r))
    r.set(stock, 4)
    p("FCALL reserve 3:", r.fcall(f"{LIBRARY}_reserve", 1, stock, 3), "| again:", r.fcall(f"{LIBRARY}_reserve", 1, stock, 3))
    p("FCALL_RO stock (flag no-writes, allowed on replicas):", r.fcall_ro(f"{LIBRARY}_stock", 1, stock))
    lib = as_dict(r.function_list(library=LIBRARY)[0])
    p("FUNCTION LIST:", lib["library_name"], sorted(as_dict(f)["name"] for f in lib["functions"]))


def main() -> None:
    r = redis.Redis.from_url(os.environ.get("REDIS_URL", DEFAULT_URL), decode_responses=True)
    reset(r)
    demo(r, sys.stdout)


if __name__ == "__main__":
    main()
