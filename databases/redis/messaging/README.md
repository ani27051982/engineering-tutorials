# Messaging with Redis: pub/sub and streams with consumer groups

Author: Animesh Kumar Dubey

Redis has two messaging features that look similar and behave very differently. **Pub/sub**
pushes a message to whoever is subscribed at that instant and keeps nothing: perfect for
"something changed" signals, useless for work that must not be lost. **Streams** store every
message in an append-only log; a **consumer group** shares the messages among workers,
remembers which were delivered but not yet acknowledged, and lets a healthy worker take over
the messages of a crashed one. This lesson shows both, including the recovery path, with
explicit message ids so every run prints the same thing.

| Script | [`messaging.py`](messaging.py) (Python, redis-py) |
|---|---|
| Keys and channels | `t:messaging:*` only (channels too: they are global to the server) |
| Tests | `tests/unit/test_redis_messaging.py` (reply parsing), `tests/integration/test_redis_messaging_integration.py`, golden output `tests/regression/golden/redis-messaging.txt` |

## How it works

### Pub/sub

- `SUBSCRIBE chan` puts the connection in subscribe mode; `PUBLISH chan msg` returns the number
  of clients that received it. **0 means the message is gone**: the demo publishes to a channel
  with no subscriber and a subscriber that joins afterwards receives nothing.
- `PSUBSCRIBE t:messaging:chan:orders:*` matches channels by glob pattern; the message arrives
  as `pmessage` with both the pattern and the real channel.
- Two ways to read in Python: poll `pubsub.get_message(timeout=...)` (the demo's `drain`), or
  `pubsub.run_in_thread()` with a handler per channel (the demo's `listen_in_thread`).
- To make the demo deterministic, `subscribe()` waits until the server confirmed each
  subscription before anything is published. Without that wait the first message can be
  published before the server registered the subscriber, and it is silently lost.
- A subscriber that reads too slowly is disconnected when its output buffer passes
  `client-output-buffer-limit pubsub 32mb 8mb 60` (the default), and it loses whatever was
  queued.

### Streams and consumer groups

```
XGROUP CREATE orders billing 0 MKSTREAM          # 0 = deliver history, $ = only new
XREADGROUP GROUP billing worker-a COUNT 2 STREAMS orders >    # new messages for me
XACK orders billing 1-0                          # done with 1-0
XPENDING orders billing                          # delivered but not acknowledged
XCLAIM orders billing worker-b 60000 2-0         # take 2-0 if idle >= 60 s
XAUTOCLAIM orders billing worker-b 60000 0-0     # scan and take every idle entry
XREADGROUP GROUP billing worker-b STREAMS orders 0   # re-read MY pending entries
```

The demo plays a crash: worker-a reads `1-0` and `2-0`, acknowledges only `1-0` and dies.
`XPENDING` shows `2-0` owned by worker-a, delivered once. `XCLAIM` with a 60 s minimum idle
time refuses (the entry is too fresh, worker-a may still be working); after 50 ms a 20 ms
threshold succeeds, and the delivery count becomes 2. Later `XAUTOCLAIM` scans the whole
pending list: it returns the next cursor (`0-0` = finished), the claimed entries, and entries
that were pending but have been deleted from the stream (`8-0` was removed with `XDEL`; since
Redis 7 such entries are also removed from the pending list).

Key facts:

- Each message goes to **one** consumer of a group. Several groups on one stream each get
  every message (like Kafka consumer groups).
- Delivery is **at least once**. A consumer that crashes after the work but before `XACK`
  gets the message again. Handlers must be idempotent. This covers a crashed consumer. A crash
  of Redis itself can still lose the last entries, up to about a second of them with the default
  AOF setting and more with snapshots alone (see [`../persistence`](../persistence)).
- `>` reads new messages, `0` reads this consumer's own pending ones. A restarted worker reads
  its pending entries first.
- The delivery count is how to detect poison messages: after N deliveries, copy the entry to a
  dead-letter stream and `XACK` it.
- Streams grow forever unless trimmed: `XADD ... MAXLEN ~ 100000` or `XTRIM ... MINID`.
- `XINFO GROUPS` shows each group's pending count and `lag` (entries not yet delivered, 7.0+).

## Syntax side by side

| | Redis pub/sub | Redis streams | Kafka | PostgreSQL | MongoDB |
|---|---|---|---|---|---|
| Stored | no | yes, until trimmed | yes, by retention | `LISTEN/NOTIFY`: no | change streams read the oplog |
| Replay old messages | no | `XRANGE`, group from `0` | seek to an offset | no | resume token while it is still in the oplog |
| Work sharing | no (everyone gets all) | consumer groups | consumer groups + partitions | `SELECT ... FOR UPDATE SKIP LOCKED` on a jobs table | not built in |
| Acknowledgement | none | `XACK` per message | committed offset per partition | `COMMIT` | resume token you store |

Redis 7 also has **sharded pub/sub** (`SSUBSCRIBE` / `SPUBLISH`): in a cluster a shard channel
lives on the node that owns its hash slot, instead of every message being broadcast to every
node.

## Run it

```bash
python3 redis/messaging/messaging.py
DBS=redis python3 -m pytest -q tests -k redis_messaging
```

## When to use which

- Pub/sub: cache invalidation broadcasts, live dashboards, presence and typing indicators,
  anything where a missed message is harmless because the next one or a reload fixes it.
- Streams: job queues, event logs, audit trails, fan-out to several services, anything where a
  message must be processed even if a worker is down for a while.
- A real broker (Kafka, RabbitMQ): very long retention, very high volume, cross-datacenter
  replication, or routing rules beyond "one stream, many groups".

## Common mistakes

- Using pub/sub for jobs and losing them during every deploy.
- Publishing right after sending `SUBSCRIBE` without waiting for the confirmation.
- Running normal commands on the connection that is in subscribe mode.
- Never acknowledging (`XACK`): the pending list grows forever and `XPENDING` gets slow.
- Claiming with a tiny `min-idle-time` in production: you steal messages from healthy but slow
  workers and process them twice. The lesson uses 20 ms only to keep the demo fast.
- Ignoring the deleted-ids part of the `XAUTOCLAIM` reply: those messages were trimmed or
  deleted before anyone processed them. Redis 7 drops them from the pending list for you, so
  this reply is the only trace that they were lost: log or alert on it.
