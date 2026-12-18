"""Unit tests for routing: round robin, hash mod N, consistent hashing and fixed slots.

Author: Animesh Kumar Dubey
"""

import pytest

from scaling.routing import (ConsistentHashRing, ModuloRouter, RoundRobin, SlotRouter, moved_share,
                             stable_hash)

pytestmark = pytest.mark.unit

KEYS = [f"p{i:06d}" for i in range(20_000)]
NODES = ["n0", "n1", "n2", "n3"]


def test_stable_hash_is_a_fixed_64_bit_value():
    assert stable_hash("p000001") == stable_hash("p000001")
    assert 0 <= stable_hash("x") < 2**64
    assert stable_hash("abc") == 0x900150983CD24FB0  # first 8 bytes of md5("abc")


def test_round_robin_ignores_the_key():
    rr = RoundRobin(NODES)
    assert [rr.route("same") for _ in range(5)] == ["n0", "n1", "n2", "n3", "n0"]
    rr.remove_node("n1")
    assert "n1" not in {rr.route() for _ in range(6)}


def test_consistent_hashing_moves_about_one_fifth_when_a_fifth_node_joins():
    ring = ConsistentHashRing(NODES, vnodes=128)
    before = {k: ring.route(k) for k in KEYS}
    ring.add_node("n4")
    after = {k: ring.route(k) for k in KEYS}
    assert 0.15 < moved_share(before, after) < 0.26
    assert all(after[k] == "n4" for k in KEYS if before[k] != after[k])  # only to the new node
    with pytest.raises(ValueError):
        ring.add_node("n4")


def test_ring_successors_and_removal():
    ring = ConsistentHashRing(NODES, vnodes=16)
    succ = ring.successors("p1", 3)
    assert succ[0] == ring.route("p1") and len(set(succ)) == 3
    owner = ring.route("p1")
    ring.remove_node(owner)
    assert ring.route("p1") == succ[1]
    assert len(ring.successors("p1", 10)) == 3
    with pytest.raises(ValueError):
        ConsistentHashRing(NODES, vnodes=0)
    with pytest.raises(LookupError):
        ConsistentHashRing([]).route("x")


def test_slots_move_whole_slots_and_end_balanced():
    router = SlotRouter(NODES, slots=1024)
    assert [router.owned(n) for n in NODES] == [256] * 4
    before = {k: router.route(k) for k in KEYS}
    moved = router.add_node("n4")
    assert len(moved) == 1024 // 5
    assert all(router.table[s] == "n4" for s in moved)
    assert sorted(router.owned(n) for n in router.nodes) == [204, 205, 205, 205, 205]
    after = {k: router.route(k) for k in KEYS}
    assert 0.17 < moved_share(before, after) < 0.23
    with pytest.raises(ValueError):
        SlotRouter(NODES, slots=2)


def test_modulo_router_basics():
    router = ModuloRouter(NODES)
    assert router.route("k") == NODES[stable_hash("k") % 4]
    router.remove_node("n3")
    assert router.route("k") in NODES[:3]
    assert moved_share({}, {}) == 0.0
