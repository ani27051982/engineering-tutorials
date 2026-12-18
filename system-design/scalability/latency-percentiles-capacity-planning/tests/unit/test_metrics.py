"""Unit: the metrics module (counters, gauges, histograms, histogram families, Prometheus text, JSON logs).

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from latency.metrics import Histogram, Registry, log_event, parse_prometheus_text

pytestmark = pytest.mark.unit


def test_counter_with_labels_and_total():
    reg = Registry()
    c = reg.counter("hits_total", "hits", ("node",))
    c.inc(node="a")
    c.inc(2, node="b")
    assert c.value(node="a") == 1 and c.value(node="b") == 2 and c.total() == 3
    with pytest.raises(ValueError):
        c.inc(-1, node="a")
    with pytest.raises(ValueError):
        c.inc(wrong="x")


def test_gauge_set_and_callback():
    reg = Registry()
    g = reg.gauge("entries", "entries")
    g.set(5)
    assert g.value() == 5
    size = [3]
    cb = reg.gauge("live", "live", fn=lambda: size[0])
    size[0] = 7
    assert cb.value() == 7
    assert "live 7" in reg.expose()


def test_histogram_percentiles_are_exact_nearest_rank():
    h = Histogram("lat", "latency", window=None)
    for v in range(1, 101):  # 1 .. 100
        h.observe(v / 1000)
    assert h.percentiles() == {"p50": 0.05, "p95": 0.095, "p99": 0.099}
    assert h.count == 100 and h.sum == pytest.approx(5.05)


def test_histogram_window_keeps_only_recent_samples():
    h = Histogram("lat", "latency", window=3)
    for v in (10.0, 0.1, 0.2, 0.3):
        h.observe(v)
    assert h.quantile(1.0) == 0.3  # the old 10 s outlier left the window
    assert h.count == 4  # but every observation is still counted


def test_prometheus_text_has_help_type_and_cumulative_buckets():
    reg = Registry()
    reg.counter("requests_total", "all requests", ("route",)).inc(route="/x")
    h = reg.histogram("latency_seconds", "latency", buckets=(0.1, 1.0))
    for v in (0.05, 0.5, 5.0):
        h.observe(v)
    text = reg.expose()
    assert "# HELP requests_total all requests\n# TYPE requests_total counter" in text
    assert "# TYPE latency_seconds histogram" in text
    parsed = parse_prometheus_text(text)
    assert parsed['requests_total{route="/x"}'] == 1
    assert parsed['latency_seconds_bucket{le="0.1"}'] == 1
    assert parsed['latency_seconds_bucket{le="1"}'] == 2
    assert parsed['latency_seconds_bucket{le="+Inf"}'] == 3
    assert parsed["latency_seconds_count"] == 3
    assert parsed["latency_seconds_sum"] == pytest.approx(5.55)


def test_callback_counter_and_zero_series():
    reg = Registry()
    seen = [4]
    reg.counter("evictions_total", "evictions", fn=lambda: seen[0])
    reg.counter("retries_total", "retries")
    parsed = parse_prometheus_text(reg.expose())
    assert parsed == {"evictions_total": 4, "retries_total": 0}


def test_registry_refuses_duplicate_names():
    reg = Registry()
    reg.counter("x", "x")
    with pytest.raises(ValueError):
        reg.gauge("x", "x")


def test_log_event_writes_one_json_line_with_request_id(caplog):
    logger = logging.getLogger("test.metrics")
    with caplog.at_level(logging.INFO, logger="test.metrics"):
        line = log_event(logger, "timeline_miss", "req-7", user="bo", rebuild_ms=2.5)
    record = json.loads(caplog.records[-1].getMessage())
    assert record == {"event": "timeline_miss", "request_id": "req-7", "rebuild_ms": 2.5, "user": "bo"}
    assert list(record)[:2] == ["event", "request_id"]
    assert caplog.records[-1].getMessage() == line


def test_histogram_family_emits_labelled_cumulative_buckets_from_a_callback():
    reg = Registry()
    rows = [({"series": "checkout"}, [(0.01, 3), (0.1, 5)], 0.42, 6)]
    reg.histogram_family("ingested_latency_seconds", "ingested", ("series",), lambda: rows)
    text = reg.expose()
    assert "# TYPE ingested_latency_seconds histogram" in text
    parsed = parse_prometheus_text(text)
    assert parsed['ingested_latency_seconds_bucket{series="checkout",le="0.01"}'] == 3
    assert parsed['ingested_latency_seconds_bucket{series="checkout",le="0.1"}'] == 5
    assert parsed['ingested_latency_seconds_bucket{series="checkout",le="+Inf"}'] == 6
    assert parsed['ingested_latency_seconds_count{series="checkout"}'] == 6
    assert parsed['ingested_latency_seconds_sum{series="checkout"}'] == pytest.approx(0.42)
    rows.clear()
    assert "ingested_latency_seconds_bucket" not in reg.expose()  # read at scrape time


def test_label_values_are_escaped():
    reg = Registry()
    reg.counter("c_total", "c", ("path",)).inc(path='a"b\\c')
    assert 'c_total{path="a\\"b\\\\c"} 1' in reg.expose()
