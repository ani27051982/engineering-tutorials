# Redis data types: strings, hashes, lists, sets, sorted sets, streams, bitmaps, HyperLogLog

Author: Animesh Kumar Dubey

Every Redis key holds exactly one typed value, and every type comes with its own server-side
commands. That is the whole design model: instead of reading a blob, changing it in the
application and writing it back, you send the server a command that changes the value in
place (`INCR`, `HINCRBY`, `LPUSH`, `ZADD`) atomically and usually in O(1) or O(log n). Choosing
the right type for a job is most of the work, and this lesson walks through each one with the
options and gotchas that matter in practice.

| Script | [`datatypes.py`](datatypes.py) (Python, redis-py) |
|---|---|
| Keys used | `t:datatypes:*` only, deleted with SCAN before each run |
| Tests | `tests/unit/test_redis_datatypes.py`, `tests/integration/test_redis_datatypes_integration.py`, golden output `tests/regression/golden/redis-datatypes.txt` |

## How it works

| Type | Commands shown | Typical job |
|---|---|---|
| string | `SET k v NX / XX / EX / GET / KEEPTTL`, `INCR`, `INCRBY`, `STRLEN` | counters, flags, cached JSON, locks |
| hash | `HSET` (many fields), `HINCRBY`, `HGETALL`, `HEXPIRE`, `HTTL`, `HEXPIREAT` | one object with independently updated fields |
| list | `LPUSH`, `RPOP`, `LRANGE`, `LMOVE`, `LREM` | FIFO queues, recent items |
| set | `SADD`, `SCARD`, `SISMEMBER`, `SINTER`, `SUNION`, `SDIFF` | tags, unique visitors per item, set algebra |
| sorted set | `ZADD`, `ZRANGE ... BYSCORE`, `ZRANK`, `ZREVRANK` | rankings, time indexes, priority queues |
| stream | `XADD`, `XRANGE`, `XLEN`, `XTRIM` | append-only event logs (consumer groups in [`../messaging`](../messaging)) |
| bitmap | `SETBIT`, `GETBIT`, `BITCOUNT` | one bit per user id: daily active users |
| HyperLogLog | `PFADD`, `PFCOUNT` | approximate unique counts in at most 12 KB |

Details the demo makes visible:

- **SET options.** `NX` writes only if the key is missing (the lock primitive), `XX` only if it
  exists, `EX`/`PX` set a TTL in the same command, `GET` returns the old value (it replaced the
  deprecated `GETSET`). A plain `SET` removes any TTL; `KEEPTTL` keeps it.
- **INCR** parses the string as a 64-bit signed integer. On `"asha"` it fails with
  `value is not an integer or out of range`; it never coerces.
- **Binary safe.** A string is a byte array: zero bytes, `\xff` and image data round-trip
  unchanged. The demo uses a second client with `decode_responses=False` to read raw bytes.
- **Hash field expiry (Redis 7.4).** `HEXPIRE key 600 FIELDS 1 session` gives one field a TTL.
  `HEXPIREAT` with a time in the past deletes the field at once and replies `2`. `HTTL` answers
  `-1` for a field without TTL and `-2` for a missing field. Before 7.4 only whole keys could
  expire. A hash with field TTLs reports the encoding `listpackex`.
- **Lists as queues.** `LPUSH` at the head plus `RPOP` at the tail is FIFO. `RPOP` loses the
  job if the worker crashes; `LMOVE queue processing RIGHT LEFT` moves it atomically to a
  processing list instead (`BLMOVE` is the blocking variant). An emptied list disappears.
- **Sorted sets** order by score, and `ZRANGE ... BYSCORE` takes `(` for an exclusive bound.
- **Streams** take explicit ids that must grow (`1-0`, `2-0`), or `*` for a server-made
  `<milliseconds>-<sequence>` id. An id that is not greater than the last one is rejected.
- **Keyspace.** `TYPE` names the type (a HyperLogLog is a `string`), `TTL` answers `-1` (no
  expiry) or `-2` (no key), `SCAN MATCH ... TYPE zset` filters while iterating.

## Syntax side by side

How the same jobs look in the other databases of this repo:

| Job | Redis | PostgreSQL / MySQL | MongoDB |
|---|---|---|---|
| Atomic counter | `INCR k` | `UPDATE t SET n = n + 1 WHERE id = ?` | `updateOne({_id}, {$inc: {n: 1}})` |
| Object with fields | `HSET user:1 name Asha` | a row | a document |
| Set if absent | `SET k v NX` | `INSERT ... ON CONFLICT DO NOTHING` / `INSERT IGNORE` | `updateOne(..., {$setOnInsert}, {upsert: true})` |
| Expiry | `EXPIRE`, `HEXPIRE` | a cron job deleting old rows | TTL index |
| Ranking | sorted set | `ORDER BY` + window functions ([`../../sql/ranking`](../../sql/ranking)) | `$setWindowFields` |
| Unique count | `PFCOUNT` (approximate) | `COUNT(DISTINCT x)` (exact, scans) | `$group` + `$addToSet` |

## Run it

From `databases/` with Redis running (`docker compose up -d redis`):

```bash
python3 redis/datatypes/datatypes.py
REDIS_URL=redis://otherhost:6379/0 python3 redis/datatypes/datatypes.py
DBS=redis python3 -m pytest -q tests -k redis_datatypes
```

## When to use which

- Need a number that many clients change: a string with `INCR`, never GET + SET.
- Need to update one attribute of an object: a hash, so you do not rewrite a serialized blob.
- Need ordering by a number: a sorted set. Ordering by arrival only: a list or a stream.
- Need to replay history or have several independent readers: a stream, not a list.
- Need "how many unique" over millions with a small error: HyperLogLog. Exact membership:
  a set (memory grows with the members).

## Common mistakes

- Running `KEYS pattern` in production: it walks the whole keyspace in one call and blocks
  every other client. Use `SCAN` and expect duplicates (collect into a set).
- `SET` on a key that had a TTL, expecting the TTL to survive. Use `KEEPTTL`.
- Storing a whole object as JSON and rewriting it for a one-field change: two writers lose
  each other's updates. Use a hash and `HSET` / `HINCRBY` per field.
- Using `RPOP` for jobs that must not be lost: use `LMOVE` to a processing list or a stream
  with a consumer group.
- Forgetting that the server deletes an emptied list, set, hash or sorted set: `EXISTS`
  answers 0 and `TYPE` answers `none`.
