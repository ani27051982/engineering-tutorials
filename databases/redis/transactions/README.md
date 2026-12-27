# Transactions in Redis: MULTI/EXEC, WATCH, Lua scripts and Functions

Author: Animesh Kumar Dubey

Redis executes commands one at a time, so a single command is always atomic. Grouping several
commands is where Redis differs most from a SQL database: `MULTI/EXEC` runs a queue of commands
back to back with no other client in between, but has **no rollback** and cannot read a value
and decide in the middle. `WATCH` adds optimistic locking for read-modify-write. Lua scripts
and, since Redis 7, Functions run your logic on the server as one atomic step, which is often
the simplest correct tool. This lesson shows the raw protocol replies (`QUEUED`, a nil `EXEC`,
`EXECABORT`) next to what redis-py turns them into.

| Script | [`transactions.py`](transactions.py) (Python, redis-py, Lua) |
|---|---|
| Keys used | `t:transactions:*`, function library `t_transactions` (libraries are global, so the name is prefixed too) |
| Tests | `tests/unit/test_redis_transactions.py`, `tests/integration/test_redis_transactions_integration.py`, golden output `tests/regression/golden/redis-transactions.txt` |

## How it works

**MULTI / EXEC.** After `MULTI` every command answers `QUEUED`; `EXEC` runs them and returns all
replies at once (`[1, 11, '11']` in the demo). `DISCARD` throws the queue away. redis-py's
`pipeline(transaction=True)` sends `MULTI`, the commands and `EXEC` in one round trip.

**WATCH.** `WATCH k` before `MULTI` makes `EXEC` conditional: if any watched key was modified
by anyone after the `WATCH`, `EXEC` runs nothing and replies nil. The demo shows the raw
sequence `WATCH -> OK, MULTI -> OK, SET -> QUEUED, EXEC -> (nil)` after another client changed
the key. redis-py raises `WatchError` instead, and the `transfer` function retries: it reads
the balance, a deposit of 5 lands in between (simulated with the `interfere` hook), the first
`EXEC` fails, the second attempt reads the new balance and succeeds, and the deposit survives.

**No rollback.** There are two kinds of errors:

| When the error happens | Example | Result |
|---|---|---|
| While queueing | unknown command, wrong number of arguments | `EXEC` answers `EXECABORT`, nothing runs |
| While executing | `INCR` on `"hello"` | that command fails, every other command still applies |

The second case is the surprise for SQL users: `SET a`, `INCR text`, `SET b` leaves `a` and
`b` written. Redis' position is that such errors are programming bugs, and skipping rollback
keeps the server simple and fast.

**Lua scripts.** `EVAL script numkeys key... arg...` runs a script atomically; it can read,
decide and write. `SCRIPT LOAD` returns the SHA1 of the script text and `EVALSHA sha ...` runs it
without resending it. The script cache is not data: it is empty after a restart or failover, so
`EVALSHA` may answer `NOSCRIPT` at any time. redis-py's `register_script()` handles that:
it sends `SCRIPT LOAD` and then the `EVALSHA` again. A script that fails half way
**keeps the writes it already made**
(the demo's `PARTIAL_LUA`): validate first, write last. Scripts block the server while they
run; after `busy-reply-threshold` (5 s by default, called `lua-time-limit` before 7.0) other
clients get `BUSY` replies, and a script that already wrote can only be stopped by
`SHUTDOWN NOSAVE`.

**Functions (Redis 7.0+).** A library is loaded once with `FUNCTION LOAD` (`REPLACE` to
update) and called by name with `FCALL name numkeys keys... args...`. Unlike the script
cache, functions are part of the dataset: saved in RDB/AOF and replicated. A function
registered with the flag `no-writes` can be called with `FCALL_RO`, also on replicas; calling
a writing function with `FCALL_RO` is refused.

## Syntax side by side

| | Redis | PostgreSQL / MySQL / Oracle / SQL Server |
|---|---|---|
| Group statements | `MULTI ... EXEC` | `BEGIN ... COMMIT` |
| Undo on error | none | `ROLLBACK`, sent by the application or its framework |
| Read then decide inside | not in MULTI; use `WATCH` or Lua | yes, inside the transaction |
| Optimistic locking | `WATCH` + retry | a version column checked in `UPDATE ... WHERE version = ?` |
| Pessimistic locking | a lock key (see [`../ratelimiting`](../ratelimiting)) | `SELECT ... FOR UPDATE` (SQL Server: `WITH (UPDLOCK)`) |
| Server-side logic | Lua, Functions | stored procedures (PL/pgSQL, PL/SQL, T-SQL) |
| Isolation | serial: nothing interleaves with EXEC or a script | configurable isolation levels |

MongoDB sits in between: multi-document transactions with rollback exist, but on a replica
set and with a time limit (see the MongoDB lessons in this repo).

## Run it

```bash
python3 redis/transactions/transactions.py
DBS=redis python3 -m pytest -q tests -k redis_transactions
```

## When to use which

- Several independent writes that should land together: `MULTI/EXEC`.
- Read, compute in the application, write back, low contention: `WATCH` with a retry loop.
- Read and decide on the server, high contention, or logic shared by many services: a Lua
  script, or a Function if it should survive restarts and be versioned with the data.

## Common mistakes

- Expecting a rollback after a runtime error inside `MULTI`.
- Reading inside `MULTI` and using the value: the read returns `QUEUED`, not the value.
- Checking only "is there enough": a negative amount passes that check and moves money or stock
  the wrong way. Refuse it before anything is written.
- `WATCH` without a retry loop (or with an unbounded one).
- Building key names inside a Lua script instead of passing them in `KEYS`: it breaks in a
  cluster, where the call is routed by its keys, and all keys must share one hash slot.
- Long or unbounded loops in a script: every other client waits.
- `SCRIPT FLUSH` or `FUNCTION FLUSH` on a shared server: it removes everyone's scripts.
