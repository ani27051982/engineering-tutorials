"""Unit tests for ordering: per-queue FIFO, how requeues and competing consumers break it,
and per-key order with the consistent-hash exchange.

Author: Animesh Kumar Dubey
"""

import pytest

from amqp_broker import Broker, FakeClock
from amqp_broker.examples import ordering

pytestmark = pytest.mark.unit


def _inversions(seq):
    return sum(1 for a, b in zip(seq, seq[1:]) if b < a)


def test_one_queue_one_consumer_is_fifo():
    b = Broker(FakeClock(0))
    b.declare_queue("q")
    ch = b.channel()
    for i in range(50):
        ch.basic_publish("", "q", str(i))
    got = [int(ch.basic_get("q", auto_ack=True).body) for _ in range(50)]
    assert got == list(range(50))


def test_competing_consumers_with_a_requeue_process_out_of_order():
    b = Broker(FakeClock(0))
    b.declare_queue("q")
    pub = b.channel()
    for i in range(6):
        pub.basic_publish("", "q", str(i))
    slow, fast = b.channel(), b.channel()
    slow.basic_qos(1)
    fast.basic_qos(1)
    cs = slow.basic_consume("q")
    cf = fast.basic_consume("q")
    processed = []
    # the slow consumer fails m0 and requeues it, while the fast one keeps going
    fast_d = cf.next()
    processed.append(int(fast_d.body))
    fast.basic_ack(fast_d.delivery_tag)
    slow.basic_nack(cs.next().delivery_tag, requeue=True)
    while (d := cf.next() or cs.next()) is not None:
        processed.append(int(d.body))
        (fast if d.consumer_tag == cf.tag else slow).basic_ack(d.delivery_tag)
    assert sorted(processed) == list(range(6))
    assert _inversions(processed) > 0


def test_consistent_hash_exchange_keeps_each_key_on_one_queue_in_order():
    b = Broker(FakeClock(0))
    b.declare_exchange("acct", "x-consistent-hash")
    for i in range(4):
        b.declare_queue(f"q{i}")
        b.bind("acct", f"q{i}", "100")
    ch = b.channel()
    for n in range(200):
        ch.basic_publish("acct", f"acct-{n % 13}", f"{n % 13}:{n}")
    seen: dict[str, list[int]] = {}
    where: dict[str, set[str]] = {}
    for i in range(4):
        while (d := ch.basic_get(f"q{i}", auto_ack=True)) is not None:
            key, n = d.body.decode().split(":")
            seen.setdefault(key, []).append(int(n))
            where.setdefault(key, set()).add(f"q{i}")
    assert all(len(qs) == 1 for qs in where.values())
    assert all(ns == sorted(ns) for ns in seen.values())
    assert sum(map(len, seen.values())) == 200


def test_ordering_example_numbers():
    out = ordering()
    cc = out["competing_consumers"]
    assert cc["1 consumer, prefetch 1, m03 fails once"]["inversions"] == 0
    assert all(r["inversions"] > 0 for name, r in cc.items() if not name.startswith("1 consumer, prefetch 1"))
    add = out["add_a_queue"]
    assert add["share_consistent_hash"] < 0.3 and add["share_modulo"] > 0.7
    rb = out["rebalance"]
    assert rb["switch at once"]["inversions"] > 0 and rb["drain first"]["inversions"] == 0
    balance = [r["max_over_mean"] for r in out["ring_balance"].values()]
    assert balance[-1] < balance[0]
    assert [r["consumer"] for r in out["single_active_consumer"]] == ["c1", "c1", "c2", "c2", "c2", "c2"]
