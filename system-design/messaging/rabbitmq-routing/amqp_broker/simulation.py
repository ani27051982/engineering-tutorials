"""``make load-test`` part 1: a discrete-event simulation on a virtual clock.

Every run drives the real code (:class:`~amqp_broker.broker.Broker`, the
consistent-hash exchange, :class:`~amqp_broker.replication.QuorumQueue` and
:class:`~amqp_broker.replication.MirroredQueue`) with a modelled workload:
Poisson arrivals, consumers with random processing times, network delays,
crashes at fixed times. Time only moves when the event loop says so, so the
numbers are the same on every machine and are checked against
``tests/regression/golden/load_simulation.json``.

Four tables:

1. **prefetch**: 1,200 messages/s to four consumers, one of them ten times
   slower, with prefetch 1, 10, 50 and unlimited.
2. **durability**: a broker crash (and a replicated-queue failure sequence)
   with and without durable queues, persistent messages and confirms.
3. **partitioning and ordering**: 2,000 messages/s over 1,000 keys (Zipf),
   one queue against competing consumers against a consistent-hash exchange
   with 8 and 16 queues, a queue added mid-run, requeue against retry in place.
4. **back-pressure**: a burst at three times the consumer capacity with no
   limit, with the memory alarm, with ``reject-publish`` and with ``drop-head``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import math
import random
from collections import defaultdict, deque
from typing import Any, Callable

from amqp_broker.broker import Broker
from amqp_broker.clock import FakeClock
from amqp_broker.metrics import Histogram
from amqp_broker.model import PERSISTENT, ConnectionBlocked, Properties
from amqp_broker.replication import MirroredQueue, QuorumQueue, Unavailable


class Loop:
    """A tiny event loop: callbacks ordered by (time, insertion order)."""

    def __init__(self) -> None:
        self.clock = FakeClock(0)
        self._heap: list[tuple[float, int, Callable, tuple]] = []
        self._n = 0

    def at(self, t: float, fn: Callable, *args: Any) -> None:
        """Run ``fn(*args)`` at virtual time ``t`` (ms)."""
        self._n += 1
        heapq.heappush(self._heap, (t, self._n, fn, args))

    def after(self, ms: float, fn: Callable, *args: Any) -> None:
        """Run ``fn(*args)`` ``ms`` from now."""
        self.at(self.clock.now_ms() + ms, fn, *args)

    def run(self, until: float) -> None:
        """Process events up to ``until`` ms."""
        while self._heap and self._heap[0][0] <= until:
            t, _, fn, args = heapq.heappop(self._heap)
            self.clock.set(max(t, self.clock.now_ms()))
            fn(*args)

    @property
    def now(self) -> float:
        return self.clock.now_ms()


def _pct(values: list[float]) -> dict[str, float]:
    h = Histogram("sim", "simulation latency", window=None)
    for v in values:
        h.observe(v)
    return {k: round(v, 2) for k, v in h.percentiles().items()}


def _poisson(loop: Loop, rng: random.Random, rate_per_s: float, until_ms: float, fn: Callable[[int], None]) -> None:
    """Call ``fn(i)`` at Poisson arrival times until ``until_ms``."""
    state = {"i": 0}

    def arrive() -> None:
        fn(state["i"])
        state["i"] += 1
        nxt = loop.now + rng.expovariate(rate_per_s / 1000)
        if nxt < until_ms:
            loop.at(nxt, arrive)

    loop.at(rng.expovariate(rate_per_s / 1000), arrive)


# ---------------------------------------------------------------------------
# 1. prefetch
# ---------------------------------------------------------------------------
PREFETCH_WORKLOAD = {"rate_per_s": 1_200, "duration_s": 10, "consumer_ms": [2, 2, 2, 20], "one_way_ms": 1.0}


def prefetch_run(prefetch: int, seed: int = 1, **overrides: Any) -> dict[str, Any]:
    """Four consumers (three fast, one slow) on one queue with ``prefetch`` (0 = unlimited)."""
    w = {**PREFETCH_WORKLOAD, **overrides}
    loop = Loop()
    rng = random.Random(seed + 100)  # service times and failures
    arrivals = random.Random(seed)  # the same arrivals for every configuration of a table
    broker = Broker(loop.clock)
    broker.declare_queue("work")
    pub = broker.channel()
    published: dict[str, float] = {}
    latencies: list[float] = []
    duration = w["duration_s"] * 1000
    one_way = w["one_way_ms"]
    consumers = []
    stats = []

    for idx, ms in enumerate(w["consumer_ms"]):
        ch = broker.channel()
        ch.basic_qos(prefetch)
        st = {"ms": ms, "buffer": deque(), "busy": False, "done": 0, "busy_ms": 0.0, "max_held": 0, "ch": ch}
        stats.append(st)

        def start(st=st) -> None:
            if st["busy"] or not st["buffer"]:
                return
            d = st["buffer"].popleft()
            st["busy"] = True
            took = st["ms"] * (0.5 + rng.random())
            st["busy_ms"] += max(0.0, min(loop.now + took, duration) - loop.now)
            loop.after(took, finish, st, d)

        def finish(st, d) -> None:
            st["busy"] = False
            st["done"] += 1
            latencies.append(loop.now - published[d.body.decode()])
            loop.after(one_way, st["ch"].basic_ack, d.delivery_tag)
            start(st)

        def arrive(d, st=st, start=start) -> None:
            st["buffer"].append(d)
            start(st)

        def on_delivery(d, st=st, arrive=arrive) -> None:
            st["max_held"] = max(st["max_held"], len(st["ch"].unacked))  # one consumer per channel
            loop.after(one_way, arrive, d)

        consumers.append(ch.basic_consume("work", f"c{idx}", on_delivery=on_delivery))

    def publish(i: int) -> None:
        mid = f"m{i}"
        published[mid] = loop.now
        loop.after(one_way, pub.basic_publish, "", "work", mid)

    _poisson(loop, arrivals, w["rate_per_s"], duration, publish)
    loop.run(duration)
    done_in_window = len(latencies)
    loop.run(math.inf)
    slow = max(range(len(stats)), key=lambda i: stats[i]["ms"])
    fast = [s for i, s in enumerate(stats) if i != slow]
    return {
        "prefetch": prefetch if prefetch else "unlimited",
        "published": len(published),
        "done_per_s_during_run": round(done_in_window / w["duration_s"], 1),
        "drained_after_s": round(loop.now / 1000, 2),
        "latency_ms": _pct(latencies),
        "slow_consumer_share": round(stats[slow]["done"] / len(latencies), 4),
        "max_held_by_one_consumer": max(s["max_held"] for s in stats),
        "fast_consumers_busy": round(sum(s["busy_ms"] for s in fast) / (len(fast) * duration), 3),
    }


# ---------------------------------------------------------------------------
# 2. durability
# ---------------------------------------------------------------------------
CRASH_WORKLOAD = {"rate_per_s": 1_000, "duration_s": 10, "consumer_ms": 1.0, "consumers": 2, "prefetch": 50,
                  "one_way_ms": 5.0, "fsync_ms": 20, "consumer_pause_ms": (3_500, 4_500), "crash_at_ms": 5_000,
                  "restart_at_ms": 6_000}


def crash_run(name: str, durable: bool, persistent: bool, confirms: bool, seed: int = 2) -> dict[str, Any]:
    """One broker, a consumer pause that builds a backlog, a crash, a restart."""
    w = CRASH_WORKLOAD
    loop = Loop()
    rng = random.Random(seed + 100)  # service times and failures
    arrivals = random.Random(seed)  # the same arrivals for every configuration of a table
    broker = Broker(loop.clock, fsync_interval_ms=w["fsync_ms"])
    broker.declare_queue("orders", durable=durable)
    props = Properties(delivery_mode=PERSISTENT if persistent else 1)
    duration = w["duration_s"] * 1000
    one_way = w["one_way_ms"]
    first_sent: dict[str, float] = {}
    processed: dict[str, int] = defaultdict(int)
    latencies: list[float] = []
    confirm_lat: list[float] = []
    lost_in_flight = 0
    state = {"up": True, "pub": None, "unconfirmed": {}, "outbox": deque(), "consumers": []}

    def connect_publisher() -> None:
        ch = broker.channel()
        if confirms:
            ch.confirm_select()

            def on_confirm(seq: int, result: str, ch=ch) -> None:
                mid = state["unconfirmed"].pop((ch.id, seq), None)
                if mid is not None:
                    confirm_lat.append(loop.now - first_sent[mid])
            ch.on_confirm = on_confirm
        state["pub"] = ch

    def send(mid: str) -> None:
        """The message reaches the broker one network delay after the publisher wrote it."""
        nonlocal lost_in_flight
        ch = state["pub"]
        if not broker.alive or ch is None or not ch.open:
            if confirms:
                state["outbox"].append(mid)  # never confirmed: the publisher will resend it
            else:
                lost_in_flight += 1  # written to a socket that died: nobody knows
            return
        seq = ch.next_seq
        if confirms:
            state["unconfirmed"][(ch.id, seq)] = mid
        ch.basic_publish("", "orders", mid, props)

    def publish(i: int) -> None:
        mid = f"m{i}"
        first_sent[mid] = loop.now
        if not state["up"]:
            state["outbox"].append(mid)  # the client knows the connection is down: it buffers
            return
        loop.after(one_way, send, mid)

    def start_consumers() -> None:
        state["consumers"] = []
        for k in range(w["consumers"]):
            ch = broker.channel()
            ch.basic_qos(w["prefetch"])
            st = {"buffer": deque(), "busy": False, "ch": ch}

            def start(st=st) -> None:
                if st["busy"] or not st["buffer"] or not st["ch"].open:
                    return
                if w["consumer_pause_ms"][0] <= loop.now < w["consumer_pause_ms"][1]:
                    loop.at(w["consumer_pause_ms"][1], start, st)
                    return
                d = st["buffer"].popleft()
                st["busy"] = True
                loop.after(rng.expovariate(1 / w["consumer_ms"]), finish, st, d)

            def finish(st, d) -> None:
                st["busy"] = False
                if not st["ch"].open:
                    return  # the broker died while we worked: the ack has nowhere to go
                mid = d.body.decode()
                processed[mid] += 1
                if processed[mid] == 1:
                    latencies.append(loop.now - first_sent[mid])
                loop.after(one_way, ack, st["ch"], d.delivery_tag)
                start(st)

            def ack(ch, tag) -> None:
                if ch.open and broker.alive:
                    ch.basic_ack(tag)

            def arrive(d, st=st, start=start) -> None:
                if st["ch"].open:
                    st["buffer"].append(d)
                    start(st)

            ch.basic_consume("orders", f"c{k}", on_delivery=lambda d, arrive=arrive: loop.after(one_way, arrive, d))
            state["consumers"].append(st)

    def crash() -> None:
        state["up"] = False
        broker.crash()

    def restart() -> None:
        broker.restart()
        if "orders" not in broker.queues:
            broker.declare_queue("orders", durable=durable)  # a transient queue is gone: the app redeclares it
        state["up"] = True
        connect_publisher()
        resend = list(state["unconfirmed"].values()) if confirms else []
        state["unconfirmed"].clear()
        for mid in resend + list(state["outbox"]):
            loop.after(one_way, send, mid)
        state["outbox"].clear()
        start_consumers()

    def tick() -> None:
        broker.tick()
        loop.after(5, tick)

    connect_publisher()
    start_consumers()
    _poisson(loop, arrivals, w["rate_per_s"], duration, publish)
    loop.at(w["crash_at_ms"], crash)
    loop.at(w["restart_at_ms"], restart)
    loop.at(5, tick)
    loop.run(duration + 30_000)
    lost = sum(1 for mid in first_sent if processed[mid] == 0)
    return {
        "name": name,
        "published": len(first_sent),
        "lost": lost,
        "lost_in_flight": lost_in_flight,
        "duplicates": sum(n - 1 for n in processed.values() if n > 1),
        "latency_ms": _pct(latencies),
        "confirm_p99_ms": _pct(confirm_lat)["p99"] if confirms else None,
    }


REPLICATED_WORKLOAD = {"rate_per_s": 1_000, "duration_s": 10, "consumer_rate_per_s": 1_200,
                       "consumer_pause_ms": (1_000, 7_000), "republish_after_ms": 1_000, "retry_ms": 100,
                       "failures": [(2_000, "crash", "C"), (2_500, "restart", "C"), (5_000, "crash", "B"),
                                    (6_000, "crash", "A"), (8_000, "restart", "A")]}


def replicated_run(name: str, make: Callable[[FakeClock], Any], seed: int = 3) -> dict[str, Any]:
    """A replicated queue under: consumers paused 1 to 7 s, C restarts, B dies, leader A dies and returns."""
    w = REPLICATED_WORKLOAD
    loop = Loop()
    rng = random.Random(seed + 100)  # service times and failures
    arrivals = random.Random(seed)  # the same arrivals for every configuration of a table
    queue = make(loop.clock)
    duration = w["duration_s"] * 1000
    first_sent: dict[str, float] = {}
    sent_at: dict[str, float] = {}
    confirmed: dict[str, float] = {}
    consumed: dict[str, int] = defaultdict(int)
    latencies: list[float] = []
    outbox: deque[str] = deque()
    unavailable = {"ms": 0.0}

    def try_send(mid: str) -> bool:
        try:
            queue.publish(mid)
        except Unavailable:
            return False
        if mid not in confirmed:
            sent_at[mid] = loop.now  # waiting for its confirm
        return True

    def publish(i: int) -> None:
        mid = f"m{i}"
        first_sent[mid] = loop.now
        if outbox or not try_send(mid):
            outbox.append(mid)

    def tick() -> None:
        queue.tick()
        for mid in queue.confirmed():
            confirmed.setdefault(mid, loop.now)
            sent_at.pop(mid, None)
        if not queue.available():
            unavailable["ms"] += 1
        loop.after(1, tick)

    def retry() -> None:
        while outbox and try_send(outbox[0]):
            outbox.popleft()
        # A publish that is not confirmed in time may have died with its leader: send it again.
        for mid, at in list(sent_at.items()):
            if loop.now - at >= w["republish_after_ms"] and not try_send(mid):
                break
        loop.after(w["retry_ms"], retry)

    def consume() -> None:
        if not (w["consumer_pause_ms"][0] <= loop.now < w["consumer_pause_ms"][1]):
            try:
                mid = queue.take()
                if mid is not None:
                    consumed[mid] += 1
                    if consumed[mid] == 1:
                        latencies.append(loop.now - first_sent[mid])
                    queue.ack(mid)
            except Unavailable:
                pass
        loop.after(1000 / w["consumer_rate_per_s"], consume)

    copies = {}
    for t, action, node in w["failures"]:
        loop.at(t - 1, lambda t=t: copies.setdefault(t, queue.safe_copies()))
        loop.at(t, getattr(queue, action), node)
    _poisson(loop, arrivals, w["rate_per_s"], duration, publish)
    loop.at(1, tick)
    loop.at(w["retry_ms"], retry)
    loop.at(0.5, consume)
    loop.run(duration + 20_000)
    lost_confirmed = sum(1 for mid in confirmed if consumed[mid] == 0)
    return {
        "name": name,
        "published": len(first_sent),
        "confirmed": len(confirmed),
        "lost_confirmed": lost_confirmed,
        "lost": sum(1 for mid in first_sent if consumed[mid] == 0),
        "duplicates": sum(n - 1 for n in consumed.values() if n > 1),
        "unavailable_s": round(unavailable["ms"] / 1000, 2),
        "safe_copies_before_leader_crash": copies[6_000],
        "latency_ms": _pct(latencies),
        "confirm_p99_ms": _pct([confirmed[m] - first_sent[m] for m in confirmed])["p99"],
    }


# ---------------------------------------------------------------------------
# 3. partitioning and ordering
# ---------------------------------------------------------------------------
PARTITION_WORKLOAD = {"rate_per_s": 2_000, "duration_s": 10, "keys": 1_000, "zipf_s": 1.0, "consumer_ms": 1.5,
                      "prefetch": 20, "failure_prob": 0.01, "one_way_ms": 0.5}


def _zipf_sampler(n: int, s: float, rng: random.Random) -> Callable[[], int]:
    weights = [1 / (k ** s) for k in range(1, n + 1)]
    total = sum(weights)
    cum, acc = [], 0.0
    for wt in weights:
        acc += wt / total
        cum.append(acc)
    import bisect

    return lambda: min(bisect.bisect_left(cum, rng.random()), n - 1)


def partition_run(name: str, queues: int, consumers_per_queue: int = 1, hashed: bool = True,
                  on_failure: str = "requeue", add_queue_at_ms: float | None = None, drain_moved: bool = False,
                  seed: int = 4) -> dict[str, Any]:
    """Keyed messages through one queue or a consistent-hash exchange; counts per-key order violations."""
    w = PARTITION_WORKLOAD
    loop = Loop()
    rng = random.Random(seed + 100)  # service times and failures
    arrivals = random.Random(seed)  # the same arrivals for every configuration of a table
    zipf = _zipf_sampler(w["keys"], w["zipf_s"], arrivals)
    broker = Broker(loop.clock)
    exchange = "stream"
    broker.declare_exchange(exchange, "x-consistent-hash" if hashed else "direct")
    duration = w["duration_s"] * 1000
    one_way = w["one_way_ms"]
    published: dict[int, tuple[str, float]] = {}  # seq of our message -> (key, time)
    latencies: list[float] = []
    max_done: dict[str, int] = {}
    out_of_order = {"n": 0}
    outstanding: dict[tuple[str, str], int] = defaultdict(int)
    held: dict[str, deque] = defaultdict(deque)
    moved = {"keys": set(), "old": {}}
    pub = broker.channel()
    workers: list[dict] = []

    def add_queue(qname: str) -> None:
        broker.declare_queue(qname)
        broker.bind(exchange, qname, "100" if hashed else "k")
        for c in range(consumers_per_queue):
            ch = broker.channel()
            ch.basic_qos(w["prefetch"])
            st = {"buffer": deque(), "busy": False, "ch": ch, "busy_ms": 0.0}
            workers.append(st)

            def start(st=st) -> None:
                if st["busy"] or not st["buffer"]:
                    return
                st["busy"] = True
                work(st, st["buffer"].popleft())

            def work(st, d) -> None:
                took = rng.expovariate(1 / w["consumer_ms"])
                st["busy_ms"] += max(0.0, min(loop.now + took, duration) - min(loop.now, duration))
                loop.after(took, finish, st, d)

            def finish(st, d) -> None:
                if rng.random() < w["failure_prob"]:
                    if on_failure == "retry":
                        work(st, d)  # transient error: try again in place, keeping our position
                        return
                    loop.after(one_way, st["ch"].basic_nack, d.delivery_tag, False, True)
                    st["busy"] = False
                    start(st)
                    return
                n = int(d.body)
                key, t0 = published[n]
                if n < max_done.get(key, -1):
                    out_of_order["n"] += 1
                max_done[key] = max(max_done.get(key, -1), n)
                latencies.append(loop.now - t0)
                loop.after(one_way, done, st["ch"], d, key)
                st["busy"] = False
                start(st)

            def arrive(d, st=st, start=start) -> None:
                st["buffer"].append(d)
                start(st)

            ch.basic_consume(qname, f"{qname}-c{c}", on_delivery=lambda d, arrive=arrive: loop.after(one_way, arrive, d))

    def done(ch, d, key) -> None:
        ch.basic_ack(d.delivery_tag)
        k = (d.queue, key)
        outstanding[k] -= 1
        if outstanding[k] == 0 and key in held and moved["old"].get(key) == d.queue:
            release(key)

    def release(key: str) -> None:
        while held[key]:
            send(held[key].popleft(), key)
        del held[key]

    def send(n: int, key: str) -> None:
        r = pub.basic_publish(exchange, key if hashed else "k", str(n))
        for q in r.routed:
            outstanding[(q, key)] += 1

    def publish(i: int) -> None:
        key = f"key-{zipf()}"
        published[i] = (key, loop.now)
        if key in held or (key in moved["keys"] and outstanding[(moved["old"][key], key)] > 0 and drain_moved):
            held[key].append(i)
            return
        loop.after(one_way, send, i, key)

    for q in range(queues):
        add_queue(f"q{q:02d}")

    moved_count = 0
    if add_queue_at_ms is not None:
        def rebalance() -> None:
            nonlocal moved_count
            ex = broker.exchanges[exchange]
            before = {f"key-{k}": ex.ring.owner(f"key-{k}") for k in range(w["keys"])}
            add_queue(f"q{queues:02d}")
            for key, old in before.items():
                if ex.ring.owner(key) != old:
                    moved["keys"].add(key)
                    moved["old"][key] = old
            moved_count = len(moved["keys"])
        loop.at(add_queue_at_ms, rebalance)

    _poisson(loop, arrivals, w["rate_per_s"], duration, publish)
    loop.run(duration + 60_000)
    hottest = 1 / sum(1 / k ** w["zipf_s"] for k in range(1, w["keys"] + 1))
    return {
        "name": name,
        "published": len(published),
        "completed": len(latencies),
        "done_per_s": round(len(latencies) / (loop.now / 1000), 1) if loop.now else 0.0,
        "busiest_consumer_utilisation": round(max(s["busy_ms"] for s in workers) / duration, 3),
        "out_of_order": out_of_order["n"],
        "keys_moved": moved_count,
        "hottest_key_share": round(hottest, 4),
        "latency_ms": _pct(latencies),
    }


# ---------------------------------------------------------------------------
# 4. back-pressure
# ---------------------------------------------------------------------------
BACKPRESSURE_WORKLOAD = {"rate_per_s": 3_000, "duration_s": 10, "message_bytes": 4_096, "consumers": 2,
                         "consumer_ms": 2.0, "prefetch": 50, "node_memory_mb": 64, "watermark": 0.4,
                         "max_length": 5_000, "retry_ms": 100, "restart_after_ms": 2_000}


def backpressure_run(mode: str, seed: int = 5) -> dict[str, Any]:
    """``mode``: ``none``, ``memory alarm``, ``reject-publish`` or ``drop-head``."""
    w = BACKPRESSURE_WORKLOAD
    loop = Loop()
    rng = random.Random(seed + 100)  # service times and failures
    arrivals = random.Random(seed)  # the same arrivals for every configuration of a table
    ram = w["node_memory_mb"] * 1024 * 1024
    broker = Broker(loop.clock, memory_high_watermark_bytes=int(ram * w["watermark"]) if mode == "memory alarm"
                    else None)
    args = {}
    if mode in ("reject-publish", "drop-head"):
        args = {"x-max-length": w["max_length"], "x-overflow": mode}
    broker.declare_queue("telemetry", arguments=args)
    body = b"x" * w["message_bytes"]
    duration = w["duration_s"] * 1000
    first_sent: dict[str, float] = {}
    processed: set[str] = set()
    latencies: list[float] = []
    outbox: deque[str] = deque()
    st = {"waiting": False, "refused": 0, "blocked_ms": 0.0, "blocked_since": None, "peak": 0, "crashes": 0,
          "pub": None}

    def connect() -> None:
        ch = broker.channel()
        ch.confirm_select()
        st["pub"] = ch

    def pump() -> None:
        """Send from the head of the outbox until the broker pushes back."""
        if st["waiting"]:
            return
        while outbox:
            if not broker.alive:
                return
            try:
                # One shared 4 KB body: memory accounting is real, the simulation's own memory is not.
                r = st["pub"].basic_publish("", "telemetry", body, Properties(message_id=outbox[0]))
            except ConnectionBlocked:
                st["refused"] += 1
                st["waiting"] = True
                st["blocked_since"] = loop.now
                return  # resumed by the alarm listener
            if r.confirm == "nack":
                st["refused"] += 1
                st["waiting"] = True
                st["blocked_since"] = loop.now
                loop.after(w["retry_ms"], resume)
                return
            outbox.popleft()
            st["peak"] = max(st["peak"], broker.memory_used())
            if mode == "none" and broker.memory_used() > ram:
                oom()
                return

    def resume() -> None:
        st["waiting"] = False
        if st["blocked_since"] is not None:
            st["blocked_ms"] += loop.now - st["blocked_since"]
            st["blocked_since"] = None
        pump()

    broker.alarm_listeners.append(lambda on: None if on else loop.after(0, resume))

    def publish(i: int) -> None:
        mid = f"m{i}"
        first_sent[mid] = loop.now
        outbox.append(mid)
        pump()

    def oom() -> None:
        st["crashes"] += 1
        st["blocked_since"] = loop.now  # nothing can be sent until the node is back
        broker.crash()  # out of memory: every transient message in RAM is gone
        loop.after(w["restart_after_ms"], restart)

    def restart() -> None:
        broker.restart()
        broker.declare_queue("telemetry", arguments=args)
        connect()
        start_consumers()
        resume()

    def start_consumers() -> None:
        for k in range(w["consumers"]):
            ch = broker.channel()
            ch.basic_qos(w["prefetch"])
            c = {"buffer": deque(), "busy": False, "ch": ch}

            def start(c=c) -> None:
                if c["busy"] or not c["buffer"] or not c["ch"].open:
                    return
                c["busy"] = True
                loop.after(rng.expovariate(1 / w["consumer_ms"]), finish, c, c["buffer"].popleft())

            def finish(c, d) -> None:
                c["busy"] = False
                if not c["ch"].open:
                    return
                mid = d.properties.message_id
                if mid not in processed:
                    processed.add(mid)
                    latencies.append(loop.now - first_sent[mid])
                c["ch"].basic_ack(d.delivery_tag)
                start(c)

            def on_delivery(d, c=c, start=start) -> None:
                c["buffer"].append(d)
                start(c)

            ch.basic_consume("telemetry", f"c{k}", on_delivery=on_delivery)

    connect()
    start_consumers()
    _poisson(loop, arrivals, w["rate_per_s"], duration, publish)
    loop.run(duration + 60_000)
    lost = sum(1 for mid in first_sent if mid not in processed)
    return {
        "mode": mode,
        "published": len(first_sent),
        "delivered": len(processed),
        "lost": lost,
        "refused": st["refused"],
        "publisher_blocked_s": round(st["blocked_ms"] / 1000, 2),
        "peak_memory_mb": round(st["peak"] / 1024 / 1024, 1),
        "oom_crashes": st["crashes"],
        "latency_ms": _pct(latencies),
    }


# ---------------------------------------------------------------------------
def run_all() -> dict[str, Any]:
    """Every table, as written to ``load_simulation.json``."""
    return {
        "workloads": {"prefetch": PREFETCH_WORKLOAD, "crash": {k: v for k, v in CRASH_WORKLOAD.items()},
                      "replicated": REPLICATED_WORKLOAD, "partitioning": PARTITION_WORKLOAD,
                      "backpressure": BACKPRESSURE_WORKLOAD},
        "prefetch": [prefetch_run(p) for p in (1, 10, 50, 0)],
        "crash": [
            crash_run("transient queue and messages, no confirms", False, False, False),
            crash_run("durable + persistent, no confirms", True, True, False),
            crash_run("durable + persistent + confirms", True, True, True),
        ],
        "replicated": [
            replicated_run("quorum queue (3 nodes, Raft-like)", lambda c: QuorumQueue(c)),
            replicated_run("mirrored, promote when-synced", lambda c: MirroredQueue(c, promote="when-synced")),
            replicated_run("mirrored, promote always", lambda c: MirroredQueue(c, promote="always")),
        ],
        "partitioning": [
            partition_run("1 queue, 1 consumer, retry in place", 1, hashed=False, on_failure="retry"),
            partition_run("1 queue, 8 competing consumers, requeue", 1, consumers_per_queue=8, hashed=False),
            partition_run("hash, 8 queues, nack + requeue", 8),
            partition_run("hash, 8 queues, retry in place", 8, on_failure="retry"),
            partition_run("hash, 16 queues, retry in place", 16, on_failure="retry"),
            partition_run("hash, 4 queues, retry in place", 4, on_failure="retry"),
            partition_run("hash, 4 -> 5 queues at 5 s, switch", 4, on_failure="retry", add_queue_at_ms=5_000),
            partition_run("hash, 4 -> 5 queues at 5 s, drain first", 4, on_failure="retry", add_queue_at_ms=5_000,
                          drain_moved=True),
        ],
        "backpressure": [backpressure_run(m) for m in ("none", "memory alarm", "reject-publish", "drop-head")],
    }
