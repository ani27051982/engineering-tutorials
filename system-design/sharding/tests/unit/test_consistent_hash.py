"""Unit tests for example 3, consistent hashing with virtual nodes.

Author: Animesh Kumar Dubey
"""

from collections import Counter

import pytest

from sharding import ConsistentHashRing, movement_report

pytestmark = pytest.mark.unit

KEYS = [f"user:{i}" for i in range(10_000)]


def test_every_key_maps_to_a_known_node():
    ring = ConsistentHashRing(["a", "b", "c"], vnodes=50)
    assert {ring.shard_for(k) for k in KEYS} == {"a", "b", "c"}
    assert len(ring) == 150


def test_adding_a_node_moves_about_one_over_n_plus_one():
    ring = ConsistentHashRing(["a", "b", "c", "d"], vnodes=100)
    bigger = ring.copy()
    bigger.add_node("e")
    report = movement_report(KEYS, ring, bigger)
    assert 15 < report.percent_moved < 25  # theory: 1/5 = 20%


def test_keys_only_move_to_the_new_node():
    ring = ConsistentHashRing(["a", "b", "c"], vnodes=100)
    bigger = ring.copy()
    bigger.add_node("d")
    for key in KEYS:
        if ring.shard_for(key) != bigger.shard_for(key):
            assert bigger.shard_for(key) == "d"


def test_removing_a_node_only_moves_its_own_keys():
    ring = ConsistentHashRing(["a", "b", "c", "d"], vnodes=100)
    smaller = ring.copy()
    smaller.remove_node("b")
    for key in KEYS:
        if ring.shard_for(key) != "b":
            assert smaller.shard_for(key) == ring.shard_for(key)
    assert "b" not in {smaller.shard_for(k) for k in KEYS}


def test_more_virtual_nodes_give_a_more_even_spread():
    def spread(vnodes):
        ring = ConsistentHashRing(list("abcd"), vnodes)
        counts = Counter(ring.shard_for(k) for k in KEYS)
        return max(counts.values()) - min(counts.values())

    assert spread(200) < spread(1)


def test_weight_gives_proportionally_more_keys():
    ring = ConsistentHashRing(vnodes=100)
    ring.add_node("small")
    ring.add_node("big", weight=3)
    counts = Counter(ring.shard_for(k) for k in KEYS)
    assert 2.0 < counts["big"] / counts["small"] < 4.5


def test_preference_list_gives_distinct_replica_nodes():
    ring = ConsistentHashRing(["a", "b", "c", "d"], vnodes=20)
    replicas = ring.preference_list("user:7", 3)
    assert len(set(replicas)) == 3 and replicas[0] == ring.shard_for("user:7")
    with pytest.raises(ValueError):
        ring.preference_list("user:7", 5)
    with pytest.raises(ValueError):
        ring.preference_list("user:7", 0)  # once returned every node


def test_errors():
    ring = ConsistentHashRing(["a"])
    with pytest.raises(ValueError):
        ring.add_node("a")
    with pytest.raises(KeyError):
        ring.remove_node("zz")
    with pytest.raises(LookupError):
        ConsistentHashRing().shard_for("x")
    with pytest.raises(ValueError):
        ConsistentHashRing(vnodes=0)
