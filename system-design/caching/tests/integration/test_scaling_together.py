"""Integration: cache-aside over a sharded cache, a node crash, and TinyLFU in the same repository.

Author: Animesh Kumar Dubey
"""

import pytest

from caching import CacheAsideRepository, FakeDatabase, ShardedCache, TinyLFUCache
from caching.workload import zipf_trace

pytestmark = pytest.mark.integration


def test_node_crash_sends_only_that_nodes_keys_to_the_database():
    keys = [f"k{i}" for i in range(2_000)]
    db = FakeDatabase({k: k.upper() for k in keys})
    cache = ShardedCache(["n0", "n1", "n2", "n3"], capacity_per_node=1_000)
    repo = CacheAsideRepository(db, cache)
    for k in keys:
        repo.get(k)
    assert db.reads == 2_000
    owners = {k: cache.node_for(k) for k in keys}
    cache.fail_node("n2")
    for k in keys:
        assert repo.get(k) == k.upper()
    lost = sum(1 for n in owners.values() if n == "n2")
    assert db.reads == 2_000 + lost  # one reload per key of the lost node, nothing else
    assert 300 < lost < 700  # about a quarter
    for k in keys:
        repo.get(k)
    assert db.reads == 2_000 + lost  # warm again


def test_sharded_tinylfu_nodes_work_as_a_cache_aside_backend():
    trace = zipf_trace(20_000, 2_000, 0.9, seed=2)
    db = FakeDatabase({k: 1 for k in set(trace)})
    cache = ShardedCache(["a", "b"], capacity_per_node=100, factory=TinyLFUCache)
    repo = CacheAsideRepository(db, cache)
    for k in trace:
        repo.get(k)
    assert cache.stats.hits + cache.stats.misses == len(trace)
    assert db.reads == cache.stats.misses
    assert cache.stats.hits / len(trace) > 0.3
