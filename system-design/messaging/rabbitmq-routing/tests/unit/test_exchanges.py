"""Unit tests for exchange types, the default exchange, alternate exchanges and mandatory.

Author: Animesh Kumar Dubey
"""

import pytest

from amqp_broker import Broker, Conflict, FakeClock, NotFound, PreconditionFailed, Properties
from amqp_broker.exchanges import HashRing, make_exchange
from amqp_broker.model import Message

pytestmark = pytest.mark.unit


def _msg(key="", headers=None):
    return Message("x", key, b"", Properties(headers=headers or {}), 1, 0)


def _broker():
    return Broker(FakeClock(0))


def test_direct_exchange_routes_exact_keys_to_every_bound_queue():
    ex = make_exchange("d", "direct")
    ex.bind("q1", "card")
    ex.bind("q2", "card")
    ex.bind("q3", "wire")
    assert ex.route(_msg("card")) == ["q1", "q2"]
    assert ex.route(_msg("cash")) == []


def test_fanout_ignores_the_routing_key():
    ex = make_exchange("f", "fanout")
    ex.bind("a", "ignored")
    ex.bind("b", "")
    assert ex.route(_msg("anything")) == ["a", "b"]


def test_headers_exchange_all_and_any():
    ex = make_exchange("h", "headers")
    ex.bind("all", "", {"x-match": "all", "format": "pdf", "region": "eu"})
    ex.bind("any", "", {"x-match": "any", "priority": "high", "sla": "gold"})
    assert ex.route(_msg(headers={"format": "pdf", "region": "eu"})) == ["all"]
    assert ex.route(_msg(headers={"format": "pdf", "region": "us"})) == []
    assert ex.route(_msg(headers={"sla": "gold"})) == ["any"]
    assert ex.route(_msg(headers={"format": "pdf", "region": "eu", "priority": "high"})) == ["all", "any"]
    with pytest.raises(PreconditionFailed):
        ex.bind("bad", "", {"x-match": "some"})


def test_consistent_hash_exchange_sends_each_key_to_one_queue_by_weight():
    ex = make_exchange("c", "x-consistent-hash")
    ex.bind("q1", "100")
    ex.bind("q2", "300")
    counts = {"q1": 0, "q2": 0}
    for i in range(4_000):
        (q,) = ex.route(_msg(f"acct-{i}"))
        counts[q] += 1
    assert 0.65 < counts["q2"] / 4_000 < 0.85  # about 3/4 of the keys for 3/4 of the points
    assert ex.route(_msg("acct-7")) == ex.route(_msg("acct-7"))
    with pytest.raises(PreconditionFailed):
        ex.bind("q3", "heavy")
    with pytest.raises(PreconditionFailed):
        ex.bind("q1", "50")  # one binding per queue
    for weight in ("0", "10001"):  # every bind sorts the ring under the broker lock
        with pytest.raises(PreconditionFailed):
            ex.bind("q3", weight)
    ex.bind("q3", "10000")


def test_consistent_hash_can_hash_a_header_instead_of_the_key():
    ex = make_exchange("c", "x-consistent-hash", hash_header="account")
    for i in range(4):
        ex.bind(f"q{i}", "50")
    a = ex.route(_msg("k1", {"account": "acct-1"}))
    b = ex.route(_msg("k2", {"account": "acct-1"}))
    assert a == b


def test_hash_ring_remove_gives_keys_back_to_the_others():
    ring = HashRing()
    for q in ("a", "b", "c"):
        ring.add(q, 50)
    before = {k: ring.owner(k) for k in map(str, range(1_000))}
    ring.remove("c")
    after = {k: ring.owner(k) for k in before}
    assert all(after[k] == before[k] for k in before if before[k] != "c")
    assert set(after.values()) == {"a", "b"}
    assert HashRing().owner("x") is None


def test_default_exchange_routes_by_queue_name():
    b = _broker()
    b.declare_queue("jobs")
    r = b.channel().basic_publish("", "jobs", "x")
    assert r.routed == ["jobs"]
    assert b.channel().basic_publish("", "nope", "x").routed == []


def test_unroutable_without_mandatory_is_dropped_and_counted():
    b = _broker()
    b.declare_exchange("t", "topic")
    r = b.channel().basic_publish("t", "nobody", "x")
    assert r.routed == [] and not r.returned
    assert b.registry.get("amqp_messages_unroutable_total").value(result="dropped") == 1


def test_mandatory_unroutable_is_returned_to_the_publisher():
    b = _broker()
    b.declare_exchange("t", "topic")
    ch = b.channel()
    r = ch.basic_publish("t", "nobody", "x", mandatory=True)
    assert r.returned and [m.body for m in ch.returns] == [b"x"]


def test_alternate_exchange_chain_stops_at_a_loop():
    b = _broker()
    b.declare_exchange("a", "direct", alternate_exchange="b")
    b.declare_exchange("b", "direct", alternate_exchange="a")
    r = b.channel().basic_publish("a", "k", "x", mandatory=True)
    assert r.routed == [] and r.returned


def test_redeclare_with_other_settings_is_a_conflict_and_same_settings_are_fine():
    b = _broker()
    b.declare_exchange("e", "topic")
    b.declare_exchange("e", "topic")
    with pytest.raises(Conflict):
        b.declare_exchange("e", "direct")
    b.declare_queue("q", arguments={"x-message-ttl": 10})
    with pytest.raises(Conflict):
        b.declare_queue("q", arguments={"x-message-ttl": 20})


def test_names_and_keys_are_text_of_at_most_255_bytes():
    b = _broker()
    b.declare_exchange("t", "topic")
    b.declare_queue("q" * 255)
    b.bind("t", "q" * 255, "k" * 255)
    assert b.channel().basic_publish("t", "k" * 255, "x").routed == ["q" * 255]
    for call in (lambda: b.declare_queue("q" * 256), lambda: b.declare_exchange("e" * 256, "topic"),
                 lambda: b.bind("t", "q" * 255, "k" * 256), lambda: b.channel().basic_publish("t", "k" * 256, "x"),
                 lambda: b.channel().basic_publish("t", "\ud800", "x"),
                 lambda: b.declare_exchange("x", "topic", alternate_exchange=["t"]),
                 lambda: b.declare_exchange("x", "x-consistent-hash", hash_header=7)):
        with pytest.raises(PreconditionFailed):
            call()


def test_reserved_names_unknown_types_and_missing_objects():
    b = _broker()
    with pytest.raises(PreconditionFailed):
        b.declare_exchange("amq.mine", "direct")
    with pytest.raises(PreconditionFailed):
        b.declare_exchange("x", "sideways")
    with pytest.raises(NotFound):
        b.bind("missing", "q", "k")
    with pytest.raises(NotFound):
        b.channel().basic_publish("missing", "k", "x")


def test_unbind_and_delete_queue_remove_bindings():
    b = _broker()
    b.declare_exchange("t", "topic")
    b.declare_queue("q")
    b.bind("t", "q", "a.*")
    assert b.unbind("t", "q", "a.*") is True
    assert b.channel().basic_publish("t", "a.b", "x").routed == []
    b.bind("t", "q", "a.*")
    b.delete_queue("q")
    assert b.channel().basic_publish("t", "a.b", "x").routed == []
