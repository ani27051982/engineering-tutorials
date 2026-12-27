"""Named regressions: each test is a bug this lesson's broker had (or a classic broker bug), fixed.

The name says the bug. If one of these fails, the bug is back.

Author: Animesh Kumar Dubey
"""

import pytest

from amqp_broker import Broker, ChannelClosed, FakeClock, PreconditionFailed, Properties
from amqp_broker.exchanges import HashRing, stable_hash
from amqp_broker.model import PERSISTENT
from amqp_broker.replication import MirroredQueue, QuorumQueue

pytestmark = pytest.mark.regression

PERSIST = Properties(delivery_mode=PERSISTENT)


def _broker(fsync_ms: float = 0, **kw) -> tuple[Broker, FakeClock]:
    clock = FakeClock(0)
    return Broker(clock, fsync_interval_ms=fsync_ms, **kw), clock


def test_bug_confirm_sent_before_fsync_let_a_crash_lose_a_confirmed_message():
    b, clock = _broker(fsync_ms=50)
    b.declare_queue("q", durable=True)
    ch = b.channel()
    ch.confirm_select()
    assert ch.basic_publish("", "q", "m1", PERSIST).confirm == "pending"
    b.crash()
    b.restart()
    assert ch.confirms == []  # never confirmed, so the publisher knows to resend
    assert b.queue_stats("q")["ready"] == 0
    ch2 = b.channel()
    ch2.confirm_select()
    ch2.basic_publish("", "q", "m2", PERSIST)
    clock.advance(50)
    b.tick()
    assert ch2.confirms == [(1, "ack")]
    b.crash()
    assert b.restart() == 1  # confirmed means on disk


def test_bug_dead_lettering_before_the_fsync_confirmed_a_message_that_was_not_on_disk():
    for leave in ("reject", "expire", "drop-head"):
        b, clock = _broker(fsync_ms=50)
        b.declare_queue("dead", durable=True)
        args = {"x-dead-letter-exchange": "", "x-dead-letter-routing-key": "dead"}
        if leave == "drop-head":
            args["x-max-length"] = 1
        b.declare_queue("q", durable=True, arguments=args)
        ch = b.channel()
        ch.confirm_select()
        assert ch.basic_publish("", "q", "m1", Properties(PERSISTENT, expiration_ms=5)).confirm == "pending"
        if leave == "reject":
            ch.basic_reject(ch.basic_get("q").delivery_tag, requeue=False)
        elif leave == "expire":
            clock.advance(5)
            b.tick()
        else:
            ch.basic_publish("", "q", "m2")
        assert b.queue_stats("dead")["ready"] == 1, leave
        assert (1, "ack") not in ch.confirms, leave  # the dead letter is only in the write buffer
        clock.advance(50)
        b.tick()
        assert (1, "ack") in ch.confirms, leave
        b.crash()
        b.restart()
        assert b.queue_stats("dead")["ready"] == 1, leave


def test_bug_deleting_a_queue_left_its_publishers_waiting_for_a_confirm_and_the_alarm_on():
    b, _ = _broker(fsync_ms=50, memory_high_watermark_bytes=10)
    b.declare_queue("q", durable=True)
    ch = b.channel()
    ch.confirm_select()
    assert ch.basic_publish("", "q", "x" * 20, PERSIST).confirm == "pending"
    assert b.alarm
    b.delete_queue("q")
    assert ch.confirms == [(1, "ack")] and not b.alarm


def test_bug_transient_message_was_treated_as_safe_because_it_was_confirmed():
    b, _ = _broker()
    b.declare_queue("q", durable=True)
    ch = b.channel()
    ch.confirm_select()
    assert ch.basic_publish("", "q", "transient").confirm == "ack"  # confirmed at once: it never goes to disk
    b.crash()
    assert b.restart() == 0  # a confirm only promises what the message's delivery mode promises


def test_bug_nack_requeue_put_the_message_at_the_tail_instead_of_its_place():
    b, _ = _broker()
    b.declare_queue("q")
    ch = b.channel()
    for i in range(4):
        ch.basic_publish("", "q", f"m{i}")
    first = ch.basic_get("q")
    ch.basic_nack(first.delivery_tag, requeue=True)
    bodies = [ch.basic_get("q").body for _ in range(4)]
    assert bodies == [b"m0", b"m1", b"m2", b"m3"]


def test_bug_per_message_ttl_expired_from_the_middle_of_the_queue():
    """RabbitMQ classic queues expire only at the head; the model must show that, not hide it."""
    b, clock = _broker()
    b.declare_exchange("dlx", "fanout")
    b.declare_queue("dead")
    b.bind("dlx", "dead")
    b.declare_queue("q", arguments={"x-dead-letter-exchange": "dlx"})
    ch = b.channel()
    ch.basic_publish("", "q", "long")  # no TTL, at the head
    ch.basic_publish("", "q", "short", Properties(expiration_ms=100))
    clock.advance(500)
    b.tick()
    assert b.queue_stats("q")["ready"] == 2 and b.queue_stats("dead")["ready"] == 0
    ch.basic_ack(ch.basic_get("q").delivery_tag)  # the head moves on
    assert ch.basic_get("q") is None  # and the expired one is dead-lettered, not delivered
    assert ch.basic_get("dead").body == b"short"


def test_bug_requeued_message_got_a_fresh_ttl():
    b, clock = _broker()
    b.declare_queue("q", arguments={"x-message-ttl": 1_000})
    ch = b.channel()
    ch.basic_publish("", "q", "m")
    clock.advance(900)
    d = ch.basic_get("q")
    ch.basic_nack(d.delivery_tag, requeue=True)
    clock.advance(200)  # 1,100 ms after publish
    assert ch.basic_get("q") is None


def test_bug_dead_letter_to_the_default_exchange_was_dropped():
    b, _ = _broker()
    b.declare_queue("parking")
    b.declare_queue("work", arguments={"x-dead-letter-exchange": "", "x-dead-letter-routing-key": "parking"})
    ch = b.channel()
    ch.basic_publish("", "work", "job")
    ch.basic_reject(ch.basic_get("work").delivery_tag, requeue=False)
    d = ch.basic_get("parking")
    assert d is not None and d.properties.headers["x-death"][0]["reason"] == "rejected"


def test_bug_ttl_only_dead_letter_cycle_looped_forever():
    b, clock = _broker()
    b.declare_queue("a", arguments={"x-message-ttl": 10, "x-dead-letter-exchange": "",
                                    "x-dead-letter-routing-key": "b"})
    b.declare_queue("b", arguments={"x-message-ttl": 10, "x-dead-letter-exchange": "",
                                    "x-dead-letter-routing-key": "a"})
    b.channel().basic_publish("", "a", "loop")
    for _ in range(10):
        clock.advance(10)
        b.tick()
    assert b.queue_stats("a")["ready"] + b.queue_stats("b")["ready"] == 0
    dropped = b.registry.get("amqp_messages_dropped_total")
    assert dropped.value(queue="a", reason="dead_letter_cycle") == 1


def test_bug_retry_loop_with_a_rejection_was_mistaken_for_a_cycle():
    """work -> (reject) -> retry -> (TTL) -> work is a legitimate loop: a consumer rejected it."""
    b, clock = _broker()
    b.declare_queue("work", arguments={"x-dead-letter-exchange": "", "x-dead-letter-routing-key": "retry"})
    b.declare_queue("retry", arguments={"x-message-ttl": 100, "x-dead-letter-exchange": "",
                                        "x-dead-letter-routing-key": "work"})
    ch = b.channel()
    ch.basic_publish("", "work", "job")
    for attempt in range(1, 4):
        d = ch.basic_get("work")
        assert d is not None, attempt
        ch.basic_reject(d.delivery_tag, requeue=False)
        clock.advance(100)
        b.tick()
    d = ch.basic_get("work")
    deaths = {(x["queue"], x["reason"]): x["count"] for x in d.properties.headers["x-death"]}
    assert deaths == {("work", "rejected"): 3, ("retry", "expired"): 3}


def test_bug_ttl_only_cycle_after_an_earlier_rejection_looped_forever():
    """The rejection must lie inside the round: one that happened before the cycle began says nothing about it."""
    b, clock = _broker()
    b.declare_queue("work", arguments={"x-dead-letter-exchange": "", "x-dead-letter-routing-key": "a"})
    b.declare_queue("a", arguments={"x-message-ttl": 10, "x-dead-letter-exchange": "",
                                    "x-dead-letter-routing-key": "b"})
    b.declare_queue("b", arguments={"x-message-ttl": 10, "x-dead-letter-exchange": "",
                                    "x-dead-letter-routing-key": "a"})
    ch = b.channel()
    ch.basic_publish("", "work", "job")
    ch.basic_reject(ch.basic_get("work").delivery_tag, requeue=False)
    for _ in range(10):
        clock.advance(10)
        b.tick()
    assert b.queue_stats("a")["ready"] + b.queue_stats("b")["ready"] == 0
    assert b.registry.get("amqp_messages_dropped_total").value(queue="a", reason="dead_letter_cycle") == 1


def test_bug_a_bad_x_death_header_lost_the_message_and_every_other_one_that_expired_with_it():
    b, clock = _broker()
    b.declare_queue("dead")
    b.declare_queue("q", arguments={"x-message-ttl": 10, "x-dead-letter-exchange": "",
                                    "x-dead-letter-routing-key": "dead"})
    ch = b.channel()
    with pytest.raises(PreconditionFailed):  # refused at the door: the broker reads this header later
        ch.basic_publish("", "q", "bad", Properties(headers={"x-death": "abc"}))
    for i in range(3):
        ch.basic_publish("", "q", f"good{i}")
    clock.advance(10)
    b.tick()
    assert b.queue_stats("dead")["ready"] == 3
    copied = ch.basic_get("dead").properties  # what the broker wrote may be sent again, as when parking
    assert ch.basic_publish("", "dead", "parked", copied).routed == ["dead"]


def test_bug_x_death_count_was_not_incremented_and_entries_piled_up():
    b, clock = _broker()
    b.declare_queue("work", arguments={"x-dead-letter-exchange": "", "x-dead-letter-routing-key": "retry"})
    b.declare_queue("retry", arguments={"x-message-ttl": 1, "x-dead-letter-exchange": "",
                                        "x-dead-letter-routing-key": "work"})
    ch = b.channel()
    ch.basic_publish("", "work", "job")
    for _ in range(5):
        ch.basic_reject(ch.basic_get("work").delivery_tag, requeue=False)
        clock.advance(1)
        b.tick()
    headers = ch.basic_get("work").properties.headers
    assert len(headers["x-death"]) == 2  # one entry per (queue, reason), not one per death
    assert headers["x-death"][0]["count"] == 5 and headers["x-death"][0]["queue"] == "retry"  # most recent first
    assert headers["x-first-death-queue"] == "work" and headers["x-last-death-queue"] == "retry"


def test_bug_per_message_expiration_was_carried_into_the_dead_letter_queue():
    b, clock = _broker()
    b.declare_queue("parking")
    b.declare_queue("q", arguments={"x-dead-letter-exchange": "", "x-dead-letter-routing-key": "parking"})
    ch = b.channel()
    ch.basic_publish("", "q", "m", Properties(expiration_ms=50))
    clock.advance(50)
    b.tick()
    d = ch.basic_get("parking")  # it would have expired again at once if the 50 ms TTL came along
    assert d.properties.expiration_ms is None
    assert d.properties.headers["x-death"][0]["original-expiration"] == 50


def test_bug_poison_message_was_redelivered_forever_without_a_delivery_limit():
    b, _ = _broker()
    b.declare_exchange("dlx", "fanout")
    b.declare_queue("poison")
    b.bind("dlx", "poison")
    b.declare_queue("q", arguments={"x-delivery-limit": 2, "x-dead-letter-exchange": "dlx"})
    ch = b.channel()
    ch.basic_publish("", "q", "bad")
    deliveries = 0
    while (d := ch.basic_get("q")) is not None:
        deliveries += 1
        ch.basic_nack(d.delivery_tag, requeue=True)
    assert deliveries == 3
    assert ch.basic_get("poison").properties.headers["x-death"][0]["reason"] == "delivery_limit"


def test_bug_mandatory_message_was_returned_although_the_alternate_exchange_routed_it():
    b, _ = _broker()
    b.declare_exchange("ae", "fanout")
    b.declare_queue("unrouted")
    b.bind("ae", "unrouted")
    b.declare_exchange("t", "topic", alternate_exchange="ae")
    ch = b.channel()
    r = ch.basic_publish("t", "nobody.listens", "m", mandatory=True)
    assert r.routed == ["unrouted"] and r.via_alternate and not r.returned and ch.returns == []


def test_bug_one_full_queue_with_reject_publish_still_got_a_positive_confirm():
    b, _ = _broker()
    b.declare_exchange("fan", "fanout")
    b.declare_queue("roomy")
    b.declare_queue("full", arguments={"x-max-length": 1, "x-overflow": "reject-publish"})
    b.bind("fan", "roomy")
    b.bind("fan", "full")
    ch = b.channel()
    ch.confirm_select()
    assert ch.basic_publish("fan", "", "m1").confirm == "ack"
    r = ch.basic_publish("fan", "", "m2")
    assert r.confirm == "nack" and r.rejected_by == ["full"] and r.routed == ["roomy"]
    assert ch.confirms == [(1, "ack"), (2, "nack")]


def test_bug_nack_was_overtaken_by_a_flush_ack_for_the_same_publish():
    b, _ = _broker(fsync_ms=0)
    b.declare_exchange("fan", "fanout")
    b.declare_queue("disk", durable=True)
    b.declare_queue("full", durable=True, arguments={"x-max-length": 0, "x-overflow": "reject-publish"})
    b.bind("fan", "disk")
    b.bind("fan", "full")
    ch = b.channel()
    ch.confirm_select()
    assert ch.basic_publish("fan", "", "m", PERSIST).confirm == "nack"
    assert ch.confirms == [(1, "nack")]  # exactly one confirm, and it is the nack


def test_bug_auto_ack_lost_the_messages_a_consumer_held_when_it_died():
    b, _ = _broker()
    b.declare_queue("auto")
    b.declare_queue("manual")
    pub = b.channel()
    for i in range(5):
        pub.basic_publish("", "auto", f"a{i}")
        pub.basic_publish("", "manual", f"m{i}")
    c1, c2 = b.channel(), b.channel()
    c1.basic_consume("auto", auto_ack=True)
    c2.basic_qos(10)
    c2.basic_consume("manual")
    c1.close()
    c2.close()  # both consumers die before processing anything
    assert b.queue_stats("auto")["ready"] == 0  # auto-ack: gone on send
    assert b.queue_stats("manual")["ready"] == 5
    d = pub.basic_get("manual")
    assert d.body == b"m0" and d.redelivered


def test_bug_multiple_ack_with_tag_zero_acked_nothing():
    b, _ = _broker()
    b.declare_queue("q")
    ch = b.channel()
    for i in range(3):
        ch.basic_publish("", "q", f"m{i}")
        ch.basic_get("q")
    ch.basic_ack(0, multiple=True)
    assert b.queue_stats("q")["unacked"] == 0 and ch.unacked == {}


def test_bug_prefetch_zero_meant_zero_messages_instead_of_unlimited():
    b, _ = _broker()
    b.declare_queue("q")
    ch = b.channel()
    for i in range(100):
        ch.basic_publish("", "q", f"m{i}")
    ch.basic_qos(0)
    c = ch.basic_consume("q")
    assert len(c.inbox) == 100


def test_bug_recovered_message_was_not_marked_redelivered():
    b, _ = _broker()
    b.declare_queue("q", durable=True)
    ch = b.channel()
    ch.basic_publish("", "q", "seen", PERSIST)
    ch.basic_publish("", "q", "unseen", PERSIST)
    ch.basic_get("q")  # delivered, never acked
    b.crash()
    assert b.restart() == 2
    ch = b.channel()
    first, second = ch.basic_get("q"), ch.basic_get("q")
    assert (first.body, first.redelivered) == (b"seen", True)
    assert (second.body, second.redelivered) == (b"unseen", False)


def test_bug_ack_of_a_deleted_queue_changed_the_new_queue_of_the_same_name():
    b, _ = _broker()
    b.declare_queue("q")
    ch = b.channel()
    for body in ("old1", "old2"):
        ch.basic_publish("", "q", body)
    first, second = ch.basic_get("q"), ch.basic_get("q")
    b.delete_queue("q")
    b.declare_queue("q")
    ch.basic_ack(first.delivery_tag)
    ch.basic_nack(second.delivery_tag, requeue=True)
    stats = b.queue_stats("q")
    assert (stats["ready"], stats["unacked"], b.memory_used()) == (0, 0, 0)


def test_bug_ack_on_a_channel_that_died_in_the_crash_deleted_the_recovered_message():
    b, _ = _broker()
    b.declare_queue("q", durable=True)
    ch = b.channel()
    ch.basic_publish("", "q", "m", PERSIST)
    tag = ch.basic_get("q").delivery_tag
    b.crash()
    assert b.restart() == 1
    for call in (lambda: ch.basic_ack(tag), lambda: ch.basic_nack(tag), lambda: ch.basic_get("q"),
                 lambda: ch.basic_consume("q"), lambda: ch.basic_publish("", "q", "x")):
        with pytest.raises(ChannelClosed):
            call()
    assert b.queue_stats("q")["ready"] == 1 and b.queue_stats("q")["unacked"] == 0
    b.crash()
    assert b.restart() == 1


def test_bug_requeued_messages_passed_x_max_length():
    b, _ = _broker()
    b.declare_queue("q", arguments={"x-max-length": 3})
    ch = b.channel()
    for i in range(3):
        ch.basic_publish("", "q", f"a{i}")
        ch.basic_get("q")
    for i in range(3):
        ch.basic_publish("", "q", f"b{i}")
    ch.basic_nack(0, multiple=True)
    assert [e.message.body for e in b.queues["q"].ready()] == [b"b0", b"b1", b"b2"]  # the oldest went


def test_bug_two_full_queues_that_dead_letter_to_each_other_passed_x_max_length():
    """Dropping a1 pushed b1 out of the other queue and back into the place just made for a2."""
    b, _ = _broker()
    for name, other in (("a", "b"), ("b", "a")):
        b.declare_queue(name, arguments={"x-max-length": 1, "x-dead-letter-exchange": "",
                                         "x-dead-letter-routing-key": other})
    ch = b.channel()
    for queue, body in (("a", "a1"), ("b", "b1"), ("a", "a2")):
        ch.basic_publish("", queue, body)
    assert [[e.message.body for e in b.queues[q].ready()] for q in "ab"] == [[b"a2"], [b"a1"]]


def test_bug_dead_letter_that_no_queue_took_was_not_counted_as_dropped():
    b, _ = _broker()
    b.declare_exchange("dlx", "direct")
    b.declare_queue("full", arguments={"x-max-length": 0, "x-overflow": "reject-publish"})
    b.declare_queue("q", arguments={"x-dead-letter-exchange": "dlx", "x-dead-letter-routing-key": "dead"})
    ch = b.channel()
    for _ in range(2):
        ch.basic_publish("", "q", "m")
        ch.basic_reject(ch.basic_get("q").delivery_tag, requeue=False)
        b.bind("dlx", "full", "dead")  # the first dead letter finds no queue, the second a full one
    dropped = b.registry.get("amqp_messages_dropped_total")
    assert dropped.value(queue="q", reason="dead_letter_unroutable") == 1
    assert dropped.value(queue="q", reason="dead_letter_refused") == 1


def test_bug_removing_one_of_two_bindings_with_the_same_key_stopped_the_routing():
    for kind in ("direct", "topic"):
        b, _ = _broker()
        b.declare_exchange("e", kind)
        b.declare_queue("q")
        b.bind("e", "q", "k")
        b.bind("e", "q", "k", {"note": "second"})
        assert b.unbind("e", "q", "k", {"note": "second"})
        assert b.channel().basic_publish("e", "k", "m").routed == ["q"]
        assert b.unbind("e", "q", "k")
        assert b.channel().basic_publish("e", "k", "m").routed == []


def test_bug_a_second_scrape_emptied_the_queue_gauges_under_the_first():
    b, _ = _broker()
    for name in ("a", "b"):
        b.declare_queue(name)
    b.registry.expose()
    seen = []

    class Spy(dict):
        def values(self):
            for q in super().values():  # a scrape that prints while another one refreshes
                seen.append(len(b.g_ready.expose()))
                yield q

    b.queues = Spy(b.queues)
    b.registry.expose()
    assert set(seen) == {4}  # HELP, TYPE and one line per queue, at every moment


def test_bug_electing_a_lagging_follower_lost_committed_messages():
    def run(rule: str) -> int:
        clock = FakeClock(0)
        q = QuorumQueue(clock, lag_ms={"B": 1_000}, vote_rule=rule)
        for i in range(10):
            q.publish(f"m{i}")
            clock.advance(10)
            q.tick()
        sent = q.confirmed()
        q.crash("A")
        clock.advance(600)
        q.tick()
        clock.advance(10)
        q.tick()
        return len(set(sent) - set(q.ready_ids()))

    assert run("up_to_date") == 0
    assert run("any") > 0  # "first live node" picks B, which lacks committed entries


def test_bug_quorum_queue_confirmed_a_message_twice_after_a_leader_change():
    clock = FakeClock(0)
    q = QuorumQueue(clock)
    for i in range(5):
        q.publish(f"m{i}")
    q.tick()
    q.crash("A")
    clock.advance(600)
    q.tick()
    clock.advance(10)
    q.tick()
    q.restart("A")
    q.tick()
    q.publish("m5")
    q.tick()
    assert q.confirmed() == [f"m{i}" for i in range(6)]


def test_bug_mirrored_queue_promoted_an_unsynchronised_mirror_and_lost_confirmed_messages():
    def run(promote: str) -> tuple[int, bool]:
        clock = FakeClock(0)
        q = MirroredQueue(clock, promote=promote)
        for i in range(5):
            q.publish(f"m{i}")  # confirmed: every mirror holds it
        confirmed = q.confirmed()
        q.crash("B")
        q.restart("B")  # back empty and unsynchronised (manual sync)
        q.crash("C")
        q.crash("A")
        clock.advance(600)
        q.tick()
        available_without_a = q.available()
        q.restart("A")  # the synchronised node comes back with its disk
        q.tick()
        return len(set(confirmed) - set(q.ready_ids())), available_without_a

    assert run("always") == (5, True)  # stayed available, and every confirmed message is gone
    assert run("when-synced") == (0, False)  # unavailable until A returns, then nothing is lost


def test_bug_a_mirror_that_missed_messages_was_still_taken_for_synchronised():
    """B dies first and comes back first: even ``when-synced`` lost what was confirmed after B had died."""
    clock = FakeClock(0)
    q = MirroredQueue(clock, promote="when-synced")
    q.publish("m0")
    q.crash("B")
    q.publish("m1")
    q.crash("C")
    q.crash("A")
    clock.advance(1_000)
    q.tick()
    q.restart("B")
    q.tick()
    assert not q.available()  # B does not know m1
    q.restart("A")
    assert q.leader == "A" and q.ready_ids() == ["m0", "m1"] == q.confirmed()
    # The same after a promotion: B leads on, and the old leader A is the one that missed something.
    q = MirroredQueue(clock, promote="when-synced")
    q.crash("A")
    clock.advance(1_000)
    q.tick()
    assert q.leader == "B"
    q.publish("m2")
    q.crash("C")
    q.crash("B")
    q.restart("A")
    assert not q.available()
    q.restart("B")
    assert q.ready_ids() == ["m2"]


def test_bug_modulo_partitioning_moved_most_keys_when_a_queue_was_added():
    keys = [f"acct-{i}" for i in range(10_000)]
    ring4, ring5 = HashRing(), HashRing()
    for i in range(4):
        ring4.add(f"q{i}", 100)
        ring5.add(f"q{i}", 100)
    ring5.add("q4", 100)
    ring_moved = sum(ring4.owner(k) != ring5.owner(k) for k in keys) / len(keys)
    mod_moved = sum(stable_hash(k) % 4 != stable_hash(k) % 5 for k in keys) / len(keys)
    assert 0.12 < ring_moved < 0.30  # about 1/5
    assert mod_moved > 0.75  # about 4/5


def test_bug_consistent_hash_routing_depended_on_bind_order():
    a, b = HashRing(), HashRing()
    for q in ("q0", "q1", "q2"):
        a.add(q, 50)
    for q in ("q2", "q0", "q1"):
        b.add(q, 50)
    assert all(a.owner(f"k{i}") == b.owner(f"k{i}") for i in range(2_000))
