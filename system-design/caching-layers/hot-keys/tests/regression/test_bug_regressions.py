"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import pytest

from hotkeys import CacheShard, Config, FakeClock, HotKeyDetector, HotKeyService
from hotkeys.detection import hash_pair
from hotkeys.examples import counters, rate_limiting
from hotkeys.partitioning import AdaptiveSplitter, HashRing, bounded_load_assign, copy_owner

pytestmark = pytest.mark.regression

SHARDS = [f"shard-{i:02d}" for i in range(16)]


def make(**kw):
    clock = FakeClock(0)
    return HotKeyService(clock, Config(**kw)), clock


def test_counting_only_reads_that_reach_a_shard_makes_a_mitigated_hot_key_flap():
    """Bug: the detector counted only the reads its node served. Once the near cache absorbed
    the celebrity, the node saw a few reads a second, the key "cooled", the near cache was
    switched off, the flood came back and the node shed reads until the key was detected
    again, over and over. Detection must count logical reads (sampled reports from the
    application servers), not the traffic left over after the mitigation."""
    flaps = {}
    for mode in ("shard", "logical"):
        svc, clock = make(splitting=False, coalescing=False, detect_on=mode, app_nodes=4)
        for i in range(20_000):  # 4,000 reads/s for 5 s from 4 application servers
            clock.advance(0.25)
            svc.get_item("celebrity", app=i % 4)
        flaps[mode] = (svc.became_hot["celebrity"], svc.stats["overloaded"])
    assert flaps["logical"][0] == 1  # detected once, near-cached from then on
    assert flaps["shard"][0] >= 2 and flaps["shard"][1] > 2 * flaps["logical"][1]


def test_sketch_and_ring_hashes_must_not_use_pythons_randomised_hash():
    """Bug: the sketch hashed with Python's hash(), which is salted per process (PYTHONHASHSEED).
    Every run put keys in other columns and on other nodes, so the goldens and the docs
    images changed on every run. BLAKE2b with a fixed seed is stable; these values are pinned."""
    assert hash_pair("celebrity", 0) == (2657411478292945153, 14526916710909889601)
    ring = HashRing(SHARDS, 64)
    assert ring.owner("celebrity") == "shard-07" and ring.owner("item-00042") == "shard-09"


def test_reordered_copy_update_without_a_version_guard_leaves_an_old_value():
    """Bug: copy updates were plain SETs. Two quick writes (v2, v3) whose updates arrived in the
    other order at one copy left that copy at v2 until its TTL, while the others said v3.
    A copy must only move forward: set-if-newer on the version."""
    for guard, kept in ((False, 2), (True, 3)):
        shard = CacheShard("s", 1_000)
        shard.set("celebrity#3", "celebrity:v3", 3, 0, 5_000, if_newer=guard)
        shard.set("celebrity#3", "celebrity:v2", 2, 1, 5_000, if_newer=guard)
        assert shard.get("celebrity#3", 2).version == kept


def test_random_copy_reads_without_a_session_version_go_back_in_time():
    """Bug: a user saw their edit, refreshed, and saw the old text: the refresh hit another copy
    whose update had been shed. Reads that must be monotonic carry the highest version the
    session has seen (min_version); a copy below it is skipped for the origin and repaired."""
    def versions(session):
        svc, clock = make(near_cache=False, repair_retries=0, seed=2)
        svc.splitter.update("celebrity", 1_200, 0)
        for _ in range(40):
            clock.advance(1)
            svc.get_item("celebrity")
        victim = svc.shards[copy_owner(svc.ring, "celebrity", 2, 4)]
        victim.load.busy_until = clock.now_ms() + 1_000
        svc.put_item("celebrity")
        victim.load.busy_until = 0
        seen, high = [], 0
        for _ in range(30):
            clock.advance(5)
            v = svc.get_item("celebrity", min_version=high if session else 0).version
            seen.append(v)
            high = max(high, v)
        return seen

    plain = versions(False)
    assert any(later < earlier for earlier, later in zip(plain, plain[1:]))
    assert set(versions(True)) == {2}


def test_resplitting_without_hysteresis_flaps_on_a_noisy_rate():
    """Bug: the copy count was recomputed from every estimate. A key whose rate wobbled around a
    copy boundary was split and merged every 100 ms. Each change leaves copies behind that the
    next write has to delete, and a copy that comes back after that starts cold. Grow at once,
    shrink only below half and after a hold time."""
    rates = [1_450, 1_550] * 20
    flappy = AdaptiveSplitter(1_000, target=0.3, hysteresis=False)
    steady = AdaptiveSplitter(1_000, target=0.3, hysteresis=True)
    for i, rate in enumerate(rates):
        flappy.update("k", rate, i * 100)
        steady.update("k", rate, i * 100)
    assert flappy.changes["k"] == len(rates) and steady.changes["k"] == 2


def test_cache_update_shed_by_an_overloaded_node_must_be_retried():
    """Bug: when the node holding a key shed the cache update of a write (it was overloaded by
    the very hot key being written), the old value stayed for the whole cache TTL (10 min).
    The update is retried with jittered exponential backoff, writing the origin's current
    version; without retries the stale value survives."""
    for retries, version in ((0, 1), (5, 2)):
        svc, clock = make(near_cache=False, splitting=False, repair_retries=retries)
        svc.get_item("item-1")
        svc.shards[svc.owner("item-1")].load.busy_until = clock.now_ms() + 100
        svc.put_item("item-1")
        clock.advance(2_000)
        svc.get_item("item-2")
        clock.advance(10)
        assert svc.get_item("item-1").version == version


def test_writes_while_split_must_drop_the_unsplit_entry_or_a_merge_serves_stale_data():
    """Bug: while a key was split, writes updated only key#0..key#N-1. When the heat fell and the
    key merged back to one copy, reads went to the plain key again, which still held the value
    from before the split. Writes during a split delete the plain entry."""
    svc, clock = make(near_cache=False, split_hysteresis=False)
    svc.get_item("celebrity")  # the plain entry, version 1
    svc.splitter.update("celebrity", 1_200, 0)
    clock.advance(10)
    svc.put_item("celebrity")
    svc.splitter.update("celebrity", 0, 20)  # merged back to one copy
    clock.advance(20)
    assert svc.splitter.copies("celebrity") == 1 and svc.get_item("celebrity").version == 2


def test_likes_must_not_expire_with_the_cache_ttl():
    """Bug: a sub-counter was stored with the cache TTL (10 min), renewed by each like. The likes
    exist nowhere else, so a post with one like a minute lost most of them for good: every
    sub-counter that got no like for 10 minutes started again at 0. Counters have no TTL."""
    svc, clock = make()
    for _ in range(300):
        clock.advance(60_000)
        assert svc.like("post")[0] == "ok"
    assert svc.likes("post")["likes"] == 300


def test_copies_left_over_from_a_larger_split_must_not_serve_an_old_value():
    """Bug: a write updated only the copies in use. The copies of a larger split stay on their
    nodes for 5 s, so a key that merged, was written and split again within that time served the
    value from before the write, with no overload anywhere. A write deletes them."""
    for merged_rate in (0, 700):  # back to one copy, and to three
        svc, clock = make(near_cache=False)
        svc.splitter.update("celebrity", 3_000, 0)
        for _ in range(100):  # ten warm copies at version 1
            clock.advance(1)
            svc.get_item("celebrity")
        clock.set(2_100)  # the hold time is over
        assert svc.splitter.update("celebrity", merged_rate, 2_100) < 10
        svc.put_item("celebrity")
        clock.advance(100)
        assert svc.splitter.update("celebrity", 3_000, 2_200) == 10
        versions = set()
        for _ in range(100):
            clock.advance(1)
            versions.add(svc.get_item("celebrity").version)
        assert versions == {2}


def test_repair_after_a_merge_must_not_leave_a_copy_for_the_long_ttl():
    """Bug: the retry of a shed copy update landed after the key had merged to one copy and stored
    key#i with the TTL of an unsplit key (10 min). Later writes did not reach it, so when the key
    turned hot again a minute later that copy served the old version. A retry deletes an entry
    that is no longer in use."""
    svc, clock = make(near_cache=False)
    svc.splitter.update("celebrity", 1_200, 0)
    node = svc.shards[copy_owner(svc.ring, "celebrity", 2, 4)]
    node.load.busy_until = 100
    assert svc.put_item("celebrity").copies_failed == ["celebrity#2"]
    svc.splitter.update("celebrity", 0, 3_000)  # merged before the retry runs
    clock.advance(3_001)
    svc.get_item("item-1")  # any request runs due repairs
    assert svc.stats["repairs_done"] == 1 and "celebrity#2" not in node.store


def test_replicas_must_follow_the_delete_of_the_unsplit_entry():
    """Bug: a write to a split key deleted the unsplit entry on the primary only. Its read replicas
    kept the value from before the split and served it after the merge."""
    svc, clock = make(near_cache=False, coalescing=False)
    svc.get_item("celebrity")
    shard = svc.shards[svc.owner("celebrity")]
    replicas = [shard.add_replica(20, 0) for _ in range(3)]
    svc.splitter.update("celebrity", 1_200, 0)
    svc.put_item("celebrity")
    svc.splitter.update("celebrity", 0, 3_000)
    clock.advance(3_000)
    assert [r.get("celebrity", clock.now_ms()) for r in replicas] == [None] * 3
    assert {svc.get_item("celebrity").version for _ in range(20)} == {2}


def test_reads_of_made_up_keys_must_not_grow_memory_without_end():
    """Bug: a node dropped an expired entry only when the same key was read again and had no size
    limit, so anybody could fill the server's memory with GET /items/<random>."""
    svc, clock = make(max_entries=50, shards=4)
    for i in range(2_000):
        clock.advance(5)
        svc.get_item(f"made-up-{i}")
    assert all(len(s.store) == 50 for s in svc.shards.values())


def test_detector_bucket_reused_without_clearing_kept_a_key_hot_forever():
    """Bug: the sliding window reused a bucket slot without clearing it, so counts from a minute
    ago came back every time the ring of buckets wrapped, and a celebrity from yesterday stayed
    "hot" (near-cached, split into 16 copies) for good."""
    clock = FakeClock(0)
    det = HotKeyDetector(1_000, clock, sample_rate=1.0, window_ms=1_000, buckets=5)
    for _ in range(2_000):
        clock.advance(0.5)
        det.record("celebrity")
    det.evaluate()
    assert "celebrity" in det.hot
    for _ in range(30):  # 3 s of other traffic: every slot is reused several times
        clock.advance(100)
        det.record("other")
        det.evaluate()
    assert det.estimate_rate("celebrity") == 0 and "celebrity" not in det.hot


def test_near_cache_must_expire_so_a_write_is_seen_within_its_ttl():
    """Bug: near-cache entries for hot keys had no TTL ("the key is hot, keep it"). An edit to the
    celebrity's item never showed on servers that had cached it. Staleness is bounded by the TTL."""
    svc, clock = make(splitting=False, near_ttl_ms=500)
    for _ in range(1_200):
        clock.advance(0.25)
        svc.get_item("celebrity")
    svc.put_item("celebrity")
    written = clock.now_ms()
    seen = {}
    for _ in range(14):
        clock.advance(50)
        seen[clock.now_ms() - written] = svc.get_item("celebrity").version
    assert all(v == 2 for t, v in seen.items() if t > 500 + 10)


def test_coalesced_read_that_started_after_a_write_is_counted_stale():
    """Bug: staleness was only measured for reads that went to a node. A read that joined an
    in-flight fetch which had started before a write got the old value, and the stale-read
    metric did not count it, so coalescing looked free. It is counted from the read's start."""
    svc, clock = make(near_cache=False, splitting=False)
    node = svc.shards[svc.owner("item-1")]
    svc.get_item("item-1")
    clock.advance(10)
    node.load.busy_until = clock.now_ms() + 30  # the next fetch waits 30 ms in the queue
    leader = svc.get_item("item-1")
    clock.advance(5)
    node.load.busy_until = 0
    svc.put_item("item-1")
    clock.advance(1)
    joiner = svc.get_item("item-1")
    assert leader.stale_ms == 0 and joiner.coalesced and joiner.version == 1 and joiner.stale_ms > 0
    assert svc.stats["stale_reads"] == 1


def test_like_counter_with_read_modify_write_loses_updates():
    """Bug: likes were counted with GET, add one, SET from the application servers. Concurrent
    likes read the same value and one of the two increments was lost (281 of 2,000 here).
    The increment must be atomic on the node (INCR), and sharded when the key is hot."""
    lost = counters()["lost_updates"]
    assert lost["read_modify_write"]["lost"] == lost["overlapping_pairs"] > 0
    assert lost["atomic_incr"]["lost"] == 0


def test_per_key_rate_limit_refuses_honest_readers_of_a_celebrity():
    """Bug: an abusive scraper was stopped with a per-key limit. The same limit then refused most
    readers of the next celebrity key, which is legitimate heat. Limit per (client, key)."""
    runs = {r["limit"]: r for r in rate_limiting()["runs"]}
    per_key, per_pair = runs["per_key"], runs["per_client_key"]
    assert per_key["celebrity_served"] < 0.5 * per_key["celebrity_sent"]
    assert per_pair["celebrity_served"] == per_pair["celebrity_sent"]
    assert per_pair["abuser_served"] < 0.05 * per_pair["abuser_sent"]


def test_bounded_load_hashing_alone_leaves_the_celebrity_node_overloaded():
    """Bug: bounded-load consistent hashing was rolled out "to fix hot keys". It balances many
    small keys, but it moves a key whole, so the celebrity just overloaded another node.
    Only splitting the key (or absorbing it in a near cache) spreads one key's reads."""
    ring = HashRing(SHARDS, 64)
    rates = {f"item-{i}": 0.3 for i in range(20_000)}
    rates["celebrity"] = 4_800.0
    assert max(bounded_load_assign(ring, rates, 1.25).values()) >= 4_800.0
