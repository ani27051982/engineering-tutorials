"""Unit tests for the serving cluster: blue-green deploys, the router's failure handling, rebalancing.

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete.cluster import (
    DeployRejected,
    HedgePolicy,
    ReplicaDown,
    ServingCluster,
    range_loads,
    rebalance,
    replica_plan,
    skew_x100,
    traffic_boundaries,
)
from autocomplete.snapshot import IndexBuilder
from autocomplete.trie import Trie

pytestmark = pytest.mark.unit

SCORES = {"car": 40, "card": 25, "care": 55, "cart": 70, "cat": 90, "dog": 60, "door": 30, "zebra": 5}
BOUNDS = ["", "d"]


def snap(version, scores=None, watermark=None, boundaries=BOUNDS):
    w = version if watermark is None else watermark
    return IndexBuilder(len(boundaries), k=5).build(scores or SCORES, version, w, w, boundaries=boundaries)


def queries(result):
    return [s.query for s in result.suggestions]


def test_deploy_loads_the_idle_slot_then_flips_and_rollback_flips_back():
    c = ServingCluster(2, 2)
    c.deploy(snap(1))
    c.deploy(snap(2, {**SCORES, "dog": 100}))
    assert {r.name: sorted(r.versions().values()) for r in c.replicas} == {
        f"shard-{s}/r{i}": [1, 2] for s in range(2) for i in range(2)}
    assert c.suggest("", 1).version == 2 and queries(c.suggest("", 1)) == ["dog"]
    assert c.rollback() == 1
    assert queries(c.suggest("", 1)) == ["cat"] and c.previous is None
    assert [d["result"] for d in c.deploys] == ["serving", "serving", "rolled_back_to"]


def test_rollback_without_a_previous_version_is_refused():
    c = ServingCluster(2, 2)
    c.deploy(snap(1))
    with pytest.raises(RuntimeError):
        c.rollback()


def test_a_third_deploy_reuses_the_slot_of_the_oldest_version():
    c = ServingCluster(2, 1)
    for v in (1, 2, 3):
        c.deploy(snap(v))
    assert sorted(c.replicas[0].versions().values()) == [2, 3]


def test_exact_lookup_asks_only_the_overlapping_shards_and_fuzzy_falls_back_to_all():
    c = ServingCluster(2, 1)
    c.deploy(snap(1))
    r = c.suggest("ca", 3)
    assert r.shards == [0] and queries(r) == ["cat", "cart", "care"] and not r.fuzzy_fallback
    r = c.suggest("dgo", 3)  # nothing starts with "dgo": corrections from every shard
    assert r.fuzzy_fallback and r.shards == [0, 1] and "dog" in queries(r)
    assert c.suggest("dg", 3).suggestions == []  # too short to correct


def test_failover_when_a_replica_refuses_and_partial_answer_when_a_whole_shard_is_down():
    c = ServingCluster(2, 2)
    c.deploy(snap(1))
    c.groups[0][0].up = False
    results = [c.suggest("ca", 1) for _ in range(4)]
    assert all(queries(r) == ["cat"] for r in results)
    assert sum(r.failovers for r in results) == 2  # round robin hits the dead replica every other time
    c.groups[0][1].up = False
    r = c.suggest("", 5)
    assert r.partial and queries(r) == ["dog", "door", "zebra"]  # shard 1 still answers
    assert c.stats.partial == 1


def test_a_shard_slower_than_the_timeout_is_left_out():
    def slow_shard_zero(replica, version, prefix, k, fuzzy, send_ms):
        return replica.suggest(version, prefix, k, fuzzy), (500.0 if replica.shard == 0 else 2.0)

    c = ServingCluster(2, 1, transport=slow_shard_zero, shard_timeout_ms=100)
    c.deploy(snap(1))
    r = c.suggest("", 5)
    assert r.partial and queries(r) == ["dog", "door", "zebra"] and r.latency_ms == 100


def test_hedge_after_p95_beats_a_slow_replica_within_the_budget():
    calls = {"shard-0/r0": 0}

    def pausing_replica(replica, version, prefix, k, fuzzy, send_ms):
        """r0 pauses (50 ms) on every 20th request it serves; everything else takes 2 to 4 ms."""
        latency = 2.0 + len(prefix) % 3
        if replica.name == "shard-0/r0":
            calls[replica.name] += 1
            latency = 50.0 if calls[replica.name] % 20 == 0 else latency
        return replica.suggest(version, prefix, k, fuzzy), latency

    def run(hedge):
        c = ServingCluster(1, 2, transport=pausing_replica, hedge=hedge)
        c.deploy(snap(1, boundaries=[""]))
        calls["shard-0/r0"] = 0
        return c, [c.suggest(p, 1).latency_ms for p in ["c", "ca", "car", "d", "do"] * 80]

    _, plain = run(HedgePolicy(enabled=False))
    hedge = HedgePolicy(min_samples=50, refresh_every=10)
    c, hedged = run(hedge)
    assert max(plain[100:]) == 50  # without hedging every pause reaches the user
    # The p95 is about 4 ms, so a paused request is copied to r1 after 4 ms and
    # answered 2 to 4 ms later.
    assert max(hedged[100:]) <= 8 and c.stats.hedge_wins == c.stats.hedges > 0
    assert hedge.hedges * 100 <= hedge.budget_pct * hedge.shard_requests + 100


def test_hedge_budget_allows_budget_pct_of_requests_plus_a_small_burst():
    h = HedgePolicy(budget_pct=5)
    h.shard_requests = 100
    assert sum(h.try_spend() for _ in range(20)) == 6 and h.denied == 14
    assert HedgePolicy(enabled=False).delay_ms(0) is None


def test_corrupt_download_is_refused_and_the_old_version_keeps_serving():
    def corrupt_one(replica, trie):
        return Trie.from_scores({"poisoned": 1}) if replica.name == "shard-1/r1" else trie

    c = ServingCluster(2, 2, transfer=corrupt_one)
    c.transfer = lambda r, t: t
    c.deploy(snap(1))
    c.transfer = corrupt_one
    with pytest.raises(DeployRejected) as err:
        c.deploy(snap(2))
    assert "checksum mismatch" in err.value.problems[0]
    assert c.serving.version == 1 and c.deploys[-1]["result"] == "load_failed"


def test_deploy_check_refuses_a_bad_build_and_check_false_forces_it():
    c = ServingCluster(2, 1)
    c.deploy(snap(5))
    with pytest.raises(DeployRejected):
        c.deploy(snap(6, watermark=1))
    assert c.serving.version == 5
    c.deploy(snap(7, watermark=1), check=False)
    assert c.serving.version == 7


def test_replica_down_error_carries_the_name():
    c = ServingCluster(1, 1)
    c.deploy(snap(1, boundaries=[""]))
    c.replicas[0].up = False
    with pytest.raises(ReplicaDown, match="shard-0/r0"):
        c.replicas[0].suggest(1, "c", 1, False)


def test_traffic_boundaries_cut_at_letters_and_even_out_the_load():
    counts = {"a": 10, "ab": 10, "b": 20, "c": 20, "w": 40, "we": 40, "x": 1}
    assert range_loads(["", "c"], counts) == [40, 101]
    bounds = traffic_boundaries(counts, 2)
    assert bounds == ["", "w"] and range_loads(bounds, counts) == [60, 81]
    with pytest.raises(ValueError):
        traffic_boundaries({"a": 1}, 2)


def test_one_hot_letter_needs_two_letter_cuts():
    counts = {"w": 100, "we": 60, "wa": 40, "a": 20, "b": 20}
    assert traffic_boundaries(counts, 3) == ["", "b", "w"]  # 'w' alone is 200 of 240
    two = traffic_boundaries(counts, 3, cut_length=2)
    assert two == ["", "w", "wa"]  # 'w' alone, then 'wa'..'we'; the prefix 'w' itself asks both
    assert skew_x100(range_loads(two, counts)) < skew_x100(range_loads(["", "b", "w"], counts))


def test_rebalance_leaves_a_small_imbalance_alone():
    counts = {"a": 50, "m": 50}
    assert rebalance(["", "m"], counts) == ["", "m"]
    assert rebalance(["", "n"], counts) == ["", "m"]  # everything on one range: move the cut


def test_rebalance_with_more_ranges_than_letters_cuts_between_longer_prefixes():
    counts = {a + b: 10 for a in "abc" for b in "xyz"} | {"ax": 100}
    bounds = rebalance(["", "b", "c", "ca", "cb"], counts)
    assert len(bounds) == 5 and bounds == sorted(set(bounds))
    assert max(range_loads(bounds, counts)) < max(range_loads(["", "b", "c", "ca", "cb"], counts))


def test_rebalance_keeps_the_cuts_when_moving_them_would_not_help():
    counts = {"a": 1, "b": 1, "wa": 100, "we": 100}
    now = ["", "wa", "we"]  # 2, 100, 100; cuts between letters would put all of 'w' on one range
    assert rebalance(now, counts) == now


def test_replica_plan_gives_hot_ranges_more_replicas():
    assert replica_plan([0, 0, 4], 8) == [2, 2, 4]
    assert replica_plan([1, 1, 2], 8) == [3, 2, 3]  # shares 0.5, 0.5, 1: a tie goes to the first range
    assert replica_plan([0, 0, 0], 6) == [2, 2, 2]
    assert sum(replica_plan([5, 3, 1, 1], 13)) == 13
    with pytest.raises(ValueError):
        replica_plan([1, 1], 3)
