"""Unit tests for queue behaviour: TTL, max-length overflow, priorities, dead-lettering, arguments.

Author: Animesh Kumar Dubey
"""

import pytest

from amqp_broker import Broker, FakeClock, PreconditionFailed, Properties

pytestmark = pytest.mark.unit


def _setup(**queue_args):
    clock = FakeClock(0)
    b = Broker(clock)
    b.declare_exchange("dlx", "fanout")
    b.declare_queue("dead")
    b.bind("dlx", "dead")
    b.declare_queue("q", arguments={"x-dead-letter-exchange": "dlx", **queue_args})
    return b, clock, b.channel()


def _bodies(ch, queue):
    out = []
    while (d := ch.basic_get(queue, auto_ack=True)) is not None:
        out.append(d.body.decode())
    return out


def test_queue_ttl_expires_and_dead_letters_with_reason_expired():
    b, clock, ch = _setup(**{"x-message-ttl": 1_000})
    ch.basic_publish("", "q", "old")
    clock.advance(600)
    ch.basic_publish("", "q", "new")
    clock.advance(400)
    b.tick()
    assert _bodies(ch, "q") == ["new"]
    d = ch.basic_get("dead")
    assert d.body == b"old" and d.properties.headers["x-death"][0]["reason"] == "expired"


def test_message_ttl_shorter_than_queue_ttl_wins():
    b, clock, ch = _setup(**{"x-message-ttl": 10_000})
    ch.basic_publish("", "q", "m", Properties(expiration_ms=100))
    clock.advance(100)
    b.tick()
    assert b.queue_stats("q")["ready"] == 0


def test_ttl_zero_expires_unless_a_consumer_takes_it_at_once():
    b, clock, ch = _setup(**{"x-message-ttl": 0})
    ch.basic_publish("", "q", "nobody")
    b.tick()
    assert b.queue_stats("q")["ready"] == 0
    c = b.channel()
    c.basic_qos(1)
    consumer = c.basic_consume("q")
    ch.basic_publish("", "q", "taken")
    assert [d.body for d in consumer.inbox] == [b"taken"]


def test_drop_head_drops_the_oldest_and_dead_letters_it():
    b, _, ch = _setup(**{"x-max-length": 3})
    for i in range(5):
        ch.basic_publish("", "q", f"m{i}")
    assert _bodies(ch, "q") == ["m2", "m3", "m4"]
    assert _bodies(ch, "dead") == ["m0", "m1"]


def test_reject_publish_refuses_new_messages_and_nacks_them():
    b, _, ch = _setup(**{"x-max-length": 2, "x-overflow": "reject-publish"})
    ch.confirm_select()
    results = [ch.basic_publish("", "q", f"m{i}").confirm for i in range(4)]
    assert results == ["ack", "ack", "nack", "nack"]
    assert _bodies(ch, "q") == ["m0", "m1"] and _bodies(ch, "dead") == []


def test_reject_publish_dlx_dead_letters_the_refused_message():
    b, _, ch = _setup(**{"x-max-length": 1, "x-overflow": "reject-publish-dlx"})
    ch.basic_publish("", "q", "kept")
    ch.basic_publish("", "q", "refused")
    d = ch.basic_get("dead")
    assert d.body == b"refused" and d.properties.headers["x-death"][0]["reason"] == "maxlen"


def test_max_length_counts_ready_messages_only():
    b, _, ch = _setup(**{"x-max-length": 1, "x-overflow": "reject-publish"})
    ch.basic_publish("", "q", "m0")
    ch.basic_get("q")  # unacked now, not ready
    assert ch.basic_publish("", "q", "m1").routed == ["q"]


def test_drop_head_with_priorities_drops_the_oldest_of_the_lowest_priority():
    b = Broker(FakeClock(0))
    b.declare_queue("p", arguments={"x-max-length": 2, "x-max-priority": 5})
    ch = b.channel()
    for body, prio in (("old-high", 5), ("new-low", 1), ("newest", 1)):
        ch.basic_publish("", "p", body, Properties(priority=prio))
    assert _bodies(ch, "p") == ["old-high", "newest"]


def test_max_length_zero_keeps_nothing_but_still_serves_a_consumer_with_room():
    b, _, ch = _setup(**{"x-max-length": 0})
    ch.basic_publish("", "q", "nobody")
    assert b.queue_stats("q")["ready"] == 0
    c = b.channel()
    consumer = c.basic_consume("q")
    ch.basic_publish("", "q", "taken")
    assert [d.body for d in consumer.inbox] == [b"taken"]
    assert _bodies(ch, "dead") == ["nobody"]


def test_max_length_zero_does_not_count_the_room_of_a_waiting_single_active_consumer():
    b, _, ch = _setup(**{"x-max-length": 0, "x-single-active-consumer": True})
    active, standby = b.channel(), b.channel()
    active.basic_qos(1)
    active.basic_consume("q")
    standby.basic_consume("q")
    for body in ("taken", "no room"):
        ch.basic_publish("", "q", body)
    assert b.queue_stats("q")["ready"] == 0 and _bodies(ch, "dead") == ["no room"]


def test_priorities_deliver_highest_first_and_fifo_within_a_level():
    b = Broker(FakeClock(0))
    b.declare_queue("p", arguments={"x-max-priority": 5})
    ch = b.channel()
    for body, prio in (("a", 1), ("b", 5), ("c", 9), ("d", 5), ("e", None)):
        ch.basic_publish("", "p", body, Properties(priority=prio))
    assert _bodies(ch, "p") == ["b", "c", "d", "a", "e"]  # 9 is clamped to 5 and keeps its arrival order


def test_without_x_max_priority_priorities_are_ignored():
    b = Broker(FakeClock(0))
    b.declare_queue("plain")
    ch = b.channel()
    for body, prio in (("a", 1), ("b", 9)):
        ch.basic_publish("", "plain", body, Properties(priority=prio))
    assert _bodies(ch, "plain") == ["a", "b"]


def test_dead_letter_routing_key_overrides_the_original_key():
    b = Broker(FakeClock(0))
    b.declare_exchange("dlx", "direct")
    b.declare_queue("parked")
    b.bind("dlx", "parked", "parked")
    b.declare_queue("q", arguments={"x-dead-letter-exchange": "dlx", "x-dead-letter-routing-key": "parked"})
    ch = b.channel()
    ch.basic_publish("", "q", "m")
    ch.basic_reject(ch.basic_get("q").delivery_tag, requeue=False)
    d = ch.basic_get("parked")
    death = d.properties.headers["x-death"][0]
    assert d.routing_key == "parked" and death["routing-keys"] == ["q"] and death["exchange"] == ""


def test_dead_letter_exchange_that_does_not_exist_drops_and_counts():
    b = Broker(FakeClock(0))
    b.declare_queue("q", arguments={"x-dead-letter-exchange": "ghost"})
    ch = b.channel()
    ch.basic_publish("", "q", "m")
    ch.basic_reject(ch.basic_get("q").delivery_tag, requeue=False)
    assert b.registry.get("amqp_messages_dropped_total").value(queue="q", reason="rejected") == 1


@pytest.mark.parametrize("args", [
    {"x-message-ttl": -1},
    {"x-max-length": "ten"},
    {"x-overflow": "drop-tail"},
    {"x-queue-type": "stream"},
    {"x-max-priority": 300},
    {"x-unknown": 1},
    {"x-message-ttl": 2**32},
    {"x-dead-letter-exchange": ["dlx"]},
    {"x-dead-letter-routing-key": 5},
    {"x-single-active-consumer": "false"},
])
def test_bad_queue_arguments_are_refused(args):
    with pytest.raises(PreconditionFailed):
        Broker(FakeClock(0)).declare_queue("q", arguments=args)


def test_quorum_queues_must_be_durable_and_persist_every_message():
    b = Broker(FakeClock(0))
    with pytest.raises(PreconditionFailed):
        b.declare_queue("qq", arguments={"x-queue-type": "quorum"})
    b.declare_queue("qq", durable=True, arguments={"x-queue-type": "quorum"})
    b.channel().basic_publish("", "qq", "transient body")  # delivery mode 1, still kept
    b.crash()
    assert b.restart() == 1


def test_purge_removes_ready_messages_only():
    b = Broker(FakeClock(0))
    b.declare_queue("q")
    ch = b.channel()
    for i in range(3):
        ch.basic_publish("", "q", f"m{i}")
    ch.basic_get("q")
    assert b.purge("q") == 2
    assert b.queue_stats("q")["unacked"] == 1
