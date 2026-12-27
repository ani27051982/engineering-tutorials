"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import random
import subprocess
import sys
import threading
from pathlib import Path

import pytest

from latency import Config, FakeClock, LatencyService, LogLinearHistogram, PrometheusBuckets, WindowedHistogram
from latency import Forecast, delta_since, ms_to_us, plan, plan_rebalance
from latency.capacity import per_instance_capacity
from latency.loadgen import ServerModel, run_closed_schedule
from latency.partitioning import stable_hash
from latency.sketches import exact_quantile
from latency.tail import ClusterModel, simulate_cluster

pytestmark = pytest.mark.regression

LESSON = Path(__file__).resolve().parents[2]


def test_averaging_host_p99s_is_reported_as_the_fleet_p99():
    """Bug: the fleet p99 was computed as the mean of each host's p99. With 4 fast hosts and
    one slow host holding 0.5% of the requests, that mean says 408 ms while the real p99 of all
    requests is still the fast hosts' 10 ms (and with more slow traffic the mean is too low
    instead). The only right answer comes from merging the histograms."""
    svc = LatencyService(FakeClock(0), Config())
    for h in range(4):
        svc.ingest("s", f"fast-{h}", [10.0] * 2_500)
    svc.ingest("s", "slow", [2_000.0] * 50)
    q = svc.query("s", (0.99,), per_host=True)
    assert q["percentiles_ms"]["p99"] == pytest.approx(10.0, rel=1 / 128)
    assert q["average_of_host_percentiles_ms"]["p99"] > 400  # the wrong answer, kept only as a warning
    assert q["method"] == "merged histogram"


def test_closed_loop_load_generator_hides_a_two_second_stall():
    """Bug: the load generator waited for each answer before sending the next request and
    measured from the moment it sent. During a 2 s stall each connection had one request in
    flight, so only 10 slow samples out of 30,000 were recorded and p99 stayed near 5 ms.
    Latency must be measured from the intended send time (or corrected with the expected
    interval)."""
    server = ServerModel(workers=4, base_ms=1.0, extra_ms=1.0, stalls=[(10_000, 2_000)])
    naive = run_closed_schedule(server, 10, 100, 30_000, seed=1, catch_up=False)
    honest = run_closed_schedule(server, 10, 100, 30_000, seed=1, catch_up=True)
    naive_p99 = exact_quantile(sorted(r.measured_ms for r in naive), 0.99)
    honest_p99 = exact_quantile(sorted(r.corrected_ms for r in honest), 0.99)
    assert naive_p99 < 20 and honest_p99 > 1_000
    corrected = LogLinearHistogram(2)
    for r in naive:
        corrected.record_corrected(ms_to_us(r.measured_ms), 10_000)  # 100/s per connection = 10 ms
    assert corrected.value_at_quantile(0.99) > 900_000


def test_cumulative_histogram_hides_a_regression_from_the_last_minute():
    """Bug: the dashboard read p99 from the since-start histogram. After an hour of 20 ms
    requests, a minute at 800 ms moved the cumulative p99 by almost nothing. Alerts must read
    a recent window (or the delta of two cumulative snapshots)."""
    w = WindowedHistogram(10_000, 60)
    t = 0
    for i in range(3_600 * 10):  # one hour at 10/s
        t = i * 100
        w.record(20_000, t, t)
    for i in range(300):  # then 30 s at 10/s, all slow: under 1% of everything recorded
        t += 100
        w.record(800_000, t, t)
    assert w.cumulative.value_at_quantile(0.99) < 30_000
    assert w.window(t, 60_000).value_at_quantile(0.99) > 790_000


def test_counter_reset_turns_a_naive_delta_negative():
    """Bug: the rate of a cumulative histogram was taken as now - before. After the exporter
    restarted, its counters started again from zero and the delta had negative buckets (or
    the code crashed). A decrease means a reset: use the new values as the delta."""
    before = LogLinearHistogram(2)
    for _ in range(1_000):
        before.record(10_000)
    after_restart = LogLinearHistogram(2)
    for _ in range(30):
        after_restart.record(500_000)
    with pytest.raises(ValueError):
        after_restart.copy().subtract(before)
    delta, reset = delta_since(after_restart, before)
    assert reset and delta.total == 30 and delta.value_at_quantile(0.5) > 490_000


def test_a_retried_batch_without_batch_id_is_counted_twice_but_with_one_only_once():
    """Bug: an agent timed out waiting for a 200 and sent the batch again. Without an id the
    service cannot tell a retry from new traffic, so every sample counts twice; the batch_id
    makes the retry a no-op (and a reused id with other samples is a conflict, not a merge)."""
    svc = LatencyService(FakeClock(0), Config())
    svc.ingest("a", "h", [5.0] * 100)
    svc.ingest("a", "h", [5.0] * 100)
    svc.ingest("b", "h", [5.0] * 100, batch_id="x")
    svc.ingest("b", "h", [5.0] * 100, batch_id="x")
    assert svc.query("a")["count"] == 200 and svc.query("b")["count"] == 100


def test_misaligned_clocks_split_one_spike_across_two_windows():
    """Bug: each host cut its minute windows by its own clock, so one 10 s spike seen by two
    hosts landed in two different windows and neither window's p99 showed it fully. Windows
    are aligned to event time on a shared clock, and the service refuses timestamps more than
    5 s in the future instead of filing them in a window that has not happened yet."""
    def spike_windows(offset_ms):
        hists = [WindowedHistogram(60_000, 10), WindowedHistogram(60_000, 10)]
        for host, off in ((0, 0), (1, offset_ms)):
            for t in range(50_000, 60_000, 10):
                hists[host].record(800_000, t + off, 200_000)
        return [sum((h.slot(k).total if h.slot(k) else 0) for h in hists) for k in (0, 1)]

    assert spike_windows(0) == [2_000, 0]
    assert spike_windows(25_000) == [1_000, 1_000]
    svc = LatencyService(FakeClock(60_000), Config())
    assert svc.ingest("s", "b", [1.0], timestamp_ms=85_000).status == "future"


def test_prometheus_default_buckets_misreport_p99_by_more_than_thirty_percent():
    """Bug: the latency SLO was read from histogram_quantile over the client library's default
    buckets (5 ms to 10 s). Between 250 ms and 500 ms there is one bucket, so linear
    interpolation put a 270 ms p99 near 380 ms. Buckets must be chosen around the SLO threshold
    (or a log-linear histogram used)."""
    rng = random.Random(3)
    values = [ms_to_us(270 * rng.lognormvariate(0, 0.03) if rng.random() < 0.02 else 20 * rng.lognormvariate(0, 0.3))
              for _ in range(20_000)]  # 2% of requests near 270 ms
    prom, hdr = PrometheusBuckets(), LogLinearHistogram(2)
    for v in values:
        prom.record(v)
        hdr.record(v)
    exact = exact_quantile(sorted(values), 0.99)
    assert abs(prom.value_at_quantile(0.99) - exact) / exact > 0.30
    assert abs(hdr.value_at_quantile(0.99) - exact) / exact <= 1 / 128


def test_series_to_shard_must_not_use_pythons_randomised_hash():
    """Bug: shards were picked with hash(series) % 8. Python salts str hashes per process
    (PYTHONHASHSEED), so after a restart every series lived on a different shard and its
    history looked empty. The shard key uses BLAKE2b, pinned here."""
    assert stable_hash("a") == 0x40F89E395B66422F
    code = "from latency.service import LatencyService, Config; from latency import FakeClock;" \
           "print(LatencyService(FakeClock(0), Config()).shard_map.owner('checkout'))"
    seen = set()
    for seed in ("1", "2"):
        out = subprocess.run([sys.executable, "-c", code], cwd=LESSON, capture_output=True, text=True,
                             env={"PYTHONHASHSEED": seed, "PATH": "/usr/bin:/bin"}, check=True)
        seen.add(out.stdout.strip())
    assert seen == {str(stable_hash("checkout") % 8)}


def test_nearest_rank_off_by_one_reports_the_wrong_sample():
    """Bug: the quantile index was int(q x n) instead of ceil(q x n) - 1, so p50 of 1..100 was
    51 and p100 raised IndexError. Nearest rank: the smallest value with at least q of the
    samples at or below it."""
    data = list(range(1, 101))
    assert exact_quantile(data, 0.5) == 50 and exact_quantile(data, 0.99) == 99
    assert exact_quantile(data, 1.0) == 100 and exact_quantile(data, 0.0) == 1
    h = LogLinearHistogram(2)
    for v in data:
        h.record(v)
    assert h.value_at_quantile(0.5) == 50 and h.value_at_quantile(1.0) == 100


def test_hedging_with_no_delay_duplicates_almost_every_request():
    """Bug: the hedge timer was 0, so a second copy went out with almost every request. Work
    grew by about half (copies are cancelled only when the other finishes) for a p99 that was
    worse than hedging after the p95. A hedge waits for the p95 (or p90) of normal latency,
    so it costs a few percent of extra work."""
    model = ClusterModel()
    rate = model.rate_for_utilisation(0.4)
    eager = simulate_cluster(model, rate, 4_000, seed=5, policy="hedged", hedge_after_ms=0.0)
    at_p95 = simulate_cluster(model, rate, 4_000, seed=5, policy="hedged", hedge_after_ms=2.5)
    none = simulate_cluster(model, rate, 4_000, seed=5, policy="none")
    assert eager["extra_work"] > 0.3 and at_p95["extra_work"] < 0.1
    assert at_p95["p99_ms"] < eager["p99_ms"] < none["p99_ms"]


def test_capacity_plan_sized_at_one_hundred_percent_utilisation_misses_the_slo():
    """Bug: instances = peak / (throughput of one instance at 100%). At that utilisation an
    M/M/c queue grows without bound, and with no failover headroom a region loss puts the rest
    above 100%. The plan sizes to the SLO quantile, adds region failover and a spare."""
    f = Forecast()
    p = plan(f)
    assert p["naive_plan"]["p_latency_ms"] > 10 * f.slo_latency_ms
    assert p["normal_peak"]["p_latency_ms"] <= f.slo_latency_ms
    assert p["region_down_and_one_instance_down"]["p_latency_ms"] <= f.slo_latency_ms * 1.001
    assert per_instance_capacity(f)["capacity"] < per_instance_capacity(f)["throughput_at_100_percent"]


def test_rebalancing_cannot_fix_a_tenant_bigger_than_a_shard():
    """Bug: the rebalancer moved the hottest tenant back and forth forever, because no shard
    could hold it under the target. Such a key is reported as too big to move (it needs
    splitting or its own capacity) and is not moved."""
    loads = {"giant": 90.0, "a": 10.0, "b": 10.0, "c": 10.0}
    owner = {"giant": 0, "a": 0, "b": 1, "c": 1}
    r = plan_rebalance(loads, owner.__getitem__, 4, capacity=100.0, target=0.7)
    assert "giant" in r["too_big_to_move"]
    assert all(m["key"] != "giant" for m in r["moves"])
    assert max(r["utilisation_after"]) == pytest.approx(0.9)


def test_late_batch_must_not_land_in_the_ring_slot_that_now_holds_a_newer_window():
    """Bug: the ring index was slot % 60, so a batch exactly 10 minutes late was written into
    the slot of the current 10 s and the current p99 jumped. Late samples count in the
    cumulative histogram only."""
    w = WindowedHistogram(10_000, 60)
    now = 6_000_000
    w.record(5_000, now, now)
    assert w.record(900_000, now - 600_000, now) == "late"
    assert w.window(now, 10_000).total == 1 and w.cumulative.total == 2


class _WatchedLock:
    """A shard lock that says when somebody comes for it."""

    def __init__(self, on_enter=None):
        self.lock = threading.Lock()
        self.wanted = threading.Event()
        self.on_enter = on_enter

    def __enter__(self):
        self.wanted.set()
        if self.on_enter:
            self.on_enter()
        self.lock.acquire()

    def __exit__(self, *_):
        self.lock.release()


def _move_while_waiting(call):
    """Run ``call(service)`` on a thread that waits for shard 5 while series "s" moves to shard 2.

    Returns ``(old shard's lock was free while the call waited for the new one, what the call returned)``.
    """
    svc = LatencyService(FakeClock(0), Config())
    svc.ingest("s", "h", [1.0])
    svc.move_series("s", 5)
    src, dst = svc.shards[5], svc.shards[2]
    src.lock, dst.lock = _WatchedLock(), _WatchedLock()
    result = []
    src.lock.lock.acquire()
    dst.lock.lock.acquire()
    thread = threading.Thread(target=lambda: result.append(call(svc)), daemon=True)
    thread.start()
    assert src.lock.wanted.wait(30)
    dst.series["s"] = src.series.pop("s")
    svc.shard_map.move("s", 2)
    src.lock.lock.release()
    dst.lock.wanted.wait(2)  # comes at once when the call follows the series
    free = src.lock.lock.acquire(timeout=2)
    dst.lock.lock.release()
    thread.join(30)
    return free, result[0]


def test_an_ingest_that_follows_a_moved_series_must_let_go_of_the_old_shard():
    """Bug: an ingest that found its series moved tried again *inside* the ``with`` block, so it
    waited for the new shard's lock while it held the old one. A move needs both locks and may
    hold the new one while it waits for the old one: both waited for ever, and every later
    request for the two shards (and every scrape of /metrics) hung with them."""
    free, result = _move_while_waiting(lambda svc: svc.ingest("s", "h", [2.0]))
    assert free, "the ingest still holds the old shard's lock"
    assert result.status == "ok" and result.shard == 2


def test_a_query_during_a_move_must_not_say_that_the_series_is_unknown():
    """Bug: a query looked up the shard, waited for its lock and read it without asking again
    whether the series still lived there. During a rebalance, dashboards got 404 for a series
    that exists."""
    _, result = _move_while_waiting(lambda svc: svc.query("s"))
    assert result is not None and result["count"] == 1 and result["shard"] == 2


def test_a_scrape_during_a_move_lists_every_series_once():
    """Bug: /metrics read the shards one after the other. A series that moved from a shard already
    read to one not read yet was listed twice, and Prometheus refuses a scrape with a
    duplicate series (a move the other way made it disappear). A move now waits for the scan."""
    svc = LatencyService(FakeClock(0), Config())
    svc.ingest("s", "h", [1.0])
    svc.move_series("s", 1)
    svc.ingest("filler", "h", [1.0])
    done = threading.Event()
    movers = []

    def move_once():
        if not movers:
            movers.append(threading.Thread(target=lambda: (svc.move_series("s", 6), done.set()), daemon=True))
            movers[0].start()
            done.wait(0.3)  # an unprotected move finishes at once; a protected one waits for the scan

    svc.shards[3].lock = _WatchedLock(on_enter=move_once)
    names = [labels["series"] for labels, *_ in svc._expose_series()]
    assert names == ["filler", "s"]
    assert done.wait(30) and svc.query("s")["shard"] == 6


def test_ms_to_us_truncation_loses_a_microsecond():
    """Bug: int(ms x 1000) turned 1.001 ms into 1000 us (1.001 x 1000 = 1000.9999999999999), so
    exact values landed in the wrong bucket and the SLO threshold check was off by one. ms_to_us
    rounds."""
    assert int(1.001 * 1000) == 1000
    assert ms_to_us(1.001) == 1001 and ms_to_us(1.005) == 1005
