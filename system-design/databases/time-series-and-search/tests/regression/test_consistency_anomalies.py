"""Consistency anomalies both stores show by design, each pinned so a change is noticed.

Neither store is linearizable. These tests show what a reader can see, and the knob that
removes each anomaly (preference, wait_for, real-time get, the out-of-order window).

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

import pytest

from stores.clock import FakeClock
from stores.searchcluster import LatencyModel, SearchCluster
from stores.service import Config, StoresService

pytestmark = pytest.mark.regression

QUIET = replace(LatencyModel(), gc_pause_prob=0.0)


def staggered():
    clock = FakeClock(0)
    cl = SearchCluster(clock, 1, 1, 1_000, latency=QUIET)  # primary refreshes at 1000, 2000..; replica at 1500..
    clock.advance(1_100)
    cl.tick()
    cl.index("d1", {"body": "kafka"})
    clock.advance(400)  # 1500: the replica has refreshed, the primary has not
    cl.tick()
    return cl, clock


def test_anomaly_results_go_back_in_time_between_replicas():
    """Two searches a millisecond apart: the first finds the document, the second does not."""
    cl, _ = staggered()
    seen = [cl.search("kafka").total for _ in range(6)]
    assert 1 in seen and 0 in seen
    assert any(a == 1 and b == 0 for a, b in zip(seen, seen[1:]))  # a hit, then the hit disappears


def test_preference_makes_a_session_monotonic():
    cl, clock = staggered()
    for pref in ("user-1", "user-2"):
        assert len({cl.search("kafka", preference=pref).total for _ in range(6)}) == 1
    clock.advance(500)
    cl.tick()
    assert all(cl.search("kafka", preference=p).total == 1 for p in ("user-1", "user-2"))


def test_anomaly_a_search_misses_your_own_write_but_a_get_sees_it():
    cl, _ = staggered()
    cl.index("d2", {"body": "zookeeper"})
    assert cl.get("d2")["_version"] == 1  # real-time get reads the version map
    assert cl.search("zookeeper").total == 0  # search reads refreshed segments only


def test_anomaly_a_time_series_query_answer_changes_after_the_fact():
    """A late sample inside the out-of-order window changes the answer for a time already queried."""
    clock = FakeClock(10**12)
    svc = StoresService(clock, Config())
    t0 = clock.now_ms()
    samples = [[t0 + i * 10_000, 1.0] for i in range(30) if i != 20]
    svc.write([{"labels": {"__name__": "g"}, "samples": samples}])
    at = t0 + 290_000
    first = svc.query("count_over_time(g[5m])", time_ms=at)["data"]["result"][0]["value"][1]
    out = svc.write([{"labels": {"__name__": "g"}, "samples": [[t0 + 200_000, 9.0]]}])
    assert out["out_of_order"] == 1
    second = svc.query("count_over_time(g[5m])", time_ms=at)["data"]["result"][0]["value"][1]
    assert (first, second) == ("29.0", "30.0")


def test_with_no_out_of_order_window_the_late_sample_is_refused_instead():
    clock = FakeClock(10**12)
    svc = StoresService(clock, Config(ooo_window_ms=0))
    t0 = clock.now_ms()
    svc.write([{"labels": {"__name__": "g"}, "samples": [[t0 + i * 10_000, 1.0] for i in range(30) if i != 20]}])
    out = svc.write([{"labels": {"__name__": "g"}, "samples": [[t0 + 200_000, 9.0]]}])
    assert out["rejected"]["out_of_bounds"] == 1 and out["accepted"] == 0


def test_a_replica_that_missed_a_write_stops_serving_reads():
    clock = FakeClock(0)
    cl = SearchCluster(clock, 1, 1, None, latency=QUIET)
    cl.set_down(0, 1)
    cl.index("d", {"body": "kafka"})
    cl.set_down(0, 1, False)  # back up, but stale: it must not answer until recovered
    cl.refresh()
    assert all(cl.search("kafka", preference=str(i)).total == 1 for i in range(8))
    assert cl.in_sync[0] == {0}
