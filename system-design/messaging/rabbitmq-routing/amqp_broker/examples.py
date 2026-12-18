"""The six worked examples. Each returns plain data: ``make golden`` writes it to JSON.

1. :func:`routing`: one topology with every exchange type, an alternate
   exchange and a mandatory publish.
2. :func:`topic_matching`: the trie against one regex per binding, with
   100, 1,000 and 10,000 bindings.
3. :func:`queue_semantics`: prefetch and redelivery, TTLs (and why a
   per-message TTL waits for the head), max-length overflow, priorities,
   a retry loop through a dead-letter exchange with its ``x-death``
   history, a poison message with and without a delivery limit.
4. :func:`durability`: a broker crash for every combination of durable
   queue, persistent message and publisher confirms; auto-ack against
   manual ack; a quorum queue against classic mirroring under one failure
   sequence; and the vote rule that keeps committed messages.
5. :func:`ordering`: how competing consumers and requeues break order,
   how a consistent-hash exchange keeps order per key, how many keys move
   when a queue is added, and the reordering that move causes.
6. :func:`flow_control`: the memory alarm blocking publishers,
   ``reject-publish`` nacks, ``drop-head`` dead-lettering.

Every example runs on a :class:`~amqp_broker.clock.FakeClock`, so the output
is the same on every machine.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
from typing import Any

from amqp_broker.broker import Broker
from amqp_broker.clock import FakeClock
from amqp_broker.exchanges import HashRing, stable_hash
from amqp_broker.matching import RegexTopicMatcher, TopicTrie, compare
from amqp_broker.model import PERSISTENT, BrokerDown, ConnectionBlocked, Properties
from amqp_broker.replication import MirroredQueue, QuorumQueue, Unavailable


# ---------------------------------------------------------------------------
# 1. routing
# ---------------------------------------------------------------------------
def build_routing_topology(broker: Broker) -> None:
    """The topology of example 1 (also what ``make run`` declares)."""
    b = broker
    b.declare_exchange("events.unrouted", "fanout")
    b.declare_queue("unrouted", durable=True)
    b.bind("events.unrouted", "unrouted")
    b.declare_exchange("events", "topic", alternate_exchange="events.unrouted")
    for queue, key in (("eu-orders", "orders.eu.*"), ("all-orders", "orders.#"), ("failures", "#.failed")):
        b.declare_queue(queue, durable=True)
        b.bind("events", queue, key)
    b.declare_exchange("payments", "direct")
    for method in ("card", "wire"):
        b.declare_queue(f"{method}-payments", durable=True)
        b.bind("payments", f"{method}-payments", method)
    b.declare_exchange("broadcast", "fanout")
    for queue in ("audit", "search-index", "cache-invalidate"):
        b.declare_queue(queue, durable=True)
        b.bind("broadcast", queue)
    b.declare_exchange("documents", "headers")
    b.declare_queue("pdf-eu", durable=True)
    b.bind("documents", "pdf-eu", "", {"x-match": "all", "format": "pdf", "region": "eu"})
    b.declare_queue("urgent", durable=True)
    b.bind("documents", "urgent", "", {"x-match": "any", "priority": "high", "sla": "gold"})


def routing() -> dict[str, Any]:
    """Publish a set of messages through each exchange type and record where they went."""
    b = Broker(FakeClock(0))
    build_routing_topology(b)
    ch = b.channel()
    cases = [
        ("events", "orders.eu.created", {}, False),
        ("events", "orders.us.created", {}, False),
        ("events", "orders.eu.payment.failed", {}, False),
        ("events", "orders", {}, False),
        ("events", "shipping.ap.failed", {}, False),
        ("events", "users.signup", {}, False),
        ("payments", "card", {}, False),
        ("payments", "crypto", {}, True),
        ("payments", "crypto", {}, False),
        ("broadcast", "anything", {}, False),
        ("documents", "", {"format": "pdf", "region": "eu"}, False),
        ("documents", "", {"format": "pdf", "region": "us", "sla": "gold"}, False),
        ("documents", "", {"format": "csv", "region": "eu"}, True),
        ("", "audit", {}, False),
    ]
    rows = []
    for exchange, key, headers, mandatory in cases:
        r = ch.basic_publish(exchange, key, "{}", Properties(headers=headers), mandatory=mandatory)
        rows.append({"exchange": exchange or "(default)", "routing_key": key, "headers": headers,
                     "mandatory": mandatory, "queues": r.routed, "via_alternate": r.via_alternate,
                     "returned": r.returned})
    m = b.registry
    return {
        "publishes": rows,
        "queue_depths": {name: q.ready_count for name, q in b.queues.items()},
        "returned": int(m.get("amqp_messages_unroutable_total").value(result="returned")),
        "dropped": int(m.get("amqp_messages_unroutable_total").value(result="dropped")),
        "via_alternate": int(m.get("amqp_messages_alternate_total").value()),
    }


# ---------------------------------------------------------------------------
# 2. topic matching
# ---------------------------------------------------------------------------
def topic_matching() -> dict[str, Any]:
    """Wildcard semantics, trie and regex agree, and how their work grows with bindings."""
    patterns = ["orders.*.created", "orders.#", "#.failed", "*.eu.#", "orders.eu.*.paid", "#"]
    keys = ["orders.eu.created", "orders", "orders.eu.e1.paid", "payments.eu.failed", "orders.eu.e1.failed",
            "users", ""]
    trie, naive = TopicTrie(), RegexTopicMatcher()
    for p in patterns:
        trie.add(p, p)
        naive.add(p, p)
    samples = []
    for k in keys:
        a, b = trie.match(k), naive.match(k)
        assert a == b
        samples.append({"routing_key": k, "matches": a, "trie_visits": trie.visits,
                        "regex_evaluations": naive.evaluations})
    # Random patterns and keys over a tiny alphabet: wildcards collide often, so this is a real check.
    rng = random.Random(5)
    alphabet = ["a", "b", "c", "*", "#"]
    trie2, naive2 = TopicTrie(), RegexTopicMatcher()
    for i in range(300):
        p = ".".join(rng.choice(alphabet) for _ in range(rng.randint(1, 4)))
        trie2.add(p, f"q{i}")
        naive2.add(p, f"q{i}")
    mismatches = 0
    for _ in range(3_000):
        k = ".".join(rng.choice(["a", "b", "c", ""]) for _ in range(rng.randint(1, 5)))
        mismatches += trie2.match(k) != naive2.match(k)
    return {
        "patterns": patterns,
        "samples": samples,
        "random_check": {"bindings": len(naive2), "keys": 3_000, "mismatches": mismatches},
        "scaling": compare((100, 1_000, 10_000), messages=200),
    }


# ---------------------------------------------------------------------------
# 3. queue semantics
# ---------------------------------------------------------------------------
def _ids(deliveries) -> list[str]:
    return [d.body.decode() for d in deliveries]


def _prefetch_and_redelivery() -> dict[str, Any]:
    b = Broker(FakeClock(0))
    b.declare_queue("work")
    pub = b.channel()
    for i in range(1, 6):
        pub.basic_publish("", "work", f"m{i}")
    ch = b.channel()
    ch.basic_qos(2)
    c = ch.basic_consume("work")
    steps = [{"step": "consume with prefetch 2", "held": _ids(c.inbox), "ready": b.queues["work"].ready_count}]
    first, second = c.next(), c.next()
    ch.basic_ack(first.delivery_tag)
    steps.append({"step": "ack m1", "held": [d.body.decode() for d in c.inbox],
                  "ready": b.queues["work"].ready_count})
    ch.basic_nack(second.delivery_tag, requeue=True)
    held = list(c.inbox)
    steps.append({"step": "nack m2 with requeue", "held": _ids(held),
                  "redelivered": [d.redelivered for d in held], "ready": b.queues["work"].ready_count})
    ch.close()
    q = b.queues["work"]
    steps.append({"step": "close the channel", "ready_order": [e.message.body.decode() for e in q.ready()],
                  "redelivered": [e.redelivered for e in q.ready()]})
    return {"steps": steps}


def _ttl() -> dict[str, Any]:
    clock = FakeClock(0)
    b = Broker(clock)
    b.declare_exchange("dlx", "fanout")
    b.declare_queue("expired")
    b.bind("dlx", "expired")
    b.declare_queue("per-queue", arguments={"x-message-ttl": 1_000, "x-dead-letter-exchange": "dlx"})
    b.declare_queue("per-message", arguments={"x-dead-letter-exchange": "dlx"})
    ch = b.channel()
    ch.basic_publish("", "per-queue", "q1")
    clock.advance(500)
    ch.basic_publish("", "per-queue", "q2")
    ch.basic_publish("", "per-message", "long", Properties(expiration_ms=10_000))
    ch.basic_publish("", "per-message", "short", Properties(expiration_ms=1_000))
    clock.advance(700)
    b.tick()
    at_1200 = {"per_queue_ready": [e.message.body.decode() for e in b.queues["per-queue"].ready()],
               "per_message_ready": [e.message.body.decode() for e in b.queues["per-message"].ready()],
               "expired": [e.message.body.decode() for e in b.queues["expired"].ready()]}
    clock.advance(800)
    got = ch.basic_get("per-message")
    ch.basic_ack(got.delivery_tag)
    b.tick()
    after_head = {"consumed": got.body.decode(),
                  "per_message_ready": [e.message.body.decode() for e in b.queues["per-message"].ready()],
                  "expired": [e.message.body.decode() for e in b.queues["expired"].ready()]}
    return {"at_1200_ms": at_1200, "after_head_consumed_at_2000_ms": after_head,
            "short_ttl_waited_past_expiry_ms": 2_000 - 500 - 1_000}


def _max_length() -> dict[str, Any]:
    out = {}
    for mode in ("drop-head", "reject-publish"):
        b = Broker(FakeClock(0))
        b.declare_exchange("dlx", "fanout")
        b.declare_queue("overflowed")
        b.bind("dlx", "overflowed")
        b.declare_queue("bounded", arguments={"x-max-length": 3, "x-overflow": mode, "x-dead-letter-exchange": "dlx"})
        ch = b.channel()
        ch.confirm_select()
        confirms = [ch.basic_publish("", "bounded", f"m{i}").confirm for i in range(1, 6)]
        out[mode] = {"kept": [e.message.body.decode() for e in b.queues["bounded"].ready()],
                     "dead_lettered": [e.message.body.decode() for e in b.queues["overflowed"].ready()],
                     "confirms": confirms}
    return out


def _priority() -> dict[str, Any]:
    b = Broker(FakeClock(0))
    b.declare_queue("jobs", arguments={"x-max-priority": 9})
    ch = b.channel()
    sent = [("a", 0), ("b", 5), ("c", 9), ("d", 5), ("e", None), ("f", 200)]
    for body, p in sent:
        ch.basic_publish("", "jobs", body, Properties(priority=p))
    order = []
    while (d := ch.basic_get("jobs", auto_ack=True)) is not None:
        order.append(d.body.decode())
    return {"sent": [{"body": s, "priority": p} for s, p in sent], "delivered": order}


def _retry_loop() -> dict[str, Any]:
    """work --reject--> retry exchange --> work.retry (TTL 1 s) --expired--> work, up to 3 retries."""
    clock = FakeClock(0)
    b = Broker(clock)
    b.declare_exchange("work.dlx", "fanout")
    b.declare_queue("work", arguments={"x-dead-letter-exchange": "work.dlx"})
    b.declare_queue("work.retry", arguments={"x-message-ttl": 1_000, "x-dead-letter-exchange": "",
                                             "x-dead-letter-routing-key": "work"})
    b.bind("work.dlx", "work.retry")
    b.declare_queue("parking-lot")
    ch = b.channel()
    ch.basic_publish("", "work", "charge-42", Properties(message_id="charge-42", correlation_id="req-7"))
    hops = []
    for _ in range(5):
        d = ch.basic_get("work")
        if d is None:
            clock.advance(250)
            b.tick()
            continue
        deaths = d.properties.headers.get("x-death", [])
        retries = next((x["count"] for x in deaths if x["queue"] == "work" and x["reason"] == "rejected"), 0)
        hop = {"at_ms": clock.now_ms(), "retries_so_far": retries,
               "x_death": [{k: x[k] for k in ("queue", "reason", "count")} for x in deaths]}
        if retries >= 3:
            ch.basic_publish("", "parking-lot", d.body, d.properties)
            ch.basic_ack(d.delivery_tag)
            hop["action"] = "park"
            hops.append(hop)
            break
        ch.basic_reject(d.delivery_tag, requeue=False)
        hop["action"] = "reject (fails)"
        hops.append(hop)
        clock.advance(1_000)
        b.tick()
    return {"hops": hops, "parking_lot": b.queues["parking-lot"].ready_count}


def _poison() -> dict[str, Any]:
    out = {}
    for limit in (None, 3):
        b = Broker(FakeClock(0))
        b.declare_exchange("dlx", "fanout")
        b.declare_queue("poison-dlq")
        b.bind("dlx", "poison-dlq")
        args = {"x-dead-letter-exchange": "dlx"}
        if limit is not None:
            args["x-delivery-limit"] = limit
        b.declare_queue("orders", arguments=args)
        ch = b.channel()
        ch.basic_publish("", "orders", "bad-payload")
        deliveries = 0
        for _ in range(100):  # a consumer that always fails and requeues
            d = ch.basic_get("orders")
            if d is None:
                break
            deliveries += 1
            ch.basic_nack(d.delivery_tag, requeue=True)
        dlq = b.queues["poison-dlq"].ready()
        out["no limit" if limit is None else f"x-delivery-limit {limit}"] = {
            "deliveries": deliveries, "still_in_queue": b.queues["orders"].ready_count,
            "dead_lettered_reason": dlq[0].message.properties.headers["x-death"][0]["reason"] if dlq else None}
    return out


def _ttl_cycle() -> dict[str, Any]:
    clock = FakeClock(0)
    b = Broker(clock)
    b.declare_exchange("to-b", "fanout")
    b.declare_exchange("to-a", "fanout")
    b.declare_queue("a", arguments={"x-message-ttl": 100, "x-dead-letter-exchange": "to-b"})
    b.declare_queue("b", arguments={"x-message-ttl": 100, "x-dead-letter-exchange": "to-a"})
    b.bind("to-b", "b")
    b.bind("to-a", "a")
    b.channel().basic_publish("", "a", "loop")
    path = []
    for _ in range(5):
        clock.advance(100)
        b.tick()
        path.append({"at_ms": clock.now_ms(), "a": b.queues["a"].ready_count, "b": b.queues["b"].ready_count})
    return {"path": path,
            "dropped_as_cycle": int(b.registry.get("amqp_messages_dropped_total").value(
                queue="a", reason="dead_letter_cycle"))}


def queue_semantics() -> dict[str, Any]:
    """Queue behaviours, each in a fresh broker."""
    return {"prefetch_and_redelivery": _prefetch_and_redelivery(), "ttl": _ttl(), "max_length": _max_length(),
            "priority": _priority(), "retry_loop": _retry_loop(), "poison_message": _poison(),
            "ttl_cycle": _ttl_cycle()}


# ---------------------------------------------------------------------------
# 4. durability
# ---------------------------------------------------------------------------
def crash_matrix(messages: int = 100, fsync_ms: int = 40) -> list[dict[str, Any]]:
    """Publish one message per ms (fsync every 40 ms), crash after the last one, restart, count survivors."""
    rows = []
    for durable in (False, True):
        for persistent in (False, True):
            for confirms in (False, True):
                clock = FakeClock(0)
                b = Broker(clock, fsync_interval_ms=fsync_ms)
                b.declare_queue("q", durable=durable)
                ch = b.channel()
                if confirms:
                    ch.confirm_select()
                props = Properties(delivery_mode=PERSISTENT if persistent else 1)
                acked: set[int] = set()
                ch.on_confirm = lambda seq, result, acked=acked: acked.add(seq) if result == "ack" else None
                for i in range(messages):
                    clock.advance(1)
                    b.tick()
                    ch.basic_publish("", "q", f"m{i}", props)
                b.crash()
                clock.advance(1_000)
                b.restart()
                recovered = b.queues["q"].ready_count if "q" in b.queues else 0
                republished = 0
                if confirms:  # the publisher resends everything it never saw confirmed
                    if "q" not in b.queues:
                        b.declare_queue("q", durable=durable)
                    ch2 = b.channel()
                    ch2.confirm_select()
                    for seq in range(1, messages + 1):
                        if seq not in acked:
                            ch2.basic_publish("", "q", f"m{seq - 1}", props)
                            republished += 1
                    b.tick()
                final = b.queues["q"].ready_count if "q" in b.queues else 0
                rows.append({"durable_queue": durable, "persistent": persistent, "confirms": confirms,
                             "confirmed_before_crash": len(acked) if confirms else None,
                             "recovered": recovered, "republished": republished, "final": final,
                             "lost": messages - final})
    return rows


def _auto_ack() -> dict[str, Any]:
    out = {}
    for auto in (True, False):
        b = Broker(FakeClock(0))
        b.declare_queue("q", durable=True)
        pub = b.channel()
        for i in range(10):
            pub.basic_publish("", "q", f"m{i}", Properties(delivery_mode=PERSISTENT))
        ch = b.channel()
        ch.basic_qos(10)
        c = ch.basic_consume("q", auto_ack=auto)
        for _ in range(3):  # processed three, then the consumer process dies
            d = c.next()
            if not auto:
                ch.basic_ack(d.delivery_tag)
        ch.close()
        q = b.queues["q"]
        out["auto_ack" if auto else "manual_ack"] = {
            "processed": 3, "back_in_queue": q.ready_count, "lost": 10 - 3 - q.ready_count,
            "redelivered_flags": sum(e.redelivered for e in q.ready())}
    return out


def failure_sequence(queue, clock: FakeClock, messages: int = 30) -> dict[str, Any]:
    """Publish, consume, then: C restarts, B dies, leader A dies, A comes back."""
    confirmed: list[str] = []
    timeline = []
    unavailable_ms = 0.0

    def step(ms: float = 100) -> None:
        nonlocal unavailable_ms
        for _ in range(int(ms // 10)):
            clock.advance(10)
            queue.tick()
            confirmed.extend(queue.confirmed())
            if not queue.available():
                unavailable_ms += 10

    def publish(n: int, start: int) -> None:
        for i in range(start, start + n):
            try:
                queue.publish(f"m{i:02d}")
            except Unavailable:
                pass
            step(10)

    publish(10, 0)
    consumed = []
    for _ in range(4):  # a consumer takes four, the rest is a backlog
        m = queue.take()
        queue.ack(m)
        consumed.append(m)
        step(10)
    timeline.append({"event": "10 published, 4 consumed", "leader": queue.leader, "ready": len(queue.ready_ids())})
    queue.crash("C")
    publish(5, 10)
    queue.restart("C")
    step(100)
    timeline.append({"event": "C restarted after 5 more", "leader": queue.leader, "ready": len(queue.ready_ids())})
    publish(5, 15)
    queue.crash("B")
    step(100)
    timeline.append({"event": "B crashed", "leader": queue.leader, "available": queue.available()})
    queue.crash("A")
    step(1_000)
    timeline.append({"event": "A (leader) crashed, 1 s later", "leader": queue.leader,
                     "available": queue.available()})
    publish(5, 20)
    queue.restart("A")
    step(1_000)
    timeline.append({"event": "A back, 1 s later", "leader": queue.leader, "available": queue.available()})
    while queue.available():
        m = queue.take()
        if m is None:
            break
        queue.ack(m)
        consumed.append(m)
        step(10)
    confirmed_set = set(confirmed)
    lost = sorted(confirmed_set - set(consumed))
    return {"published": 25, "confirmed": len(confirmed_set), "consumed": len(set(consumed)), "lost_confirmed": lost,
            "lost": len(lost), "unavailable_ms": unavailable_ms, "elections": queue.elections,
            "timeline": timeline}


def durability() -> dict[str, Any]:
    """What survives a crash, single node and replicated."""
    replicated = {}
    for name, make in (("quorum", lambda c: QuorumQueue(c)),
                       ("mirrored, promote always", lambda c: MirroredQueue(c, promote="always")),
                       ("mirrored, promote when-synced", lambda c: MirroredQueue(c, promote="when-synced"))):
        clock = FakeClock(0)
        replicated[name] = failure_sequence(make(clock), clock)
    # The vote rule: a follower 50 ms behind may not become leader.
    votes = {}
    for rule in ("up_to_date", "any"):
        clock = FakeClock(0)
        q = QuorumQueue(clock, nodes=("A", "B", "C"), lag_ms={"B": 50}, vote_rule=rule)
        confirmed = []
        for i in range(20):
            q.publish(f"m{i:02d}")
            clock.advance(5)
            q.tick()
            confirmed += q.confirmed()
        q.crash("A")
        clock.advance(600)
        q.tick()
        clock.advance(10)
        q.tick()
        votes[rule] = {"confirmed": len(confirmed), "new_leader": q.leader,
                       "lost_confirmed": len(set(confirmed) - set(q.ready_ids()))}
    try:
        b = Broker(FakeClock(0))
        b.crash()
        b.channel()
        down = None
    except BrokerDown as err:
        down = str(err)
    return {"crash_matrix": crash_matrix(), "auto_ack": _auto_ack(), "replicated": replicated,
            "vote_rule": votes, "publish_while_down": down}


# ---------------------------------------------------------------------------
# 5. ordering
# ---------------------------------------------------------------------------
def _process(consumers: list[dict], broker: Broker, clock: FakeClock, fail_once: set[str]) -> list[str]:
    """Run consumers until idle. Each dict: channel, consumer, ms per message. Returns completion order."""
    done: list[str] = []
    busy_until = {id(c): 0.0 for c in consumers}
    current: dict[int, Any] = {}
    for _ in range(10_000):
        progressed = False
        for c in consumers:
            k = id(c)
            if k in current and busy_until[k] <= clock.now_ms():
                d = current.pop(k)
                body = d.body.decode()
                if body in fail_once:
                    fail_once.discard(body)
                    c["channel"].basic_nack(d.delivery_tag, requeue=True)
                else:
                    c["channel"].basic_ack(d.delivery_tag)
                    done.append(body)
                progressed = True
            if k not in current:
                d = c["consumer"].next()
                if d is not None:
                    current[k] = d
                    busy_until[k] = clock.now_ms() + c["ms"]
                    progressed = True
        if not current and not progressed:
            break
        if not progressed:
            clock.advance(1)
    return done


def _order_case(consumers: int, prefetch: int, ms: list[int], fail: set[str]) -> list[str]:
    clock = FakeClock(0)
    b = Broker(clock)
    b.declare_queue("acct-7")
    pub = b.channel()
    for i in range(1, 11):
        pub.basic_publish("", "acct-7", f"m{i:02d}")
    cs = []
    for i in range(consumers):
        ch = b.channel()
        ch.basic_qos(prefetch)
        cs.append({"channel": ch, "consumer": ch.basic_consume("acct-7"), "ms": ms[i]})
    return _process(cs, b, clock, set(fail))


def _inversions(order: list[str]) -> int:
    return sum(1 for i, a in enumerate(order) for b in order[i + 1:] if a > b)


def ordering() -> dict[str, Any]:
    """Order within a queue, across competing consumers, and across a consistent-hash rebalance."""
    cases = {
        "1 consumer, prefetch 1, m03 fails once": (1, 1, [1], {"m03"}),
        "1 consumer, prefetch 5, m03 fails once": (1, 5, [1], {"m03"}),
        "2 competing consumers, prefetch 1, no failure": (2, 1, [3, 1], set()),
        "2 competing consumers, prefetch 1, m03 fails once": (2, 1, [3, 1], {"m03"}),
    }
    competing = {}
    for name, (n, prefetch, ms, fail) in cases.items():
        order = _order_case(n, prefetch, ms, fail)
        competing[name] = {"completed": order, "inversions": _inversions(order)}

    keys = [f"acct-{i}" for i in range(10_000)]
    ring4, ring5 = HashRing(), HashRing()
    for q in ("q0", "q1", "q2", "q3"):
        ring4.add(q, 100)
        ring5.add(q, 100)
    ring5.add("q4", 100)
    moved_ring = sum(ring4.owner(k) != ring5.owner(k) for k in keys)
    moved_mod = sum(stable_hash(k) % 4 != stable_hash(k) % 5 for k in keys)
    balance = {}
    for weight in (1, 10, 100, 1_000):
        ring = HashRing()
        for q in ("q0", "q1", "q2", "q3"):
            ring.add(q, weight)
        counts: dict[str, int] = {}
        for k in keys:
            o = ring.owner(k)
            counts[o] = counts.get(o, 0) + 1
        balance[f"weight {weight}"] = {"keys_per_queue": [counts.get(q, 0) for q in ("q0", "q1", "q2", "q3")],
                                       "max_over_mean": round(max(counts.values()) / (len(keys) / 4), 3)}

    # A key that moves while its old queue still holds three of its messages.
    rebalance = {}
    for drain in (False, True):
        clock = FakeClock(0)
        b = Broker(clock)
        b.declare_exchange("accounts", "x-consistent-hash")
        for q in ("q0", "q1", "q2", "q3"):
            b.declare_queue(q)
            b.bind("accounts", q, "100")
        key = next(k for k in keys if ring4.owner(k) != ring5.owner(k))
        old_q = ring4.owner(key)
        ch = b.channel()
        for i in range(1, 4):
            ch.basic_publish("accounts", key, f"m{i:02d}")
        b.declare_queue("q4")
        b.bind("accounts", "q4", "100")
        held = []
        for i in range(4, 7):
            if drain and b.queues[old_q].ready_count:
                held.append(f"m{i:02d}")  # publisher pauses moved keys until the old queue has none left
            else:
                ch.basic_publish("accounts", key, f"m{i:02d}")
        # The new queue's consumer is idle and quick; the old queue's consumer is busy for a while.
        order = []
        while (d := ch.basic_get("q4", auto_ack=True)) is not None:
            order.append(d.body.decode())
        while (d := ch.basic_get(old_q, auto_ack=True)) is not None:
            order.append(d.body.decode())
        for body in held:
            ch.basic_publish("accounts", key, body)
        while (d := ch.basic_get("q4", auto_ack=True)) is not None:
            order.append(d.body.decode())
        rebalance["drain first" if drain else "switch at once"] = {
            "key": key, "from": old_q, "to": "q4", "processed": order, "inversions": _inversions(order)}

    # Single active consumer: one consumer gets everything, the second takes over on cancel.
    b = Broker(FakeClock(0))
    b.declare_queue("sac", arguments={"x-single-active-consumer": True})
    c1ch, c2ch = b.channel(), b.channel()
    c1ch.basic_qos(2)
    c2ch.basic_qos(2)
    c1 = c1ch.basic_consume("sac", "c1")
    c2 = c2ch.basic_consume("sac", "c2")
    pub = b.channel()
    for i in range(1, 7):
        pub.basic_publish("", "sac", f"m{i:02d}")
    got = []
    for _ in range(2):
        d = c1.next()
        c1ch.basic_ack(d.delivery_tag)
        got.append(("c1", d.body.decode()))
    c1ch.close()  # the active consumer goes away with m03 and m04 unacked: they go back first
    while (d := c2.next()) is not None:
        c2ch.basic_ack(d.delivery_tag)
        got.append(("c2", d.body.decode()))
    return {
        "competing_consumers": competing,
        "add_a_queue": {"keys": len(keys), "moved_consistent_hash": moved_ring, "moved_modulo": moved_mod,
                        "share_consistent_hash": round(moved_ring / len(keys), 4),
                        "share_modulo": round(moved_mod / len(keys), 4)},
        "ring_balance": balance,
        "rebalance": rebalance,
        "single_active_consumer": [{"consumer": c, "message": m} for c, m in got],
    }


# ---------------------------------------------------------------------------
# 6. flow control
# ---------------------------------------------------------------------------
def flow_control() -> dict[str, Any]:
    """Memory alarm, reject-publish with confirms, drop-head with a dead-letter queue."""
    b = Broker(FakeClock(0), memory_high_watermark_bytes=10_000)
    b.declare_queue("telemetry")
    ch = b.channel()
    events = []
    b.alarm_listeners.append(lambda on: events.append("alarm on: publishers blocked" if on else "alarm cleared"))
    accepted = blocked = 0
    for _ in range(15):
        try:
            ch.basic_publish("", "telemetry", b"x" * 1_000)
            accepted += 1
        except ConnectionBlocked:
            blocked += 1
    mem_peak = b.memory_used()
    cons = b.channel()
    for _ in range(3):
        d = cons.basic_get("telemetry")
        cons.basic_ack(d.delivery_tag)
    after = ch.basic_publish("", "telemetry", b"x" * 1_000).routed
    alarm = {"watermark_bytes": 10_000, "message_bytes": 1_000, "accepted": accepted, "blocked": blocked,
             "memory_at_block": mem_peak, "events": events, "publish_after_3_acks": after,
             "alarm_now": b.alarm}

    b = Broker(FakeClock(0))
    b.declare_queue("orders", durable=True, arguments={"x-max-length": 5, "x-overflow": "reject-publish"})
    ch = b.channel()
    ch.confirm_select()
    first = [ch.basic_publish("", "orders", f"o{i}").confirm for i in range(1, 9)]
    for _ in range(2):
        d = ch.basic_get("orders")
        ch.basic_ack(d.delivery_tag)
    retried = [ch.basic_publish("", "orders", f"o{i}").confirm for i in (6, 7, 8)]
    reject = {"max_length": 5, "first_8_confirms": first, "after_consuming_2_retry_o6_o7_o8": retried,
              "in_queue": [e.message.body.decode() for e in b.queues["orders"].ready()]}
    return {"memory_alarm": alarm, "reject_publish": reject}
