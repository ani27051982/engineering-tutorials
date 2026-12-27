"""Unit: the latency service (ingest, idempotency, windows, merging, SLO, sharding, limits, metrics).

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from latency import Config, FakeClock, LatencyService
from latency.metrics import parse_prometheus_text

pytestmark = pytest.mark.unit


@pytest.fixture
def svc():
    return LatencyService(FakeClock(1_000_000), Config())


def test_ingest_then_query_reads_your_write(svc):
    r = svc.ingest("checkout", "web-1", [float(v) for v in range(1, 101)])
    assert r.status == "ok" and r.accepted == 100
    q = svc.query("checkout")
    assert q["count"] == 100
    # answers are bucket midpoints, so within the 1/128 relative error bound
    assert q["percentiles_ms"]["p50"] == pytest.approx(50.0, rel=1 / 128)
    assert q["percentiles_ms"]["p99"] == pytest.approx(99.0, rel=1 / 128)
    assert q["method"] == "merged histogram" and q["relative_error"] == pytest.approx(1 / 128)
    assert svc.query("unknown") is None


def test_retried_batch_is_counted_once_and_a_reused_id_with_other_samples_conflicts(svc):
    first = svc.ingest("checkout", "web-1", [10.0, 20.0], batch_id="b-1")
    again = svc.ingest("checkout", "web-1", [10.0, 20.0], batch_id="b-1")
    other = svc.ingest("checkout", "web-1", [99.0], batch_id="b-1")
    assert (first.status, again.status, other.status) == ("ok", "duplicate", "conflict")
    assert again.accepted == 2 and svc.query("checkout")["count"] == 2
    # the same id from another host is another batch
    assert svc.ingest("checkout", "web-2", [10.0, 20.0], batch_id="b-1").status == "ok"


def test_batch_ids_expire_after_their_ttl(svc):
    svc.ingest("s", "h", [1.0], batch_id="b")
    svc.clock.advance(svc.config.dedupe_ttl_ms + 1)
    assert svc.ingest("s", "h", [1.0], batch_id="b").status == "ok"
    assert svc.query("s")["count"] == 2


@pytest.mark.parametrize("args,status", [
    (("bad name!", "h", [1.0]), "invalid"),
    (("s", "h", []), "invalid"),
    (("s", "h", [1.0, -2.0]), "invalid"),
    (("s", "h", [float("nan")]), "invalid"),
    (("s", "h", ["5"]), "invalid"),
    (("s", "h", [True]), "invalid"),
    (("s", "h", [1.0] * 10_001), "too_large"),
])
def test_invalid_batches_are_refused_whole(svc, args, status):
    assert svc.ingest(*args).status == status
    assert svc.query("s") is None


def test_future_timestamps_are_refused_and_late_ones_count_only_cumulatively(svc):
    now = svc.clock.now_ms()
    assert svc.ingest("s", "h", [1.0], timestamp_ms=now + 25_000).status == "future"
    assert svc.ingest("s", "h", [1.0], timestamp_ms=now + 4_000).status == "ok"
    late = svc.ingest("s", "h", [1.0, 2.0], timestamp_ms=now - 11 * 60_000)
    assert late.status == "ok" and late.late == 2 and late.accepted == 0
    assert svc.query("s")["count"] == 3
    assert svc.query("s", window_ms=600_000)["count"] == 1


def test_values_above_the_range_are_clamped(svc):
    r = svc.ingest("s", "h", [5_000_000.0])
    assert r.clamped == 1 and svc.query("s")["max_ms"] == 3_600_000.0


def test_expected_interval_adds_the_missing_samples(svc):
    r = svc.ingest("s", "h", [100.0, 1.0], expected_interval_ms=10.0)
    assert r.accepted == 2 and r.corrected_added == 9
    assert svc.query("s")["count"] == 11
    assert svc.ingest("s", "h", [1.0], expected_interval_ms=0).status == "invalid"


def test_windows_follow_event_time(svc):
    now = svc.clock.now_ms()
    svc.ingest("s", "h", [900.0] * 10, timestamp_ms=now - 300_000)
    svc.ingest("s", "h", [5.0] * 10, timestamp_ms=now)
    assert svc.query("s", (0.99,), window_ms=60_000)["percentiles_ms"]["p99"] == pytest.approx(5.0, rel=1 / 128)
    assert svc.query("s", (0.99,), window_ms=600_000)["percentiles_ms"]["p99"] > 890


def test_merged_percentile_vs_the_average_of_host_percentiles(svc):
    svc.ingest("s", "fast", [10.0] * 990)
    svc.ingest("s", "slow", [1000.0] * 10)
    q = svc.query("s", (0.99,), per_host=True)
    assert q["percentiles_ms"]["p99"] == pytest.approx(10.0, rel=1 / 128)  # 99% of requests took 10 ms
    assert q["average_of_host_percentiles_ms"]["p99"] == pytest.approx(505.0, rel=0.01)
    assert "not a percentile" in q["average_warning"]
    assert svc.query("s", (0.99,), hosts=["slow"])["percentiles_ms"]["p99"] == pytest.approx(1000, rel=0.01)


def test_stale_hosts_are_reported(svc):
    svc.ingest("s", "a", [1.0])
    svc.clock.advance(60_000)
    svc.ingest("s", "b", [1.0])
    assert svc.query("s")["stale_hosts"] == ["a"]


def test_slo_counts_good_events_from_the_histogram(svc):
    svc.ingest("s", "h", [float(v) for v in range(1, 1001)])
    r = svc.slo("s", 900.0, 0.95)
    # count_le is conservative: the bucket that straddles 900 ms (8 ms wide) is not counted
    assert 890 <= r["good"] <= 900 and r["total"] == 1000
    assert not r["meets_objective"] and r["burn_rate"] == pytest.approx((1000 - r["good"]) / 1000 / 0.05)
    assert svc.slo("nope", 1.0, 0.9) is None


def test_series_and_host_limits(svc):
    small = LatencyService(FakeClock(0), Config(max_series=2, max_hosts_per_series=1))
    assert small.ingest("a", "h", [1.0]).status == "ok"
    assert small.ingest("b", "h", [1.0]).status == "ok"
    assert small.ingest("c", "h", [1.0]).status == "series_limit"
    assert small.ingest("a", "h2", [1.0]).status == "host_limit"
    assert small.ingest("a", "h", [1.0]).status == "ok"


def test_move_series_keeps_its_data_and_dedupe(svc):
    svc.ingest("s", "h", [1.0, 2.0], batch_id="b")
    src = svc.shard_map.owner("s")
    assert svc.move_series("s", (src + 3) % 8)
    assert svc.shard_map.owner("s") == (src + 3) % 8
    assert svc.query("s")["count"] == 2 and svc.query("s")["shard"] == (src + 3) % 8
    assert svc.ingest("s", "h", [1.0, 2.0], batch_id="b").status == "duplicate"
    assert not svc.move_series("unknown", 1)


def test_move_to_a_shard_that_does_not_exist_loses_nothing(svc):
    svc.ingest("s", "h", [1.0])
    for to in (-1, 8):
        with pytest.raises(ValueError):
            svc.move_series("s", to)
    assert svc.query("s")["count"] == 1


def test_rebalance_moves_series_off_a_hot_shard():
    svc = LatencyService(FakeClock(0), Config(shards=4, shard_capacity_samples_per_s=100.0))
    names = [f"s{i}" for i in range(40)]
    hot = [n for n in names if svc.shard_map.owner(n) == 0][:4]
    for _ in range(6):
        for n in hot:
            svc.ingest(n, "h", [1.0] * 400)  # 400 samples x 6 = 40/s each over a minute
        for n in names:
            if n not in hot:
                svc.ingest(n, "h", [1.0] * 10)
        svc.clock.advance(10_000)
    before = svc.shard_view()[0]["utilisation"]
    r = svc.rebalance(target=0.7)
    assert before > 1.0 and r["applied"] >= 1
    assert max(row["utilisation"] for row in svc.shard_view()) < before
    assert all(svc.query(n)["count"] > 0 for n in hot)


def test_concurrent_ingest_of_the_same_series_counts_every_sample():
    svc = LatencyService(FakeClock(0), Config())

    def worker(k):
        for i in range(50):
            svc.ingest("s", f"h{k % 3}", [float(i + 1)] * 20, batch_id=f"w{k}-{i}")
            svc.ingest("s", f"h{k % 3}", [float(i + 1)] * 20, batch_id=f"w{k}-{i}")  # retry

    threads = [threading.Thread(target=worker, args=(k,)) for k in range(8)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert svc.query("s")["count"] == 8 * 50 * 20


def test_moves_during_ingest_and_queries_lose_no_sample():
    svc = LatencyService(FakeClock(0), Config())
    names = [f"s{i}" for i in range(4)]
    for n in names:
        svc.ingest(n, "h", [1.0])
    unknown = []

    def ingest(k):
        for i in range(400):
            svc.ingest(names[(i + k) % 4], "h", [5.0] * 3, batch_id=f"w{k}-{i}")

    def query():
        for i in range(1_000):
            if svc.query(names[i % 4], (0.99,)) is None:
                unknown.append(i)

    def move(k):
        for i in range(400):
            svc.move_series(names[i % 4], (i * 3 + k) % 8)

    threads = [threading.Thread(target=f, args=a, daemon=True)
               for f, a in ((ingest, (0,)), (ingest, (1,)), (ingest, (2,)), (query, ()), (move, (0,)), (move, (5,)))]
    for t in threads:
        t.start()
    for t in threads:
        t.join(60)
    assert not any(t.is_alive() for t in threads), "deadlock between a move and an ingest"
    assert unknown == []
    assert sum(svc.query(n)["count"] for n in names) == 4 + 3 * 400 * 3


def test_hosts_that_are_gone_give_up_their_place_and_keep_their_counts():
    svc = LatencyService(FakeClock(0), Config(max_hosts_per_series=3))
    for pod in ("pod-1", "pod-2", "pod-3"):
        assert svc.ingest("s", pod, [10.0, 20.0]).status == "ok"
    svc.clock.advance(600_000)  # their samples can still be in a window
    assert svc.ingest("s", "pod-4", [30.0]).status == "host_limit"
    assert svc.query("s")["stale_hosts"] == ["pod-1", "pod-2", "pod-3"]
    svc.clock.advance(5_001)
    assert svc.ingest("s", "pod-4", [30.0]).status == "ok"
    q = svc.query("s", (1.0,), per_host=True)
    assert (q["count"], q["hosts"], q["stale_hosts"], q["retired_hosts"]) == (7, ["pod-4"], [], 3)
    assert svc.slo("s", 25.0, 0.9)["total"] == 7 and svc.series_view()[0]["count"] == 7
    assert svc.query("s", window_ms=600_000)["count"] == 1
    assert svc.query("s", hosts=["pod-4"])["count"] == 1
    assert parse_prometheus_text(svc.registry.expose())['ingested_latency_seconds_count{series="s"}'] == 7
    assert svc.ingest("s", "pod-1", [10.0]).status == "ok" and svc.query("s")["count"] == 8


def test_batch_ids_are_dropped_when_they_expire(svc):
    home = svc.shards[svc.shard_map.owner("s")]
    for i in range(100):
        svc.ingest("s", "h", [1.0], batch_id=f"old-{i}")
    svc.clock.advance(svc.config.dedupe_ttl_ms)
    svc.ingest("s", "h", [1.0], batch_id="new")
    assert [k[2] for k in home.batches] == ["new"]


def test_expected_interval_cannot_ask_for_millions_of_samples(svc):
    svc.ingest("s", "h", [1.0])
    r = svc.ingest("s", "h", [3_600_000.0], expected_interval_ms=0.001)
    assert r.status == "too_large" and "expected_interval_ms" in r.message
    assert svc.ingest("s", "h", [3_600_000.0] * 100, expected_interval_ms=1.0).status == "too_large"
    assert svc.query("s")["count"] == 1
    assert svc.ingest("s", "h", [100_001.0], expected_interval_ms=1.0).corrected_added == 100_000  # the limit itself


def test_names_must_match_to_the_last_character(svc):
    assert svc.ingest("a\n", "h", [1.0]).status == "invalid"
    assert svc.ingest("a", "h\n", [1.0]).status == "invalid"
    assert svc.ingest("a", "h", [1.0], batch_id="b\n").status == "invalid"
    assert len(svc.ingest("x" * 100_000, "h", [1.0]).series) == 64  # not echoed (and logged) in full


def test_a_steady_rate_reads_the_same_at_every_moment_of_a_slot():
    svc = LatencyService(FakeClock(0), Config())
    readings = []
    for _ in range(180):  # 100 samples a second for 3 minutes
        svc.clock.advance(1_000)
        svc.ingest("s", "h", [1.0] * 100)
        readings.append(sum(r["samples_per_s"] for r in svc.shard_view()))
    assert min(readings[60:]) >= 99 and max(readings[60:]) <= 102


def test_a_window_is_whole_slots_with_the_current_one_included(svc):
    now = svc.clock.now_ms()  # exactly at the start of a slot
    for second in range(120):
        svc.ingest("s", "h", [1.0] * 100, timestamp_ms=now - 120_000 + second * 1_000)
    assert svc.query("s", window_ms=60_000)["count"] == 5_000  # 50 s: the sixth slot has just begun
    assert svc.query("s", window_ms=600_000)["count"] == 12_000
    with pytest.raises(ValueError):
        svc.query("s", window_ms=600_001)


def test_queueing_and_plan_helpers():
    q = LatencyService.queueing(150, 20, 4)
    assert q["utilisation"] == 0.75 and q["p99_response_ms"] == pytest.approx(120, rel=0.01)
    assert not LatencyService.queueing(300, 20, 4)["stable"]
    with pytest.raises(ValueError):
        LatencyService.queueing(1, 0, 1)
    assert LatencyService.plan_capacity({"current_peak_qps": 1000})["instances_total"] > 0
    with pytest.raises(ValueError):
        LatencyService.plan_capacity({"nope": 1})


def test_metrics_count_samples_by_result_and_expose_series_buckets(svc):
    svc.ingest("s", "h", [1.0, 2.0, 5_000_000.0], batch_id="x")
    svc.ingest("s", "h", [1.0, 2.0, 5_000_000.0], batch_id="x")
    svc.ingest("s", "h", [1.0], timestamp_ms=0)
    svc.ingest("bad name", "h", [1.0])
    m = parse_prometheus_text(svc.registry.expose())
    assert m['latency_samples_total{result="accepted"}'] == 2
    assert m['latency_samples_total{result="clamped"}'] == 1
    assert m['latency_samples_total{result="duplicate"}'] == 3
    assert m['latency_samples_total{result="late"}'] == 1
    assert m['latency_samples_total{result="rejected"}'] == 1
    assert m['latency_batches_total{result="ok"}'] == 2 and m['latency_batches_total{result="invalid"}'] == 1
    assert m['ingested_latency_seconds_count{series="s"}'] == 4
    assert m['ingested_latency_seconds_bucket{series="s",le="0.005"}'] == 3
    assert m['ingested_latency_seconds_bucket{series="s",le="+Inf"}'] == 4
    assert m["latency_series"] == 1 and m["latency_histogram_memory_bytes"] > 0
