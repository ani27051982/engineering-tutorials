"""Messaging with Redis: pub/sub (fire and forget) and streams with consumer groups (durable).

Author: Animesh Kumar Dubey

What it teaches
    Redis has two very different ways to move messages:

    - Pub/sub (PUBLISH / SUBSCRIBE / PSUBSCRIBE) pushes each message to the clients that are
      subscribed at that instant and keeps nothing. Fast and simple, but a subscriber that is
      offline, restarting or too slow simply misses messages. Good for "something changed,
      refresh" signals, chat typing indicators, cache invalidation broadcasts.
    - Streams (XADD / XREADGROUP / XACK) store messages in a log. A consumer group hands each
      message to one consumer, remembers which ones were delivered but not acknowledged (the
      Pending Entries List, PEL), and lets another consumer claim them if the first one died.
      This is a small Kafka-like work queue with at-least-once delivery.

How to run
    python redis/messaging/messaging.py          (REDIS_URL, default redis://localhost:6379/0)

Gotchas worth remembering
    - PUBLISH returns how many clients received the message. 0 means it is gone for good.
    - A connection in subscribe mode can only run (P)SUBSCRIBE, (P)UNSUBSCRIBE, PING and QUIT
      (with RESP2), so use a separate connection for normal commands.
    - Pub/sub channels are not keys (SCAN does not see them) and they are global to the
      server across databases, so they get the lesson prefix as well.
    - With streams, delivery is at least once: a consumer that crashes after doing the work
      but before XACK gets the message again (here or on another consumer). Make the handler
      idempotent.
    - XREADGROUP with ``>`` reads new messages; with ``0`` it re-reads this consumer's own
      pending ones. A restarted worker must do the second first, or its old messages wait
      until someone claims them.
"""

from __future__ import annotations

import os
import sys
import threading
import time

import redis

DEFAULT_URL = "redis://localhost:6379/0"
PREFIX = "t:messaging:"


def key(*parts) -> str:
    return PREFIX + ":".join(str(p) for p in parts)


def reset(r: redis.Redis) -> int:
    keys = list(r.scan_iter(match=PREFIX + "*", count=500))
    if keys:
        r.unlink(*keys)
    return len(keys)


# --- pub/sub -------------------------------------------------------------------------------

def subscribe(r: redis.Redis, channels=(), patterns=(), timeout: float = 2.0):
    """Open a PubSub, subscribe, and wait until the server confirmed every subscription.

    Waiting for the confirmations is what makes the demo deterministic: a PUBLISH sent before
    the server registered the subscription would be lost.
    """
    ps = r.pubsub()
    if channels:
        ps.subscribe(*channels)
    if patterns:
        ps.psubscribe(*patterns)
    wanted = len(channels) + len(patterns)
    confirmed, deadline = 0, time.monotonic() + timeout
    while confirmed < wanted and time.monotonic() < deadline:
        msg = ps.get_message(timeout=0.1)
        if msg and msg["type"] in ("subscribe", "psubscribe"):
            confirmed += 1
    if confirmed < wanted:
        ps.close()
        raise TimeoutError("subscriptions were not confirmed")
    return ps


def drain(ps, expected: int, timeout: float = 2.0) -> list[tuple]:
    """Poll get_message until ``expected`` messages arrived or ``timeout`` passed.

    Returns (type, pattern, channel, data) tuples; pattern is None for plain subscriptions.
    """
    got, deadline = [], time.monotonic() + timeout
    while len(got) < expected and time.monotonic() < deadline:
        msg = ps.get_message(timeout=0.05)
        if msg and msg["type"] in ("message", "pmessage"):
            got.append((msg["type"], msg["pattern"], msg["channel"], msg["data"]))
    return got


def listen_in_thread(r: redis.Redis, chan: str, expected: int, publish, timeout: float = 2.0) -> list:
    """The callback style: redis-py runs a background thread that calls a handler per message.

    ``publish`` is called once the subscription is confirmed. Returns the received payloads.
    """
    received, done = [], threading.Event()

    def handler(msg):
        received.append(msg["data"])
        if len(received) >= expected:
            done.set()

    ps = r.pubsub(ignore_subscribe_messages=True)
    ps.subscribe(**{chan: handler})
    worker = ps.run_in_thread(sleep_time=0.01, daemon=True)
    # PUBSUB NUMSUB asks the server itself whether the subscription is registered yet
    deadline = time.monotonic() + timeout
    while r.pubsub_numsub(chan)[0][1] < 1 and time.monotonic() < deadline:
        time.sleep(0.01)
    publish()
    done.wait(timeout)
    worker.stop()
    worker.join(timeout)
    ps.close()
    return received


# --- streams and consumer groups -----------------------------------------------------------

def create_group(r: redis.Redis, stream: str, group: str, start_id: str = "0") -> bool:
    """XGROUP CREATE stream group start MKSTREAM; False if the group already exists.

    ``start_id`` "0" delivers the whole existing history to the group, "$" only new entries.
    """
    try:
        r.xgroup_create(stream, group, id=start_id, mkstream=True)
        return True
    except redis.ResponseError as e:
        if "BUSYGROUP" in str(e):
            return False
        raise


def consume(r: redis.Redis, stream: str, group: str, consumer: str, count: int = 10,
            pending: bool = False) -> list[tuple[str, dict]]:
    """XREADGROUP GROUP g c COUNT n STREAMS s > (new) or 0 (my own pending entries)."""
    reply = r.xreadgroup(group, consumer, {stream: "0" if pending else ">"}, count=count)
    return reply[0][1] if reply else []


def ack(r: redis.Redis, stream: str, group: str, *ids: str) -> int:
    """XACK removes the ids from the group's pending list; returns how many were pending."""
    return r.xack(stream, group, *ids) if ids else 0


def pending(r: redis.Redis, stream: str, group: str) -> list[tuple[str, str, int]]:
    """XPENDING stream group - + 100: (id, consumer, times delivered) per unacked entry.

    The idle time is in the reply too but changes every millisecond, so it is left out.
    """
    rows = r.xpending_range(stream, group, min="-", max="+", count=100)
    return [(row["message_id"], row["consumer"], row["times_delivered"]) for row in rows]


def claim(r: redis.Redis, stream: str, group: str, consumer: str, min_idle_ms: int, *ids: str) -> list[str]:
    """XCLAIM: take over specific entries that have been idle at least ``min_idle_ms``."""
    return [eid for eid, _ in r.xclaim(stream, group, consumer, min_idle_ms, list(ids))]


def autoclaim(r: redis.Redis, stream: str, group: str, consumer: str, min_idle_ms: int,
              start: str = "0-0", count: int = 100) -> tuple[str, list[str], list[str]]:
    """XAUTOCLAIM (6.2+): scan the PEL from ``start`` and claim every idle entry.

    Returns (next cursor, claimed ids, ids that were pending but no longer exist in the stream).
    A cursor of "0-0" means the scan reached the end.
    """
    cursor, messages, deleted = r.xautoclaim(stream, group, consumer, min_idle_ms,
                                             start_id=start, count=count)
    return cursor, [eid for eid, _ in messages], list(deleted)


def demo(r: redis.Redis, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731
    short = lambda name: name.removeprefix(PREFIX) if isinstance(name, str) else name  # noqa: E731

    p("== Pub/sub ==")
    news, sport = key("chan", "news"), key("chan", "sport")
    ps = subscribe(r, channels=[news])
    p("PUBLISH news (1 subscriber):", r.publish(news, "hello"))
    p("PUBLISH sport (nobody listens):", r.publish(sport, "goal!"))
    p("received:", [(t, short(c), d) for t, _, c, d in drain(ps, 1)])
    ps.close()

    p("\n== Pattern subscriptions ==")
    ps = subscribe(r, patterns=[key("chan", "orders", "*")])
    for region in ("eu", "us", "eu"):
        r.publish(key("chan", "orders", region), f"order from {region}")
    r.publish(key("chan", "ordersX"), "no match: the pattern needs the colon")
    for t, pattern, chan, data in drain(ps, 3):
        p(f"{t}: pattern={short(pattern)} channel={short(chan)} data={data!r}")
    p("anything else arrived:", drain(ps, 1, timeout=0.2))
    ps.close()

    p("\n== Messages published before subscribing are lost ==")
    late = key("chan", "late")
    p("PUBLISH with no subscriber reaches:", r.publish(late, "missed"))
    ps = subscribe(r, channels=[late])
    p("a subscriber that joins afterwards gets:", drain(ps, 1, timeout=0.3))
    ps.close()

    p("\n== Callback handler in a background thread ==")
    events = key("chan", "events")
    got = listen_in_thread(r, events, 3, lambda: [r.publish(events, f"e{i}") for i in range(3)])
    p("handler received, in publish order:", got)

    p("\n== Streams with a consumer group ==")
    s, g = key("orders"), "billing"
    p("XGROUP CREATE ... MKSTREAM:", create_group(r, s, g))
    p("again (BUSYGROUP):", create_group(r, s, g))
    for i in range(1, 6):
        r.xadd(s, {"order": f"o{i}", "amount": str(i * 10)}, id=f"{i}-0")
    first = consume(r, s, g, "worker-a", count=2)
    p("worker-a XREADGROUP > COUNT 2:", [eid for eid, _ in first])
    p("worker-a XACK 1-0:", ack(r, s, g, "1-0"), "| then crashes holding 2-0")
    rest = consume(r, s, g, "worker-b")
    p("worker-b XREADGROUP > :", [eid for eid, _ in rest], "(each entry goes to ONE consumer)")
    p("worker-b XACK all:", ack(r, s, g, *[eid for eid, _ in rest]))
    p("XACK again counts 0:", ack(r, s, g, "3-0"))
    summary = r.xpending(s, g)
    p("XPENDING summary: pending", summary["pending"], "min", summary["min"], "max", summary["max"],
      "consumers", sorted((c["name"], c["pending"]) for c in summary["consumers"]))
    p("XPENDING details:", pending(r, s, g))

    p("\n== Recovering a crashed consumer ==")
    p("XCLAIM with min-idle 60000 ms (too fresh, nothing):", claim(r, s, g, "worker-b", 60_000, "2-0"))
    time.sleep(0.05)
    p("XCLAIM with min-idle 20 ms:", claim(r, s, g, "worker-b", 20, "2-0"))
    p("now pending:", pending(r, s, g), "(delivered twice: handlers must be idempotent)")
    p("worker-b re-reads its own pending with id 0:", [eid for eid, _ in consume(r, s, g, "worker-b", pending=True)])
    ack(r, s, g, "2-0")
    for i in range(6, 9):
        r.xadd(s, {"order": f"o{i}", "amount": str(i * 10)}, id=f"{i}-0")
    p("worker-a reads", [eid for eid, _ in consume(r, s, g, "worker-a")], "and crashes again")
    r.xdel(s, "8-0")  # someone trimmed or deleted an entry that is still pending
    time.sleep(0.05)
    cursor, claimed, deleted = autoclaim(r, s, g, "worker-b", 20)
    p("XAUTOCLAIM by worker-b: cursor", cursor, "| claimed", claimed, "| deleted", deleted)
    p("now pending:", pending(r, s, g))
    ack(r, s, g, *claimed)
    info = r.xinfo_groups(s)[0]
    p("XINFO GROUPS:", {k: info[k] for k in ("name", "consumers", "pending", "last-delivered-id", "lag")})
    p("XINFO CONSUMERS:", sorted((c["name"], c["pending"]) for c in r.xinfo_consumers(s, g)))


def main() -> None:
    r = redis.Redis.from_url(os.environ.get("REDIS_URL", DEFAULT_URL), decode_responses=True)
    reset(r)
    demo(r, sys.stdout)


if __name__ == "__main__":
    main()
