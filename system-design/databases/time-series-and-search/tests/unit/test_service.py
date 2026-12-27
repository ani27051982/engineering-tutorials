"""Unit tests for the service that ``make run`` serves: both stores, time, retention, metrics.

Author: Animesh Kumar Dubey
"""

import pytest

from stores.clock import FakeClock
from stores.metrics import parse_prometheus_text
from stores.rollup import DAY_MS, HOUR_MS, MINUTE_MS
from stores.service import Config, StoresService
from stores.tsdb import QueryLimitError, make_labels
from stores.tsquery import QueryError

pytestmark = pytest.mark.unit

T0 = 100 * DAY_MS


def make(**cfg):
    clock = FakeClock(T0)
    return StoresService(clock, Config(**cfg)), clock


def series(name="m", samples=((T0, 1.0),), **labels):
    return {"labels": {"__name__": name, **labels}, "samples": [list(s) for s in samples]}


def metrics(svc):
    return parse_prometheus_text(svc.registry.expose())


def test_write_counts_every_outcome():
    svc, _ = make()
    out = svc.write([series(samples=[(T0 - 60_000, 1), (T0, 2)])])
    assert out["accepted"] == 2
    out = svc.write([series(samples=[(T0, 2), (T0, 3), (T0 - 30_000, 1.5), (T0 - 3 * HOUR_MS, 0)])])
    assert out == {"accepted": 1, "out_of_order": 1, "duplicates": 1,
                   "rejected": {"out_of_bounds": 1, "too_far_in_future": 0, "duplicate_conflict": 1, "series_limit": 0}}
    m = metrics(svc)
    assert m['tsdb_samples_rejected_total{reason="duplicate_conflict"}'] == 1
    assert m["tsdb_samples_appended_total"] == 3 and m["tsdb_samples_duplicate_total"] == 1


@pytest.mark.parametrize("bad", [
    [{"labels": {"job": "x"}, "samples": [[1, 1]]}],
    [{"labels": {"__name__": "m"}, "samples": [[1.5, 1]]}],
    [{"labels": {"__name__": "m"}, "samples": [[1, "x"]]}],
    [{"labels": {"__name__": "m"}, "samples": [[True, 1]]}],
    [{"labels": {"__name__": "m"}, "samples": [[T0, 1]]}, {"labels": {"__name__": "m"}, "samples": [[1 << 63, 1]]}],
])
def test_malformed_writes_are_refused_before_any_sample_is_stored(bad):
    svc, _ = make()
    with pytest.raises((ValueError, KeyError, TypeError)):
        svc.write(bad)
    assert svc.tsdb.active_series == 0


def test_samples_from_the_future_are_refused_and_do_not_move_the_head():
    """Three hours ahead (one agent's clock) used to close the current window for everybody else."""
    svc, _ = make(ts_shards=1)
    ahead = [T0 + 3 * HOUR_MS, T0 * 1_000, T0 + 10 * MINUTE_MS + 1]  # a wrong clock, microseconds, just too far
    out = svc.write([series(samples=[(t, 1.0) for t in ahead], host="fast")])
    assert out["accepted"] == 0 and out["rejected"]["too_far_in_future"] == 3 and svc.tsdb.active_series == 0
    assert svc.write([series(samples=[(T0 + 10 * MINUTE_MS, 1.0)], host="fast")])["accepted"] == 1
    assert svc.write([series(host="right")])["accepted"] == 1
    assert metrics(svc)['tsdb_samples_rejected_total{reason="too_far_in_future"}'] == 3


def test_series_limit_per_metric():
    svc, _ = make(max_series_per_metric=8)
    out = svc.write([series(user=str(u)) for u in range(20)])
    assert out["accepted"] <= 8 and out["rejected"]["series_limit"] >= 12
    assert metrics(svc)["tsdb_active_series"] == out["accepted"]


def test_instant_and_range_queries():
    svc, clock = make()
    svc.write([series("c", [(T0 + i * 10_000, i * 10.0) for i in range(31)], job="a")])
    clock.advance(300_000)
    out = svc.query('rate(c{job="a"}[5m])')
    assert out["tier"] == "raw" and out["data"]["result"] == [{"metric": {"job": "a"}, "value": [T0 + 300_000, "1.0"]}]
    rng = svc.query("max_over_time(c[1m])", start=T0 + 60_000, end=T0 + 300_000, step=60_000)
    assert rng["data"]["resultType"] == "matrix"
    assert [v for _, v in rng["data"]["result"][0]["values"]] == ["60.0", "120.0", "180.0", "240.0", "300.0"]
    with pytest.raises(QueryError):
        svc.query("rate(c")


def test_a_recent_range_with_a_coarse_step_reads_raw_until_the_rollups_cover_it():
    """choose_tier says 1m for a 1 h range at a 5 min step, but the last hours exist only as raw samples."""
    svc, clock = make()
    clock.advance(HOUR_MS)
    svc.write([series("g", [(T0 + i * 10_000, 1.0) for i in range(361)])])
    out = svc.query("max_over_time(g[5m])", start=T0 + 5 * MINUTE_MS, end=T0 + HOUR_MS, step=5 * MINUTE_MS)
    assert out["tier"] == "raw" and len(out["data"]["result"][0]["values"]) == 12


def test_old_range_queries_read_rollups_and_refuse_percentiles():
    svc, clock = make()
    for h in range(6):
        clock.advance(HOUR_MS)
        svc.write([series("lat", [(T0 + h * HOUR_MS + i * MINUTE_MS, float(i)) for i in range(60)])])
    clock.advance(20 * DAY_MS)  # older than the 15 day raw retention
    svc.write([series("other", [(clock.now_ms(), 1.0)])])
    out = svc.query("max_over_time(lat[1h])", start=T0 + HOUR_MS, end=T0 + 3 * HOUR_MS, step=HOUR_MS)
    assert out["tier"] == "1h" and out["data"]["result"][0]["values"][0][1] == "59.0"
    assert "warnings" not in out
    # a range that reaches past the newest rolled-up block says so instead of silently stopping
    recent = svc.query("max_over_time(lat[1h])", start=T0 + HOUR_MS, end=clock.now_ms(), step=DAY_MS)
    assert recent["tier"] == "1h" and "not rolled up yet" in recent["warnings"][0]
    assert svc.retention_dropped["raw_blocks"] >= 1
    with pytest.raises(QueryError, match="roll up"):
        svc.query("quantile_over_time(0.99, lat[1h])", start=T0 + HOUR_MS, end=T0 + 3 * HOUR_MS, step=HOUR_MS)
    with pytest.raises(QueryError):
        svc.query("lat", start=T0 - 1000 * DAY_MS, end=T0, step=DAY_MS)
    m = metrics(svc)
    assert m['tsdb_queries_total{result="ok"}'] == 2 and m['tsdb_queries_total{result="error"}'] == 2


def week_old_counter(**cfg):
    """30 hours of a counter scraped every 10 s, looked at a week later: raw, 1m and 1h all hold them."""
    svc, clock = make(**cfg)
    for h in range(30):
        clock.advance(HOUR_MS)
        svc.write([series("req_total", [(T0 + h * HOUR_MS + i * 10_000, (h * 360 + i) * 10.0) for i in range(360)])])
    clock.advance(7 * DAY_MS)
    return svc, clock


def test_a_dashboard_over_last_week_reads_a_tier_that_fits_its_window():
    """The step alone chose the 1h tier, where a 5 minute window holds nothing: an empty graph, without a warning."""
    svc, clock = week_old_counter()
    for q, tier, value in (("rate(req_total[5m])", "1m", 1.0), ("rate(req_total[1m])", "raw", 1.0),
                           ("rate(req_total[2h])", "1h", 1.0), ("req_total", "1m", None),
                           ("max_over_time(req_total[1h])", "1h", None),
                           ("quantile_over_time(0.5, req_total[1h])", "raw", None)):
        for offset in (0, 30 * MINUTE_MS):  # full hours and half hours
            out = svc.query(q, start=T0 + 2 * HOUR_MS + offset, end=T0 + 20 * HOUR_MS + offset, step=HOUR_MS)
            points = out["data"]["result"][0]["values"]
            assert out["tier"] == tier and len(points) == 19 and "warnings" not in out, (q, out["tier"])
            assert value is None or all(float(v) == value for _, v in points), q


def test_a_window_too_short_for_the_only_tier_left_is_said():
    svc, clock = week_old_counter()
    clock.advance(200 * DAY_MS)
    span = {"start": T0 + 2 * HOUR_MS, "end": T0 + 20 * HOUR_MS, "step": HOUR_MS}
    out = svc.query("rate(req_total[5m])", **span)
    assert out["tier"] == "1h" and out["data"]["result"] == [] and "too few" in out["warnings"][0]
    assert "warnings" not in svc.query("rate(req_total[2h])", **span)


def test_an_instant_query_older_than_raw_reads_the_rollups():
    svc, clock = week_old_counter()
    clock.advance(20 * DAY_MS)
    out = svc.query("rate(req_total[5m])", time_ms=T0 + 5 * HOUR_MS)
    assert out["tier"] == "1m" and out["data"]["result"][0]["value"][1] == "1.0"
    with pytest.raises(QueryError, match="roll up"):
        svc.query("quantile_over_time(0.5, req_total[5m])", time_ms=T0 + 5 * HOUR_MS)


def test_rollup_queries_have_limits_and_a_cost():
    svc, clock = make(max_query_series=10)
    clock.advance(HOUR_MS)
    svc.write([series(samples=[(T0 + i * MINUTE_MS, 1.0) for i in range(60)], u=str(u)) for u in range(12)])
    clock.advance(20 * DAY_MS)
    span = {"start": T0 + HOUR_MS, "end": T0 + HOUR_MS, "step": HOUR_MS}
    with pytest.raises(QueryLimitError):
        svc.query("max_over_time(m[1h])", **span)
    out = svc.query('max_over_time(m{u=~"[0-4]"}[1h])', **span)
    assert out["tier"] == "1h" and out["stats"]["series"] == 5 and out["stats"]["samples"] == 5
    assert metrics(svc)["tsdb_query_series_total"] == 5


def test_a_shard_whose_series_stopped_is_rolled_up_too():
    """Its samples stayed in the head for ever: after 15 days no tier answered for them, and
    every old range of every other metric carried a "not rolled up yet" warning."""
    svc, clock = make()
    clock.advance(HOUR_MS)
    svc.write([series("batch_job", [(T0 + i * MINUTE_MS, float(i)) for i in range(60)])])
    # The live series are on the other shards only: a newer sample on the same shard would close the window.
    stopped = next(i for i, s in enumerate(svc.tsdb.shards) if s.active_series)
    live = [str(i) for i in range(40)
            if svc.tsdb.shard_for(make_labels({"__name__": "live", "i": str(i)}), 0) != stopped]
    for _ in range(20):
        clock.advance(DAY_MS)
        svc.write([series("live", [(clock.now_ms(), 1.0)], i=i) for i in live])
    span = {"start": T0 + HOUR_MS, "end": T0 + HOUR_MS, "step": HOUR_MS}
    out = svc.query("max_over_time(batch_job[1h])", **span)
    assert out["data"]["result"][0]["values"] == [[T0 + HOUR_MS, "59.0"]] and "warnings" not in out


def test_values_keep_every_digit():
    svc, _ = make()
    svc.write([series(samples=[(T0, 1e-12)])])
    assert svc.query("m")["data"]["result"][0]["value"][1] == "1e-12"


def test_query_limit():
    svc, _ = make(max_query_series=5)
    svc.write([series(user=str(u)) for u in range(10)])
    with pytest.raises(QueryLimitError):
        svc.query("m")
    assert metrics(svc)['tsdb_queries_total{result="limit"}'] == 1


def test_document_lifecycle_and_near_real_time():
    svc, clock = make(refresh_interval_ms=1_000)
    out = svc.index_doc({"id": "d1", "title": "Kafka", "body": "partition leader"})
    assert out["result"] == "created"
    assert svc.get_doc("d1")["_source"]["title"] == "Kafka"
    assert svc.search("kafka")["total"] == 0  # not refreshed yet
    clock.advance(1_000)
    assert svc.search("kafka")["hits"][0]["_id"] == "d1"
    assert svc.index_doc({"id": "d1", "title": "Kafka", "body": "x", "version": 3})["result"] == "updated"
    assert svc.index_doc({"id": "d1", "title": "old", "body": "x", "version": 2})["result"] == "stale"
    assert svc.delete_doc("d1", refresh="true")["result"] == "deleted"
    assert svc.search("kafka")["total"] == 0
    m = metrics(svc)
    assert m['search_docs_total{result="created"}'] == 1 and m['search_docs_total{result="stale"}'] == 1


def test_wait_for_advances_the_fake_clock_to_the_refresh():
    svc, clock = make(refresh_interval_ms=1_000)
    clock.advance(250)
    svc.index_doc({"id": "d1", "body": "kafka"}, "wait_for")
    assert clock.now_ms() % 1_000 == 0 and svc.search("kafka", preference="x")["total"] == 1


def test_wait_for_also_waits_for_a_retried_write_and_for_a_delete():
    svc, clock = make(refresh_interval_ms=1_000)
    clock.advance(100)
    doc = {"id": "d1", "body": "kafka", "version": 1}
    svc.index_doc(doc)  # the answer was lost, so the client sends it again
    assert svc.index_doc(doc, "wait_for")["result"] == "noop" and svc.search("kafka")["total"] == 1
    now = clock.now_ms()
    assert svc.index_doc(doc, "wait_for")["result"] == "noop" and clock.now_ms() == now  # nothing to wait for
    assert svc.delete_doc("d1", refresh="wait_for")["result"] == "deleted"
    assert clock.now_ms() > now and all(svc.search("kafka")["total"] == 0 for _ in range(4))


def test_null_text_is_empty_text():
    svc, _ = make()
    svc.index_doc({"id": "d1", "title": None, "body": "kafka"}, "true")
    assert svc.search("none")["total"] == 0 and svc.get_doc("d1")["_source"]["title"] == ""


@pytest.mark.parametrize("doc", [{"id": ""}, {"title": "x"}, {"id": "a", "version": 0}, {"id": "a", "version": True},
                                 {"id": "a", "title": 5}, {"id": "a", "body": ["x"]}, {"id": "a", "routing": 5},
                                 {"id": "a", "routing": ""}, {"id": "a", "if_version": -1},
                                 {"id": "a", "if_version": 1, "version": 1}])
def test_bad_documents(doc):
    svc, _ = make()
    with pytest.raises(ValueError):
        svc.index_doc(doc)


def test_metrics_and_status_report_both_stores():
    svc, _ = make()
    svc.write([series(job=str(j)) for j in range(3)])
    svc.index_doc({"id": "d", "body": "x"}, "true")
    svc.search("x")
    m = metrics(svc)
    assert m["tsdb_active_series"] == 3 and m["tsdb_head_memory_bytes"] > 0
    assert m["search_shard_requests_total"] == 4 and m['search_queries_total{mode="query_then_fetch"}'] == 1
    assert svc.status() == {"status": "ok", "active_series": 3, "docs": 1}
