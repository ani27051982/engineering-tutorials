"""Unit tests for consistent hashing across cache nodes.

Author: Animesh Kumar Dubey
"""

import pytest

from caching import HashRing, LRUCache, ShardedCache
from caching.sharded import ModuloRouter, load_by_node, moved_fraction

pytestmark = pytest.mark.unit

KEYS = [f"k{i}" for i in range(5_000)]


def test_ring_routes_deterministically_and_wraps():
    ring = HashRing(["a", "b", "c"], vnodes=50)
    assert ring.node_for("k1") == HashRing(["c", "b", "a"], vnodes=50).node_for("k1")
    assert set(load_by_node(KEYS, ring)) == {"a", "b", "c"}
    with pytest.raises(LookupError):
        HashRing().node_for("k")


def test_adding_a_node_moves_about_one_in_n_keys_ring_vs_modulo():
    four = ["n0", "n1", "n2", "n3"]
    five = [*four, "n4"]
    ring_moved = moved_fraction(KEYS, HashRing(four), HashRing(five))
    mod_moved = moved_fraction(KEYS, ModuloRouter(four), ModuloRouter(five))
    assert 0.12 < ring_moved < 0.30  # ideal 1/5 = 0.20
    assert mod_moved > 0.75  # ideal 4/5 = 0.80


def test_removing_a_node_moves_only_its_own_keys():
    before = HashRing(["n0", "n1", "n2", "n3"])
    after = HashRing(["n0", "n1", "n2", "n3"])
    after.remove_node("n2")
    for key in KEYS:
        if before.node_for(key) != "n2":
            assert after.node_for(key) == before.node_for(key)


def test_sharded_cache_node_failure_loses_only_that_nodes_entries():
    cache = ShardedCache(["n0", "n1", "n2", "n3"], capacity_per_node=10_000)
    for key in KEYS:
        cache.put(key, key)
    owner = {k: cache.node_for(k) for k in KEYS}
    lost = cache.fail_node("n1")
    assert lost == sum(1 for n in owner.values() if n == "n1")
    misses = [k for k in KEYS if cache.get(k) is None]
    assert set(misses) == {k for k, n in owner.items() if n == "n1"}
    assert len(cache) == len(KEYS) - lost and cache.failed == ["n1"]


def test_adding_a_node_drops_the_entries_that_moved_and_keeps_the_others():
    cache = ShardedCache(["n0", "n1"], capacity_per_node=10_000)
    for key in KEYS:
        cache.put(key, key)
    before = {k: cache.node_for(k) for k in KEYS}
    cache.add_node("n2")
    moved = {k for k in KEYS if cache.node_for(k) != before[k]}
    assert moved and len(cache) == len(KEYS) - len(moved)
    for key in KEYS:
        assert cache.delete(key) is (key not in moved)


def test_sharded_cache_stats_sum_over_nodes_and_add_node():
    cache = ShardedCache(["n0", "n1"], 100, factory=LRUCache)
    cache.put("a", 1)
    cache.get("a")
    cache.get("b")
    assert (cache.stats.hits, cache.stats.misses) == (1, 1)
    cache.add_node("n2")
    assert len(cache.shards) == 3
    with pytest.raises(ValueError):
        cache.add_node("n2")
