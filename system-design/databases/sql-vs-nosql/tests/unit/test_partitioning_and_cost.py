"""Unit tests for the cost model, the hash ring and the router.

Author: Animesh Kumar Dubey
"""

import pytest

from sqlnosql.cost import READ_MS, REQUEST_MS, RTT_MS, TXN_FACTOR, WRITE_MS, Cost
from sqlnosql.examples import fresh
from sqlnosql.partitioning import (HashRing, Router, WriteLimiter, mod_moved_share, moved_share, node_names,
                                   stable_hash)

pytestmark = pytest.mark.unit


def test_cost_latency_counts_serial_waits_and_work():
    c = Cost("m", "op")
    c.trip()
    c.trip(4, parallel=True)  # four requests sent together wait once
    c.read("k", 10)
    c.write("k", 2)
    assert (c.round_trips, c.serial) == (5, 2)
    assert c.latency_ms() == round(2 * RTT_MS + 5 * REQUEST_MS + 10 * READ_MS + 2 * WRITE_MS, 3)
    c.txn = True
    assert c.node_work_ms() == pytest.approx(5 * REQUEST_MS + 10 * READ_MS + 2 * WRITE_MS * TXN_FACTOR)
    assert c.touched == {"k": [10, 2]}
    assert set(c.view()) == {"round_trips", "reads", "writes", "two_phase_write", "scatter", "model_latency_ms"}


def test_stable_hash_is_fixed_across_processes():
    # Python's hash() of a str changes per process; the router must not depend on it.
    assert stable_hash("u:u0001") == 0x8590F4BF8E00704F  # BLAKE2b, 8 bytes, big-endian
    assert stable_hash("a") != stable_hash("b")


def test_ring_spreads_keys_and_rebalances_little():
    keys = [f"u:{i}" for i in range(4_000)]
    ring = HashRing(node_names(4))
    per = {}
    for k in keys:
        per[ring.owner(k)] = per.get(ring.owner(k), 0) + 1
    assert set(per) == set(node_names(4)) and max(per.values()) / (len(keys) / 4) < 1.35
    bigger = ring.with_node("node-04")
    share = moved_share(keys, ring, bigger)
    assert 0.12 < share < 0.30  # about 1/5 moves to the new node
    assert all(bigger.owner(k) == "node-04" for k in keys if ring.owner(k) != bigger.owner(k))
    assert mod_moved_share(keys, 4, 5) > 0.7  # hash mod N moves most keys


def test_ring_needs_a_node():
    with pytest.raises(ValueError):
        HashRing([])


def test_router_single_key_operation_stays_on_one_node():
    r = Router(16)
    c = Cost("m", "op")
    c.trip()
    c.read("u:u0001", 5)
    routed = r.route(c)
    assert list(routed.per_node) == [r.node("u:u0001")] and not routed.cross_shard
    assert routed.per_node[r.node("u:u0001")] == [1.0, 5, 0]


def test_router_scatter_reaches_every_node():
    r = Router(4)
    c = Cost("m", "op", scatter=True)
    c.trip()
    c.read("pr:p1", 3)
    routed = r.route(c)
    assert set(routed.per_node) == set(node_names(4)) and routed.cross_shard
    assert all(w[0] == 1.0 for w in routed.per_node.values())


def test_router_writes_on_two_nodes_need_a_distributed_commit():
    r = Router(16)
    a, b = "u:u0001", next(f"pr:p{i}" for i in range(100) if r.node(f"pr:p{i}") != r.node("u:u0001"))
    c = Cost("m", "op")
    c.trip()
    c.write(a)
    c.write(b)
    routed = r.route(c)
    assert routed.distributed_commit and routed.extra_serial == 1
    assert routed.per_node[r.node(a)][0] == 2.0  # its request plus the commit message


def test_router_replicated_table_reads_locally_but_writes_everywhere():
    r = Router(4, replicated=("pr:",))
    c = Cost("m", "op")
    c.trip()
    c.read("u:u0001")
    c.read("pr:p1", 4)
    routed = r.route(c)
    assert list(routed.per_node) == [r.node("u:u0001")]
    w = Cost("m", "op")
    w.trip()
    w.write("pr:p1")
    assert len(r.route(w).per_node) == 4


def test_router_keeps_reviews_on_their_products_node():
    r = Router(16)
    assert all(r.node(f"rv:p{i:04d}") == r.node(f"pr:p{i:04d}") for i in range(120))
    s = fresh("sql")
    for pid in ("p0000", "p0001", "p0058"):  # a product page is one node, as in ShardedSql
        assert not r.route(s.product_page(pid)[1]).cross_shard


def test_write_limiter_counts_two_units_for_a_transactional_write():
    def cost(txn):
        c = Cost("wide", "op", txn=txn)
        c.write("DAY#1")
        return c
    limiter = WriteLimiter(10)
    assert sum(limiter.admit(i, cost(True)) for i in range(20)) == 5
    assert sum(limiter.admit(1_000 + i, cost(False)) for i in range(20)) == 10  # a new second, plain writes


def test_write_limiter_refuses_the_whole_operation_and_counts_none_of_it():
    limiter = WriteLimiter(2)
    a, both = Cost("wide", "op"), Cost("wide", "op")
    a.write("hot", 2)
    both.write("hot")
    both.write("cold", 2)
    assert limiter.admit(0, a) and not limiter.admit(1, both)
    cold = Cost("wide", "op")
    cold.write("cold", 2)
    assert limiter.admit(2, cold)  # the refused operation took nothing from the other key
