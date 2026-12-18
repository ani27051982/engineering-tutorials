"""Unit tests for the service that ``make run`` serves: both stores, time, retention, metrics.

Author: Animesh Kumar Dubey
"""

import pytest

from stores.clock import FakeClock
from stores.metrics import parse_prometheus_text
from stores.rollup import DAY_MS, HOUR_MS, MINUTE_MS
from stores.service import Config, StoresService
from stores.tsdb import QueryLimitError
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
                   "rejected": {"out_of_bounds": 1, "duplicate_conflict": 1, "series_limit": 0, "invalid": 0}}
    m = metrics(svc)
    assert m['tsdb_samples_rejected_total{reason="duplicate_conflict"}'] == 1
    assert m["tsdb_samples_appended_total"] == 3 and m["tsdb_samples_duplicate_total"] == 1


@pytest.mark.parametrize("bad", [
    [{"labels": {"job": "x"}, "samples": [[1, 1]]}],
    [{"labels": {"__name__": "m"}, "samples": [[1.5, 1]]}],
    [{"labels": {"__name__": "m"}, "samples": [[1, "x"]]}],
    [{"labels": {"__name__": "m"}, "samples": [[True, 1]]}],
])
def test_malformed_writes_are_refused_before_any_sample_is_stored(bad):
    svc, _ = make()
    with pytest.raises((ValueError, KeyError, TypeError)):
        svc.write(bad)
    assert svc.tsdb.active_series == 0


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
    svc.write([series("g", [(T0 + i * 10_000, 1.0) for i in range(361)])])
    out = svc.query("max_over_time(g[5m])", start=T0 + 5 * MINUTE_MS, end=T0 + HOUR_MS, step=5 * MINUTE_MS)
    assert out["tier"] == "raw" and len(out["data"]["result"][0]["values"]) == 12


def test_old_range_queries_read_rollups_and_refuse_percentiles():
    svc, clock = make()
    for h in range(6):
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


@pytest.mark.parametrize("doc", [{"id": ""}, {"title": "x"}, {"id": "a", "version": 0}, {"id": "a", "version": True}])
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
