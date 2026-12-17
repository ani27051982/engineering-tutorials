"""Unit tests for the metrics module: counters, gauges, histogram, Prometheus text, logs.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from notifications.metrics import Histogram, Registry, log_event, parse_prometheus_text

pytestmark = pytest.mark.unit


def test_counter_with_labels_and_total():
    reg = Registry()
    c = reg.counter("sends_total", "sends", ("channel",))
    c.inc(channel="sms")
    c.inc(2, channel="push")
    assert c.value(channel="sms") == 1 and c.value(channel="push") == 2 and c.total() == 3
    with pytest.raises(ValueError):
        c.inc(-1, channel="sms")
    with pytest.raises(ValueError):
        c.inc(wrong="x")


def test_labelled_callback_gauge_reads_the_source_at_scrape_time():
    source = {"sent": 1, "queued": 4}
    reg = Registry()
    g = reg.gauge("deliveries", "by status", ("status",), fn=lambda: {(k,): v for k, v in source.items()})
    assert g.value(status="queued") == 4
    source["sent"] = 7
    text = reg.expose()
    assert 'deliveries{status="sent"} 7' in text and 'deliveries{status="queued"} 4' in text
    with pytest.raises(TypeError):
        g.set(1, status="sent")


def test_unlabelled_series_exists_at_zero_before_any_increment():
    reg = Registry()
    reg.counter("crashes_total", "worker crashes")
    assert parse_prometheus_text(reg.expose()) == {"crashes_total": 0.0}


def test_histogram_buckets_are_cumulative_and_quantiles_exact():
    h = Histogram("lat", "latency", buckets=(1, 10, 100), window=None)
    for v in [0.5, 2, 3, 50, 500]:
        h.observe(v)
    lines = h.expose()
    assert 'lat_bucket{le="1"} 1' in lines and 'lat_bucket{le="10"} 3' in lines
    assert 'lat_bucket{le="100"} 4' in lines and 'lat_bucket{le="+Inf"} 5' in lines
    assert h.quantile(0.5) == 3 and h.quantile(0.99) == 500 and h.count == 5
    assert h.percentiles() == {"p50": 3, "p95": 500, "p99": 500}


def test_histogram_quantile_of_single_sample_and_empty():
    h = Histogram("lat", "latency")
    assert h.quantile(0.99) == 0.0
    h.observe(0.25)
    assert h.quantile(0.01) == h.quantile(0.99) == 0.25


def test_label_values_are_escaped():
    reg = Registry()
    reg.counter("errors_total", "errors", ("reason",)).inc(reason='say "hi"\nnow')
    assert 'errors_total{reason="say \\"hi\\"\\nnow"} 1' in reg.expose()


def test_duplicate_metric_names_are_rejected():
    reg = Registry()
    reg.counter("x_total", "x")
    with pytest.raises(ValueError):
        reg.gauge("x_total", "x")


def test_log_event_is_one_json_line_with_request_id_first(caplog):
    logger = logging.getLogger("test.notifications")
    with caplog.at_level(logging.INFO, logger="test.notifications"):
        line = log_event(logger, "http_request", "req-1", status=202, notification_id="n1")
    record = json.loads(line)
    assert list(record)[:2] == ["event", "request_id"]
    assert record["request_id"] == "req-1" and record["notification_id"] == "n1"
    assert caplog.records[-1].getMessage() == line
