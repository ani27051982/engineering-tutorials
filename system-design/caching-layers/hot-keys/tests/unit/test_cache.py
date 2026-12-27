"""Unit tests for the cache building blocks: node load, entries, replicas, near cache, coalescing, origin.

Author: Animesh Kumar Dubey
"""

import pytest

from hotkeys.cache import CacheShard, Entry, KeyRateLimiter, NearCache, Origin, ShardLoad, SingleFlight

pytestmark = pytest.mark.unit


def test_shard_load_queues_then_sheds_beyond_the_queue_bound():
    load = ShardLoad(1_000, max_queue_ms=5)  # 1 ms per operation
    waits = [load.admit(0) for _ in range(8)]
    assert waits[:6] == [1, 2, 3, 4, 5, 6]  # the sixth waited 5 ms, the most allowed
    assert waits[6:] == [None, None] and load.rejected == 2 and load.ops == 6 and load.offered == 8
    assert load.admit(100) == 1  # the queue drained
    with pytest.raises(ValueError):
        ShardLoad(0)


def test_entries_expire_and_set_if_newer_keeps_the_higher_version():
    shard = CacheShard("s", 1_000)
    shard.set("k", "v3", 3, 0, 100)
    assert not shard.set("k", "v2", 2, 1, 100)  # a late, older update is ignored
    assert shard.get("k", 50).version == 3
    assert shard.set("k", "v2", 2, 1, 100, if_newer=False) and shard.get("k", 50).version == 2
    assert shard.get("k", 200) is None and "k" not in shard.store


def test_incr_is_atomic_on_the_node():
    shard = CacheShard("s", 1_000)
    assert [shard.incr("c", 1, 0) for _ in range(3)] == [1, 2, 3]
    shard.delete("c", 0)
    assert shard.get("c", 0) is None


def test_a_full_node_evicts_the_least_recently_used_entry_and_never_a_counter():
    shard = CacheShard("s", 1_000, max_entries=2, max_counters=1)
    shard.incr("likes", 1, 0)
    for key in ("a", "b"):
        shard.set(key, "v", 1, 0, 1e9)
    assert shard.get("a", 1).value == "v"  # a is now the most recently used
    shard.set("c", "v", 1, 1, 1e9)
    assert shard.get("b", 2) is None and shard.get("a", 2) and shard.get("c", 2)
    assert shard.incr("more-likes", 1, 2) is None  # full: a new counter is refused, not the old one dropped
    assert shard.incr("likes", 1, 1e12) == 2


def test_replica_follows_a_delete_after_its_lag():
    shard = CacheShard("s", 1_000)
    shard.set("k", "v1", 1, 0, 1e9)
    replica = shard.add_replica(lag_ms=20, now_ms=0)
    shard.delete("k", 10)
    assert replica.get("k", 29).version == 1 and replica.get("k", 30) is None


def test_replica_nobody_reads_does_not_pile_up_writes():
    shard = CacheShard("s", 1_000)
    replica = shard.add_replica(lag_ms=20, now_ms=0)
    for t in range(1_000):
        shard.set("k", "v", t, t, 1e9)
    assert len(replica._pending) == 20  # one write a millisecond, one lag of them


def test_replica_starts_as_a_snapshot_and_applies_writes_after_its_lag():
    shard = CacheShard("s", 1_000)
    shard.set("k", "v1", 1, 0, 1e9)
    replica = shard.add_replica(lag_ms=20, now_ms=0)
    assert replica.get("k", 0).version == 1 and replica.name == "s-r1"
    shard.set("k", "v2", 2, 10, 1e9)
    assert replica.get("k", 29).version == 1  # 19 ms after the write: old
    assert replica.get("k", 30).version == 2


def test_replica_ignores_an_older_version_that_arrives_late():
    shard = CacheShard("s", 1_000)
    replica = shard.add_replica(lag_ms=5, now_ms=0)
    replica.ship("k", Entry("v3", 3, 1e9), 0, True)
    replica.ship("k", Entry("v2", 2, 1e9), 1, True)  # reordered on the way
    assert replica.get("k", 10).version == 3


def test_near_cache_ttl_and_lru():
    near = NearCache(ttl_ms=100, max_entries=2)
    near.put("a", "va", 1, 0)
    near.put("b", "vb", 1, 0)
    assert near.get("a", 50).value == "va"  # a is now most recently used
    near.put("c", "vc", 1, 0)  # evicts b
    assert near.get("b", 50) is None and len(near) == 2
    assert near.get("a", 100) is None  # expired
    near.invalidate("c")
    assert len(near) == 0 and near.hits == 1 and near.misses == 2


def test_near_cache_entry_is_readable_only_when_its_fetch_has_finished():
    near = NearCache(ttl_ms=100)
    near.put("k", "v1", 1, 0, ready_at=7)
    assert near.get("k", 6.9) is None and near.get("k", 7).version == 1
    near.put("k", "v2", 2, 10, ready_at=60)  # queued for long
    near.put("k", "v2", 2, 11, ready_at=20)  # finishes first
    near.put("k", "v2", 2, 12, ready_at=90)
    assert near.get("k", 19).version == 1 and near.get("k", 20).version == 2
    assert near.get("k", 119).version == 2 and near.get("k", 120) is None  # the TTL runs from 20
    near.put("k", "v3", 3, 200, ready_at=210)
    near.put("k", "v2", 2, 201, ready_at=205)  # an old copy answers faster: it must not push out the newer value
    assert near.get("k", 206) is None and near.get("k", 210).version == 3
    near.put("k", "v3", 3, 200, ready_at=210)
    near.invalidate("k")
    assert near.get("k", 211) is None


def test_single_flight_joins_only_while_the_fetch_is_in_flight():
    sf = SingleFlight()
    assert sf.join("k", 0) is None
    sf.start("k", 5, "result")
    assert sf.join("k", 4) == (5, "result") and sf.coalesced == 1
    assert sf.join("k", 5) is None


def test_origin_versions_and_staleness():
    origin = Origin()
    assert origin.read("k") == ("k:v1", 1)
    assert origin.write("k", 100) == ("k:v2", 2)
    origin.write("k", 250)
    assert origin.staleness_ms("k", 3, 300) == 0
    assert origin.staleness_ms("k", 2, 300) == 50  # v3 was written at 250
    assert origin.staleness_ms("k", 1, 300) == 200  # v2 was written at 100
    assert origin.staleness_ms("other", 1, 300) == 0


def test_rate_limiter_is_per_client_and_key():
    rl = KeyRateLimiter(rate_per_s=10, burst=2)
    assert [rl.allow("a", "k", 0) for _ in range(3)] == [True, True, False]
    assert rl.allow("b", "k", 0) and rl.allow("a", "other", 0)  # other buckets are untouched
    assert rl.allow("a", "k", 100)  # 100 ms at 10/s refills one token
    assert rl.limited == 1
