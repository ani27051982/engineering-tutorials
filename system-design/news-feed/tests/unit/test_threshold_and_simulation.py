"""Unit tests for the measured celebrity threshold and the virtual-clock simulation.

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

import pytest

from newsfeed import FollowGraph, UnitCosts, choose_threshold, threshold_costs
from newsfeed.simulation import SimConfig, arrivals, build_graph, simulate
from newsfeed.workload import Workload, events, run

pytestmark = pytest.mark.unit

SMALL = SimConfig("small", users=300, mean_follows=15, post_rate=60, read_rate=150, warmup_s=1.0,
                  duration_s=2.0, workers=2, partitions=4, shards=4)


def test_threshold_costs_match_what_the_hybrid_really_does():
    w = Workload()
    graph = FollowGraph()
    stream = []
    for e in events(w):
        if e[0] == "follow":
            graph.follow(e[1], e[2])
        else:
            stream.append((e[0], e[1]))
    rows = threshold_costs(graph, stream, (8, 100, 1_000))
    for row in rows:
        real = run("hybrid", w, row["threshold"])
        assert (row["feed_writes"], row["timeline_reads"]) == (real["feed_writes"], real["timeline_reads"])


def test_choose_threshold_picks_the_cheapest_and_moves_with_unit_costs():
    w = Workload()
    graph = FollowGraph()
    stream = []
    for e in events(w):
        if e[0] == "follow":
            graph.follow(e[1], e[2])
        else:
            stream.append((e[0], e[1]))
    cands = (1, 8, 12, 100, 1_000)
    rows = threshold_costs(graph, stream, cands, UnitCosts(write_us=20, timeline_read_us=250))
    assert choose_threshold(rows) == min(rows, key=lambda r: r["total_cost_ms"])["threshold"]
    # Free writes: push everybody. Free reads: pull everybody.
    assert choose_threshold(threshold_costs(graph, stream, cands, UnitCosts(0.0, 250))) == 1_000
    assert choose_threshold(threshold_costs(graph, stream, cands, UnitCosts(20, 0.0))) == 1


def test_graph_has_power_law_follower_counts():
    graph = build_graph(SMALL)
    counts = sorted((graph.follower_count(u) for u in graph.users()), reverse=True)
    assert counts[0] > 10 * counts[len(counts) // 2]  # the top account dwarfs the median
    assert graph.follower_count("u00000") == counts[0]


def test_simulation_is_deterministic():
    a = simulate(replace(SMALL, strategy="hybrid", threshold=50))
    b = simulate(replace(SMALL, strategy="hybrid", threshold=50))
    assert a == b


def test_simulation_push_pull_hybrid_show_the_trade_off():
    graph, evs = build_graph(SMALL), arrivals(SMALL)
    push = simulate(replace(SMALL, strategy="push"), graph, evs)
    pull = simulate(replace(SMALL, strategy="pull"), graph, evs)
    hybrid = simulate(replace(SMALL, strategy="hybrid", threshold=50), graph, evs)
    measured = simulate(replace(SMALL, strategy="hybrid"), graph, evs)
    assert push["reads"] == pull["reads"] == hybrid["reads"] > 0
    assert pull["cache_writes_per_s"] == 0 and pull["timeline_memory_mb"] == 0
    assert pull["freshness_lag_ms"]["p99"] == 0  # pull always reads the store
    assert push["store_reads_per_s"] == 0  # push never reads author timelines at read time
    assert hybrid["cache_writes_per_s"] < push["cache_writes_per_s"]
    assert hybrid["store_reads_per_s"] < pull["store_reads_per_s"]
    assert push["read_latency_ms"]["p99"] < pull["read_latency_ms"]["p99"]
    best = min(measured["threshold_costs"], key=lambda r: (r["total_cost_ms"], -r["threshold"]))
    assert measured["threshold"] == best["threshold"]


def test_simulation_timeout_bounds_the_tail_and_breaker_fails_fast():
    base = replace(SMALL, strategy="hybrid", threshold=50, feature_slow_rate=0.1)
    no_timeout = simulate(replace(base, feature_timeout_ms=None))
    timeout = simulate(base)
    assert no_timeout["error_rate"] > 0.05 and timeout["error_rate"] == 0
    assert timeout["read_latency_ms"]["p99"] <= 30 + 10
    assert timeout["degraded_rate"] > 0.05  # the slow calls became recency-ranked pages, not errors
    down = replace(SMALL, strategy="hybrid", threshold=50, feature_down_s=(0.5, 1.5))
    without, with_breaker = simulate(down), simulate(replace(down, breaker=True))
    assert with_breaker["fallbacks"].get("breaker_open", 0) > 0
    assert with_breaker["read_latency_ms"]["p95"] < without["read_latency_ms"]["p95"]


def test_measured_cache_writes_never_exceed_what_the_workers_can_do():
    """The writes done after the measured window, while the queue empties, must not count as throughput."""
    slow = simulate(replace(SMALL, strategy="push", workers=1, write_ms=2.0))
    assert slow["freshness_lag_ms"]["p99"] > 1_000  # overloaded: the queue is still long at the end
    # Authors write their own timeline themselves; one task may have started before the window.
    by_worker = slow["cache_writes_per_s"] - slow["posts"] / SMALL.duration_s
    assert 0 < by_worker <= 1_000 / 2.0 + SMALL.batch_size / SMALL.duration_s


def test_hot_cache_makes_celebrity_posts_late_by_at_most_its_ttl():
    base = replace(SMALL, strategy="hybrid", threshold=50)
    plain, hot = simulate(base), simulate(replace(base, hot_cache_ttl_ms=250))
    assert hot["store_reads_per_s"] < plain["store_reads_per_s"]
    assert plain["freshness_lag_ms"]["p99"] < 100 < hot["freshness_lag_ms"]["p99"] <= 250
    # One read per author per 250 ms: 4 a second, however many people read the feed.
    assert plain["hottest_author_reads_per_s"] > 10 and hot["hottest_author_reads_per_s"] <= 5


def test_simulation_counts_the_authors_that_back_pressure_moved_to_pull():
    base = replace(SMALL, strategy="hybrid", threshold=50, workers=1, write_ms=2.0)
    bounded = simulate(replace(base, queue_capacity=3))
    assert simulate(base)["spilled_authors"] == 0
    assert bounded["spilled_authors"] >= bounded["spilled_posts"] > 0
