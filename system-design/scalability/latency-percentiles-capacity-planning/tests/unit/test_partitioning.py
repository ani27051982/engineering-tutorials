"""Unit: shard routing, overrides and the rebalancing planner.

Author: Animesh Kumar Dubey
"""

import pytest

from latency.partitioning import ShardMap, plan_rebalance, shard_loads, stable_hash

pytestmark = pytest.mark.unit


def test_stable_hash_is_pinned():
    # BLAKE2b, 8 bytes: the same in every process (Python's hash() of a str is not).
    assert stable_hash("checkout") == stable_hash("checkout")
    assert stable_hash("checkout") % 8 == ShardMap(8).home("checkout")
    assert stable_hash("a") == 0x40F89E395B66422F


def test_shard_map_spreads_keys_and_honours_overrides():
    m = ShardMap(8)
    counts = [0] * 8
    for i in range(8_000):
        counts[m.owner(f"series-{i}")] += 1
    assert min(counts) > 850 and max(counts) < 1_150
    key = "series-1"
    home = m.home(key)
    m.move(key, (home + 1) % 8)
    assert m.owner(key) == (home + 1) % 8 and m.version == 1
    m.move(key, home)  # moving back home drops the override
    assert key not in m.overrides and m.owner(key) == home
    with pytest.raises(ValueError):
        m.move(key, 8)
    with pytest.raises(ValueError):
        ShardMap(0)


def test_rebalance_brings_every_shard_under_the_target_with_few_moves():
    loads = {f"t{i}": 100.0 for i in range(40)}
    loads.update({"big-1": 600.0, "big-2": 500.0})
    owner = {k: 0 if k.startswith("big") or k in ("t0", "t1", "t2", "t3", "t4") else hash_free(k) for k in loads}
    plan = plan_rebalance(loads, owner.get, 4, 2_000.0, target=0.7)
    assert max(plan["utilisation_after"]) <= 0.7 + 1e-9
    assert plan["utilisation_before"][0] > 0.7
    assert plan["moves"][0]["key"] in ("big-1", "big-2") or plan["moves"][0]["load"] >= 100
    assert len(plan["moves"]) <= 3
    assert shard_loads(loads, plan["placement"].get, 4) == pytest.approx(
        [u * 2_000 for u in plan["utilisation_after"]])


def hash_free(key: str) -> int:
    """Deterministic spread for the test: 1, 2, 3 by the key's number."""
    return 1 + int(key[1:]) % 3


def test_a_key_bigger_than_the_target_is_reported_not_moved():
    loads = {"whale": 1_800.0, "a": 100.0, "b": 100.0}
    plan = plan_rebalance(loads, lambda k: 0, 2, 2_000.0, target=0.7)
    assert plan["too_big_to_move"] == ["whale"]
    assert all(m["key"] != "whale" for m in plan["moves"])
    assert plan["utilisation_after"][0] >= 0.9  # still hot: it needs splitting, not moving


def test_a_shard_that_nothing_can_leave_does_not_stop_the_others_from_being_relieved():
    loads = {"giant": 95.0, **{f"k{i}": 10.0 for i in range(9)}}
    r = plan_rebalance(loads, lambda k: 0 if k == "giant" else 1, 4, 100.0, target=0.7)
    assert r["utilisation_before"] == [0.95, 0.9, 0.0, 0.0]
    assert r["too_big_to_move"] == ["giant"] and len(r["moves"]) == 2
    assert r["utilisation_after"][1] == pytest.approx(0.7)


def test_balanced_shards_need_no_moves():
    plan = plan_rebalance({"a": 10.0, "b": 10.0}, {"a": 0, "b": 1}.get, 2, 100.0, target=0.7)
    assert plan["moves"] == [] and plan["moved_share_of_load"] == 0.0
