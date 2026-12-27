"""Unit tests for partitioning: the ring, bounded load, key copies and adaptive re-splitting.

Author: Animesh Kumar Dubey
"""

import pytest

from hotkeys.partitioning import (
    AdaptiveSplitter,
    HashRing,
    bounded_load_assign,
    copy_name,
    copy_owner,
    imbalance,
    keys_per_shard,
    load_per_shard,
    split_load,
)

pytestmark = pytest.mark.unit

SHARDS = [f"shard-{i:02d}" for i in range(16)]
KEYS = [f"item-{i:05d}" for i in range(5_000)]


def test_more_virtual_nodes_spread_keys_more_evenly():
    spreads = []
    for vnodes in (1, 16, 256):
        ring = HashRing(SHARDS, vnodes)
        per = keys_per_shard(ring, KEYS)
        spreads.append(max(per.values()) / (len(KEYS) / len(SHARDS)))
    assert spreads[0] > spreads[1] > spreads[2] and spreads[2] < 1.3


def test_one_key_always_lands_on_exactly_one_shard_whatever_the_vnodes():
    for vnodes in (1, 16, 256):
        ring = HashRing(SHARDS, vnodes)
        load = load_per_shard(ring, {"celebrity": 5_000.0})
        assert sorted(load.values())[-2:] == [0.0, 5_000.0]


def test_ring_owner_is_stable_and_successors_list_every_shard_once():
    a, b = HashRing(SHARDS, 64), HashRing(SHARDS, 64)
    assert all(a.owner(k) == b.owner(k) for k in KEYS[:200])
    succ = a.successors("celebrity")
    assert succ[0] == a.owner("celebrity") and sorted(succ) == sorted(SHARDS)
    with pytest.raises(ValueError):
        a.add("shard-00")
    with pytest.raises(ValueError):
        HashRing([], 4)


def test_adding_a_shard_moves_about_one_in_n_keys():
    ring = HashRing(SHARDS, 64)
    before = {k: ring.owner(k) for k in KEYS}
    ring.add("shard-16")
    moved = [k for k in KEYS if ring.owner(k) != before[k]]
    assert 0.03 < len(moved) / len(KEYS) < 0.09
    assert all(ring.owner(k) == "shard-16" for k in moved)  # keys only move to the new shard


def test_bounded_load_moves_the_hot_key_whole_so_some_shard_is_still_overloaded():
    ring = HashRing(SHARDS, 64)
    rates = {k: 1.0 for k in KEYS}
    rates["celebrity"] = 5_000.0
    load = bounded_load_assign(ring, rates, 1.25)
    assert max(load.values()) >= 5_000.0
    assert sum(load.values()) == pytest.approx(sum(rates.values()))


def test_bounded_load_balances_keys_that_are_not_hot():
    ring = HashRing(SHARDS, 4)
    rates = {k: 1.0 for k in KEYS}
    assert imbalance(bounded_load_assign(ring, rates, 1.25)) <= 1.25 + 1e-9
    assert imbalance(load_per_shard(ring, rates)) > 1.25


def test_copies_by_successors_use_distinct_shards_by_hash_may_collide():
    ring = HashRing(SHARDS, 64)
    owners = [copy_owner(ring, "celebrity", i, 16, "successors") for i in range(16)]
    assert len(set(owners)) == 16
    hashed = [copy_owner(ring, "celebrity", i, 16, "hash") for i in range(16)]
    assert len(set(hashed)) < 16
    assert copy_name("k", 0, 1) == "k" and copy_name("k", 3, 4) == "k#3"
    assert copy_owner(ring, "k", 0, 1) == ring.owner("k")
    with pytest.raises(ValueError):
        copy_owner(ring, "k", 0, 2, "random")


def test_split_load_divides_the_hot_key_over_its_copies():
    ring = HashRing(SHARDS, 64)
    load = split_load(ring, {"celebrity": 4_800.0}, {"celebrity": 16})
    assert max(load.values()) == pytest.approx(300.0)


def test_splitter_grows_at_once_and_shrinks_only_after_the_hold_and_below_half():
    sp = AdaptiveSplitter(1_000, target=0.3, max_copies=16, hold_ms=2_000)
    assert sp.needed(0) == 1 and sp.needed(4_800) == 16 and sp.needed(100_000) == 16
    assert sp.update("k", 1_500, 0) == 5
    assert sp.update("k", 1_100, 100) == 5  # needs 4: not below half of 5
    assert sp.update("k", 500, 200) == 5  # needs 2: below half, but held only 200 ms
    assert sp.update("k", 500, 2_100) == 2
    assert sp.update("k", 0, 4_200) == 1 and sp.split_keys() == {}
    assert sp.changes["k"] == 3


def test_splitter_remembers_dropped_copies_until_they_expire():
    sp = AdaptiveSplitter(1_000, target=0.3, hysteresis=False, copy_ttl_ms=5_000)
    assert sp.recent_copies("k", 0) == 1
    sp.update("k", 3_000, 0)
    sp.update("k", 1_200, 1_000)
    assert sp.recent_copies("k", 1_000) == 10 and sp.copies("k") == 4
    sp.update("k", 0, 4_000)  # the ten copies of t = 1 s may still be there
    assert sp.recent_copies("k", 8_999) == 10 and sp.recent_copies("k", 9_000) == 1


def test_ring_forgets_the_oldest_keys_it_placed(monkeypatch):
    monkeypatch.setattr("hotkeys.partitioning.MEMO_KEYS", 100)
    ring = HashRing(SHARDS, 4)
    owners = {k: ring.owner(k) for k in KEYS[:500]}
    assert len(ring._cache) == 100 and all(ring.owner(k) == s for k, s in owners.items())


def test_splitter_without_hysteresis_follows_every_wiggle():
    sp = AdaptiveSplitter(1_000, target=0.3, hysteresis=False)
    counts = [sp.update("k", rate, t * 100) for t, rate in enumerate((1_450, 1_550, 1_450, 1_550))]
    assert counts == [5, 6, 5, 6] and sp.changes["k"] == 4
