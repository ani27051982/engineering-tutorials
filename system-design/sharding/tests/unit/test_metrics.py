"""Unit tests for the metrics module and structured logs.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from sharding.metrics import Registry, log_event, percentile

pytestmark = pytest.mark.unit


def test_percentile_is_nearest_rank():
    values = list(range(1, 101))
    assert percentile(values, 50) == 50
    assert percentile(values, 95) == 95
    assert percentile(values, 99) == 99
    assert percentile([], 99) == 0.0
    assert percentile([7], 50) == 7


def test_counter_gauge_and_labels():
    reg = Registry()
    c = reg.counter("hits_total", "Hits.", ("route",))
    c.inc(route="/a")
    c.inc(2, route="/a")
    c.inc(route="/b")
    assert c.value(route="/a") == 3 and c.total() == 4
    with pytest.raises(ValueError):
        c.inc(-1, route="/a")
    with pytest.raises(ValueError):
        c.inc(wrong="x")
    g = reg.gauge("depth", "Depth.")
    g.set(5)
    g.dec(2)
    assert g.value() == 3
    assert reg.counter("hits_total", "Hits.", ("route",)) is c  # get-or-create


def test_histogram_buckets_are_cumulative_and_percentiles_exact():
    reg = Registry()
    h = reg.histogram("lat_seconds", "Latency.", buckets=(0.01, 0.1, 1.0))
    for v in (0.005, 0.02, 0.05, 0.5, 2.0):
        h.observe(v)
    text = reg.render()
    assert 'lat_seconds_bucket{le="0.01"} 1' in text
    assert 'lat_seconds_bucket{le="0.1"} 3' in text
    assert 'lat_seconds_bucket{le="1"} 4' in text
    assert 'lat_seconds_bucket{le="+Inf"} 5' in text
    assert "lat_seconds_count 5" in text
    assert h.percentile(50) == 0.05 and h.percentile(99) == 2.0


def test_histogram_window_is_bounded():
    reg = Registry()
    h = reg.histogram("w", "Window.")
    h._window = type(h._window)(maxlen=3)
    for v in (1.0, 1.0, 1.0, 9.0, 9.0, 9.0):
        h.observe(v)
    assert h.count == 6 and h.percentile(50) == 9.0  # only the last 3 count for percentiles


def test_prometheus_text_has_help_type_and_escaped_labels():
    reg = Registry()
    reg.counter("req_total", "Requests.", ("key",)).inc(key='a"b')
    text = reg.render()
    assert "# HELP req_total Requests." in text and "# TYPE req_total counter" in text
    assert 'req_total{key="a\\"b"} 1' in text
    assert text.endswith("\n")


def test_log_event_is_one_json_line_with_request_id(caplog):
    with caplog.at_level(logging.INFO, logger="sharding"):
        line = log_event("request_failed", "req-7", shard="s1", reason="unavailable")
    record = json.loads(line)
    assert record == {"event": "request_failed", "request_id": "req-7", "shard": "s1", "reason": "unavailable"}
    assert caplog.records[-1].getMessage() == line
