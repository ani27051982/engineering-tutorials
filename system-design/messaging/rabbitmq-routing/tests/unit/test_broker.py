"""Unit tests for consumers, acks, prefetch, confirms, durability, crashes and the memory alarm.

Author: Animesh Kumar Dubey
"""

import time

import pytest

from amqp_broker import (
    PERSISTENT,
    Broker,
    BrokerDown,
    ConnectionBlocked,
    FakeClock,
    PreconditionFailed,
    Properties,
    SystemClock,
    UnknownDeliveryTag,
)

pytestmark = pytest.mark.unit

PERSIST = Properties(delivery_mode=PERSISTENT)


def _broker(**kw):
    clock = FakeClock(0)
    return Broker(clock, **kw), clock


def test_prefetch_caps_unacked_deliveries_per_consumer_and_acks_free_room():
    b, _ = _broker()
    b.declare_queue("q")
    pub = b.channel()
    for i in range(10):
        pub.basic_publish("", "q", f"m{i}")
    ch = b.channel()
    ch.basic_qos(3)
    c = ch.basic_consume("q")
    assert len(c.inbox) == 3 and b.queue_stats("q") == {**b.queue_stats("q"), "ready": 7, "unacked": 3}
    ch.basic_ack(c.inbox[1].delivery_tag, multiple=True)  # acks tags 1 and 2
    assert len(c.inbox) == 5 and b.queue_stats("q")["unacked"] == 3


def test_round_robin_between_consumers_with_room():
    b, _ = _broker()
    b.declare_queue("q")
    consumers = []
    for _ in range(2):
        ch = b.channel()
        ch.basic_qos(10)
        consumers.append(ch.basic_consume("q"))
    pub = b.channel()
    for i in range(6):
        pub.basic_publish("", "q", f"m{i}")
    assert [d.body for d in consumers[0].inbox] == [b"m0", b"m2", b"m4"]
    assert [d.body for d in consumers[1].inbox] == [b"m1", b"m3", b"m5"]


def test_single_active_consumer_gets_everything_and_the_next_takes_over():
    b, _ = _broker()
    b.declare_queue("q", arguments={"x-single-active-consumer": True})
    a, c = b.channel(), b.channel()
    a.basic_qos(100)
    c.basic_qos(100)
    first = a.basic_consume("q", "first")
    second = c.basic_consume("q", "second")
    pub = b.channel()
    for i in range(4):
        pub.basic_publish("", "q", f"m{i}")
    assert len(first.inbox) == 4 and len(second.inbox) == 0
    a.close()  # unacked go back, in order, to the next consumer
    assert [d.body for d in second.inbox] == [b"m0", b"m1", b"m2", b"m3"]
    assert all(d.redelivered for d in second.inbox)


def test_unknown_delivery_tag_and_double_ack_are_errors():
    b, _ = _broker()
    b.declare_queue("q")
    ch = b.channel()
    ch.basic_publish("", "q", "m")
    d = ch.basic_get("q")
    ch.basic_ack(d.delivery_tag)
    with pytest.raises(UnknownDeliveryTag):
        ch.basic_ack(d.delivery_tag)
    with pytest.raises(UnknownDeliveryTag):
        ch.basic_nack(99)


def test_delivery_tags_belong_to_their_channel():
    b, _ = _broker()
    b.declare_queue("q")
    one, two = b.channel(), b.channel()
    one.basic_publish("", "q", "a")
    one.basic_publish("", "q", "b")
    d1, d2 = one.basic_get("q"), two.basic_get("q")
    assert d1.delivery_tag == d2.delivery_tag == 1
    two.basic_ack(0, multiple=True)
    assert one.unacked and not two.unacked


def test_nack_multiple_requeues_in_original_order_with_redelivered_set():
    b, _ = _broker()
    b.declare_queue("q")
    ch = b.channel()
    for i in range(3):
        ch.basic_publish("", "q", f"m{i}")
    tags = [ch.basic_get("q").delivery_tag for _ in range(3)]
    ch.basic_nack(tags[-1], multiple=True, requeue=True)
    again = [ch.basic_get("q") for _ in range(3)]
    assert [d.body for d in again] == [b"m0", b"m1", b"m2"] and all(d.redelivered for d in again)


def test_cancel_keeps_unacked_messages_on_the_channel():
    b, _ = _broker()
    b.declare_queue("q")
    ch = b.channel()
    ch.basic_qos(5)
    c = ch.basic_consume("q", "c1")
    ch.basic_publish("", "q", "m")
    ch.basic_cancel("c1")
    assert b.queue_stats("q") == {**b.queue_stats("q"), "unacked": 1, "consumers": 0}
    ch.basic_ack(c.inbox[0].delivery_tag)
    assert b.queue_stats("q")["unacked"] == 0


def test_consumer_tag_must_be_unique_and_prefetch_non_negative():
    b, _ = _broker()
    b.declare_queue("q")
    ch = b.channel()
    ch.basic_consume("q", "x")
    with pytest.raises(PreconditionFailed):
        ch.basic_consume("q", "x")
    with pytest.raises(PreconditionFailed):
        ch.basic_qos(-1)


def test_confirms_wait_for_the_fsync_batch_and_come_in_order():
    b, clock = _broker(fsync_interval_ms=20)
    b.declare_queue("q", durable=True)
    ch = b.channel()
    ch.confirm_select()
    seen = []
    ch.on_confirm = lambda seq, result: seen.append((seq, result))
    for i in range(3):
        assert ch.basic_publish("", "q", f"m{i}", PERSIST).confirm == "pending"
        clock.advance(5)
    assert seen == []
    clock.advance(5)
    b.tick()
    assert seen == [(1, "ack"), (2, "ack"), (3, "ack")]
    assert b.registry.get("amqp_fsyncs_total").value() == 1


def test_message_acked_before_its_fsync_never_reaches_disk_and_confirms():
    b, clock = _broker(fsync_interval_ms=20)
    b.declare_queue("q", durable=True)
    ch = b.channel()
    ch.confirm_select()
    ch.basic_publish("", "q", "quick", PERSIST)
    ch.basic_ack(ch.basic_get("q").delivery_tag)
    assert ch.confirms == [(1, "ack")]  # nothing left to wait for
    clock.advance(20)
    b.tick()
    b.crash()
    assert b.restart() == 0


def test_crash_without_confirms_loses_unflushed_messages_the_publisher_thought_were_sent():
    """The message-loss test: no confirms means the publisher cannot know what to resend."""
    b, clock = _broker(fsync_interval_ms=50)
    b.declare_queue("orders", durable=True)
    ch = b.channel()  # no confirm_select
    for i in range(10):
        b.tick()
        assert ch.basic_publish("", "orders", f"o{i}", PERSIST).routed == ["orders"]
        clock.advance(10)
    b.crash()
    recovered = b.restart()
    assert recovered < 10  # the last batch was still in the write buffer
    survivors = []
    ch = b.channel()
    while (d := ch.basic_get("orders", auto_ack=True)) is not None:
        survivors.append(d.body.decode())
    assert survivors == [f"o{i}" for i in range(recovered)]


def test_with_confirms_the_publisher_resends_exactly_the_unconfirmed_ones():
    b, clock = _broker(fsync_interval_ms=50)
    b.declare_queue("orders", durable=True)
    ch = b.channel()
    ch.confirm_select()
    sent = {}
    for i in range(10):
        r = ch.basic_publish("", "orders", f"o{i}", PERSIST)
        sent[r.seq] = f"o{i}"
        clock.advance(10)
        b.tick()
    confirmed = {seq for seq, result in ch.confirms if result == "ack"}
    b.crash()
    b.restart()
    ch2 = b.channel()
    for seq, body in sent.items():
        if seq not in confirmed:
            ch2.basic_publish("", "orders", body, PERSIST)
    got = set()
    while (d := ch2.basic_get("orders", auto_ack=True)) is not None:
        got.add(d.body.decode())
    assert got == set(sent.values())


def test_crash_keeps_durable_topology_and_drops_transient_queues_and_messages():
    b, _ = _broker()
    b.declare_exchange("events", "topic")
    b.declare_exchange("scratch", "fanout", durable=False)
    b.declare_queue("durable", durable=True)
    b.declare_queue("transient")
    b.bind("events", "durable", "a.#")
    b.bind("events", "transient", "a.#")
    ch = b.channel()
    ch.basic_publish("events", "a.b", "persistent", PERSIST)
    ch.basic_publish("events", "a.b", "transient")
    b.crash()
    with pytest.raises(BrokerDown):
        ch.basic_publish("events", "a.b", "x")
    assert b.restart() == 1
    names = {e["name"] for e in b.overview()["exchanges"]}
    assert "events" in names and "scratch" not in names
    assert [q["name"] for q in b.overview()["queues"]] == ["durable"]
    assert b.channel().basic_publish("events", "a.c", "after").routed == ["durable"]


def test_memory_alarm_blocks_publishers_until_consumers_drain():
    b, _ = _broker(memory_high_watermark_bytes=100)
    b.declare_queue("q")
    events = []
    b.alarm_listeners.append(events.append)
    ch = b.channel()
    for _ in range(4):
        ch.basic_publish("", "q", "x" * 25)
    with pytest.raises(ConnectionBlocked):
        ch.basic_publish("", "q", "more")
    assert b.registry.get("amqp_publish_blocked_total").value() == 1
    ch.basic_get("q", auto_ack=True)
    assert events == [True, False]
    ch.basic_publish("", "q", "more")


def test_memory_counts_each_queue_copy_and_unacked_bytes():
    b, _ = _broker()
    b.declare_exchange("fan", "fanout")
    for q in ("a", "b"):
        b.declare_queue(q)
        b.bind("fan", q)
    ch = b.channel()
    ch.basic_publish("fan", "", "x" * 10)
    assert b.memory_used() == 20
    d = ch.basic_get("a")
    assert b.memory_used() == 20
    ch.basic_ack(d.delivery_tag)
    assert b.memory_used() == 10


def test_memory_counts_headers_too():
    b, _ = _broker(memory_high_watermark_bytes=1_000)
    b.declare_queue("q")
    ch = b.channel()
    ch.basic_publish("", "q", "", Properties(headers={"h": "x" * 2_000}))
    assert b.memory_used() > 2_000
    with pytest.raises(ConnectionBlocked):
        ch.basic_publish("", "q", "more")


def test_system_clock_never_goes_back_when_the_wall_clock_is_set_back(monkeypatch):
    clock = SystemClock()
    before = clock.now_ms()
    wall = time.time_ns()
    monkeypatch.setattr(time, "time_ns", lambda: wall - 3_600 * 10**9)
    assert before <= clock.now_ms() < before + 60_000
    assert abs(before - wall / 1e6) < 60_000  # and it starts at the wall clock


def test_properties_parse_validates_input():
    assert Properties.parse({"delivery_mode": 2, "priority": 3}).persistent
    for bad in ({"delivery_mode": 3}, {"priority": -1}, {"expiration_ms": "5"}, {"colour": "red"},
                {"headers": []}, [["delivery_mode", 2]], {"expiration_ms": 2**32}, {"message_id": 5},
                {"correlation_id": "x" * 256}, {"headers": {"x-death": "abc"}}, {"headers": {"x-death": [{}]}},
                {"headers": {"x-death": [{"queue": "q", "reason": "expired", "count": "1"}]}}):
        with pytest.raises(PreconditionFailed):
            Properties.parse(bad)
