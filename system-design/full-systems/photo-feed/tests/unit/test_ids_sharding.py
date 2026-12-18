"""Unit: Snowflake ids and logical shards (routing, rebalancing, hash mod N).

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from photofeed.clock import FakeClock
from photofeed.ids import EPOCH_MS, MAX_SEQ, SnowflakeIds, id_seq, id_shard, id_time_ms, make_id, min_id_at
from photofeed.sharding import ShardMap, hash_mod_n_moved_fraction, stable_hash

pytestmark = pytest.mark.unit


def test_id_fields_round_trip():
    i = make_id(EPOCH_MS + 123_456, 77, 9)
    assert (id_time_ms(i), id_shard(i), id_seq(i)) == (EPOCH_MS + 123_456, 77, 9)
    assert i < 2 ** 63  # fits a signed 64-bit column


def test_ids_sort_by_time_across_shards_and_min_id_at_bounds_them():
    clock = FakeClock(EPOCH_MS + 10_000)
    gen = SnowflakeIds(clock)
    a = gen.next_id(200)
    clock.advance(1)
    b = gen.next_id(3)
    assert a < b  # time is the high bits: a later id from a lower shard is still larger
    assert min_id_at(EPOCH_MS + 10_000) <= a < min_id_at(EPOCH_MS + 10_001) <= b


def test_sequence_overflow_borrows_the_next_millisecond():
    gen = SnowflakeIds(FakeClock(EPOCH_MS + 5))
    ids = [gen.next_id(1) for _ in range(MAX_SEQ + 3)]
    assert ids == sorted(ids) and len(set(ids)) == len(ids)
    assert gen.borrowed_ms == 1 and id_time_ms(ids[-1]) == EPOCH_MS + 6


def test_ids_are_unique_under_threads():
    gen = SnowflakeIds(FakeClock(EPOCH_MS + 5))
    out: list[int] = []
    lock = threading.Lock()

    def work():
        mine = [gen.next_id(4) for _ in range(300)]
        with lock:
            out.extend(mine)

    threads = [threading.Thread(target=work) for _ in range(4)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert len(set(out)) == 1_200


def test_stable_hash_is_fixed_across_processes():
    # a known value: if this changes, every key would move to another shard
    assert stable_hash("alice") == stable_hash("alice")
    assert stable_hash("alice") % 256 == ShardMap().logical_for("alice")
    assert stable_hash("alice") == int.from_bytes(__import__("hashlib").blake2b(b"alice", digest_size=8).digest(),
                                                  "big")


def test_shard_map_starts_round_robin_and_routes_every_shard():
    m = ShardMap(16, ["a", "b", "c", "d"])
    assert [m.node_of(i) for i in range(5)] == ["a", "b", "c", "d", "a"]
    assert sum(len(m.shards_on(n)) for n in m.nodes) == 16
    with pytest.raises(ValueError):
        ShardMap(2, ["a", "b", "c"])


def test_add_node_moves_a_fifth_and_bumps_the_version():
    m = ShardMap(256, ["a", "b", "c", "d"])
    plan = m.add_node("e")
    assert plan["moved_shards"] == 44  # each old node gives 11 shards: 53 is within 5% of the mean 51.2
    assert plan["max_over_mean_after"] <= 1.05 + 1e-9
    assert m.version == 1 + plan["moved_shards"]
    assert all(mv["to"] == "e" for mv in plan["moves"])
    with pytest.raises(ValueError):
        m.add_node("e")


def test_rebalance_reports_a_shard_too_big_for_any_node():
    m = ShardMap(8, ["a", "b"])
    weights = {i: 1.0 for i in range(8)}
    weights[0] = 20.0  # one celebrity shard heavier than the mean on its own
    plan = m.rebalance(weights)
    assert plan["too_big"] == [0]
    assert m.node_of(0) == "a"  # it stays; moving it would only move the hot spot


def test_logical_shards_move_far_less_than_hash_mod_n():
    keys = [f"user{i}" for i in range(5_000)]
    assert hash_mod_n_moved_fraction(keys, 4, 5) == pytest.approx(0.8, abs=0.03)
    assert hash_mod_n_moved_fraction([], 4, 5) == 0.0
