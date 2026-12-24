"""Unit tests of the metrics text, the histogram and the log lines.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from cachecheck.metrics import Family, Histogram, expose, log_event, parse_metrics

pytestmark = pytest.mark.unit


def test_a_family_prints_help_type_labels_and_plain_numbers():
    family = Family("things_total", "counter", "all things", [({}, 3.0), ({"kind": 'a"b\\c\nd'}, 0.25)])
    assert family.lines() == ["# HELP things_total all things", "# TYPE things_total counter", "things_total 3",
                              'things_total{kind="a\\"b\\\\c\\nd"} 0.25']


def test_the_histogram_is_cumulative_and_ends_at_infinity():
    histogram = Histogram("wait_seconds", "waiting")
    for seconds in (0.0005, 0.003, 9.0):
        histogram.observe(seconds)
    parsed = parse_metrics(expose([histogram]))
    assert parsed['wait_seconds_bucket{le="0.0005"}'] == 1
    assert parsed['wait_seconds_bucket{le="0.005"}'] == 2
    assert parsed['wait_seconds_bucket{le="2.5"}'] == 2
    assert parsed['wait_seconds_bucket{le="+Inf"}'] == parsed["wait_seconds_count"] == 3
    assert parsed["wait_seconds_sum"] == pytest.approx(9.0035)


def test_a_log_line_is_one_json_object_with_the_event_first(caplog):
    logger = logging.getLogger("cachecheck.test")
    with caplog.at_level(logging.INFO, logger="cachecheck.test"):
        log_event(logger, "state_changed", new="ok", delay_ms=3)
    assert caplog.messages == ['{"event": "state_changed", "delay_ms": 3, "new": "ok"}']
    assert json.loads(caplog.messages[0])["new"] == "ok"
