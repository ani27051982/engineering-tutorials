"""Unit tests for the sharded timeline cache: routing, bounds, expiry, rebalancing, node loss.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import FakeClock, HashRing, HotTimelineCache, ShardedTimelineCache
from newsfeed.timeline_cache import ENTRY_BYTES, TIMELINE_OVERHEAD_BYTES, stable_hash

pytestmark = pytest.mark.unit

USERS = [f"user{i}" for i in range(2_000)]


def test_stable_hash_is_the_same_in_every_process():
    # Fixed value: Python's own hash() is salted per process and would differ.
    assert stable_hash("ana") == 0x25190115385A1A3C
    assert stable_hash("ana") != stable_hash("bo")


def test_ring_spreads_users_evenly_and_moves_about_one_in_n_on_add():
    ring = HashRing([f"n{i}" for i in range(4)], vnodes=64)
    before = {u: ring.owner(u) for u in USERS}
    counts = {}
    for owner in before.values():
        counts[owner] = counts.get(owner, 0) + 1
    assert max(counts.values()) / (len(USERS) / 4) < 1.3  # within 30% of a perfect split
    ring.add("n4")
    moved = sum(1 for u in USERS if ring.owner(u) != before[u])
    assert 0.12 < moved / len(USERS) < 0.28  # ideal 1/5
    assert all(ring.owner(u) == "n4" for u in USERS if ring.owner(u) != before[u])  # only to the new node


def test_ring_remove_sends_only_that_nodes_keys_elsewhere():
    ring = HashRing(["a", "b", "c"])
    before = {u: ring.owner(u) for u in USERS}
    ring.remove("b")
    assert all(ring.owner(u) == before[u] for u in USERS if before[u] != "b")
    assert "b" not in {ring.owner(u) for u in USERS}


def test_insert_only_into_existing_timelines_and_is_idempotent():
    cache = ShardedTimelineCache(2, max_len=5, clock=FakeClock())
    assert cache.insert("ana", (1, 1)) is False  # no timeline: fan-out skips inactive users
    assert cache.stats.skipped == 1 and cache.get("ana") is None
    cache.put("ana", [])
    assert cache.insert("ana", (1, 1)) and cache.insert("ana", (1, 1))
    assert cache.get("ana") == [(1, 1)]
    assert cache.stats.writes == 1 and cache.stats.duplicates == 1


def test_timeline_is_trimmed_to_max_len_and_out_of_order_inserts_stay_sorted():
    cache = ShardedTimelineCache(1, max_len=3, clock=FakeClock())
    cache.put("bo", [])
    for k in [(10, 1), (30, 3), (20, 2), (40, 4)]:
        cache.insert("bo", k)
    assert cache.get("bo") == [(40, 4), (30, 3), (20, 2)]
    cache.insert("bo", (5, 0))  # older than everything kept: trimmed at once
    assert cache.get("bo") == [(40, 4), (30, 3), (20, 2)]
    assert cache.stats.trimmed == 2
    assert cache.get("bo", limit=2, as_of=35) == [(30, 3), (20, 2)]


def test_timelines_expire_after_ttl_without_reads_and_reads_keep_them_alive():
    clock = FakeClock()
    cache = ShardedTimelineCache(2, ttl_ms=1_000, clock=clock)
    cache.put("active", [])
    cache.put("idle", [])
    clock.advance(900)
    assert cache.get("active") == []  # a read refreshes the last-read time
    clock.advance(200)
    assert cache.has("active") and not cache.has("idle")
    assert cache.stats.expired == 1
    assert cache.insert("idle", (1, 1)) is False  # no writes to an expired timeline


def test_add_shard_moves_timelines_with_their_data():
    cache = ShardedTimelineCache(4, clock=FakeClock())
    for u in USERS[:400]:
        cache.put(u, [(1, 1)])
    moved = cache.add_shard("timeline-4")
    assert 40 < moved < 120  # about 1/5 of 400
    assert all(cache.get(u) == [(1, 1)] for u in USERS[:400])  # nobody misses after a planned rebalance
    assert cache.stats.misses == 0 and len(cache.shards["timeline-4"].timelines) == moved


def test_failed_shard_loses_its_timelines_and_users_miss_on_the_survivors():
    cache = ShardedTimelineCache(4, clock=FakeClock())
    for u in USERS[:400]:
        cache.put(u, [(1, 1)])
    victims = [u for u in USERS[:400] if cache.shard_for(u).name == "timeline-3"]
    lost = cache.fail_shard("timeline-3")
    assert lost == len(victims) > 0
    assert all(cache.get(u) is None for u in victims)
    assert all(cache.get(u) == [(1, 1)] for u in USERS[:400] if u not in victims)
    assert all(cache.shard_for(u).name != "timeline-3" for u in victims)


def test_memory_estimate_and_remove():
    cache = ShardedTimelineCache(2, clock=FakeClock())
    cache.put("a", [(1, 1), (2, 2), (3, 3)])
    cache.put("b", [(1, 1)])
    assert cache.memory_bytes() == 4 * ENTRY_BYTES + 2 * TIMELINE_OVERHEAD_BYTES
    assert cache.remove("a", lambda k: k[1] != 2) == 1
    assert cache.remove_post("a", (3, 3)) and not cache.remove_post("a", (3, 3))
    assert cache.get("a") == [(1, 1)] and cache.stats.removed == 2


def test_hot_timeline_cache_serves_from_memory_until_ttl():
    clock = FakeClock()
    hot = HotTimelineCache(ttl_ms=100, depth=5, clock=clock)
    loads = []

    def load(depth):
        loads.append(depth)
        return [f"v{len(loads)}"]

    assert hot.get("star", load) == ["v1"]
    clock.advance(99)
    assert hot.get("star", load) == ["v1"] and hot.hits == 1
    clock.advance(1)
    assert hot.get("star", load) == ["v2"] and loads == [5, 5]


def test_sweep_frees_expired_timelines_that_nobody_touches_again():
    clock = FakeClock()
    cache = ShardedTimelineCache(2, ttl_ms=1_000, clock=clock)
    for u in USERS[:300]:
        cache.put(u, [(1, 1)])
    clock.advance(600)
    cache.get(USERS[0])  # still active
    clock.advance(600)
    assert cache.sweep(limit=100) == 100 and cache.timelines() == 200  # bounded work per call
    assert cache.sweep(limit=1_000) == 199 and cache.sweep() == 0
    assert cache.has(USERS[0]) and cache.timelines() == 1 and cache.stats.expired == 299


def test_new_timelines_pay_for_freeing_the_expired_ones():
    clock = FakeClock()
    cache = ShardedTimelineCache(4, ttl_ms=1_000, clock=clock)
    for i in range(1_000):
        clock.advance(100)
        cache.put(f"visitor{i}", [])  # reads the feed once and never comes back
    assert cache.timelines() <= 11  # those of the last second, not all 1,000


def test_sweep_still_finds_the_oldest_first_after_a_rebalance():
    clock = FakeClock()
    cache = ShardedTimelineCache(3, ttl_ms=10_000, clock=clock)
    for u in USERS[:300]:
        clock.advance(10)
        cache.put(u, [])
    moved = cache.add_shard("timeline-new")
    times = list(cache.shards["timeline-new"].last_read.values())
    assert moved > 10 and times == sorted(times)


def test_truncated_tells_whether_older_posts_may_exist_and_moves_with_the_timeline():
    cache = ShardedTimelineCache(1, max_len=2, clock=FakeClock())
    for u in USERS[:50]:
        cache.put(u, [])
        cache.insert(u, (1, 1))
        assert not cache.truncated(u)
        cache.insert(u, (2, 2))
        assert cache.truncated(u)  # full: whoever filled it may have had more
        cache.remove_post(u, (2, 2))
        assert cache.truncated(u)  # and it stays so when the timeline shrinks again
    assert cache.add_shard("timeline-1") > 0
    assert all(cache.truncated(u) for u in USERS[:50])
    cache.put(USERS[0], [(3, 3)])
    assert not cache.truncated(USERS[0])
    cache.evict(USERS[1])
    assert not cache.truncated(USERS[1]) and not cache.truncated("nobody")


def test_the_memo_of_routes_is_bounded(monkeypatch):
    monkeypatch.setattr("newsfeed.timeline_cache.ROUTE_MEMO_MAX", 50)
    cache = ShardedTimelineCache(4, clock=FakeClock())
    owners = [cache.shard_for(u).name for u in USERS[:500]]
    assert len(cache._route) <= 50
    assert owners == [cache.shard_for(u).name for u in USERS[:500]]


def test_hot_copy_tells_how_late_a_new_post_will_be():
    clock = FakeClock()
    hot = HotTimelineCache(ttl_ms=100, depth=5, clock=clock)
    assert hot.stale_for_ms("star") == 0
    hot.get("star", lambda depth: [])
    clock.advance(30)
    assert hot.stale_for_ms("star") == 70
    clock.advance(500)
    assert hot.stale_for_ms("star") == 0


def test_room_made_by_deletes_is_not_filled_with_posts_older_than_the_trimmed_ones():
    cache = ShardedTimelineCache(1, max_len=2, clock=FakeClock())
    cache.put("bo", [])
    for key in [(20, 2), (30, 3), (40, 4)]:
        cache.insert("bo", key)  # (20, 2) is trimmed
    cache.remove_post("bo", (30, 3))
    cache.insert("bo", (10, 1))  # a backfill: showing it without (20, 2) would be a gap
    assert cache.get("bo") == [(40, 4)] and cache.truncated("bo")
    cache.insert("bo", (35, 5))  # a delayed push of a newer post still belongs in
    assert cache.get("bo") == [(40, 4), (35, 5)]
