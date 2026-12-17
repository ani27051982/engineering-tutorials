"""Regression: every case in fixtures/regression/logaggregation.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.logaggregation import Aggregator, LogQuery, format_json_line, format_key_value_line, parse_line
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("logaggregation")


@pytest.mark.parametrize("case", FIXTURE["parse"], ids=lambda c: c["name"])
def test_parse_case(case: dict[str, Any]) -> None:
    rec = parse_line(case["service"], case["line"])
    actual = None if rec is None else {"ts": rec.timestamp_ms, "service": rec.service, "level": rec.level.name,
                                       "message": rec.message, "fields": rec.fields}
    assert actual == case["expected"]


@pytest.mark.parametrize("case", FIXTURE["format"], ids=lambda c: c["name"])
def test_format_case(case: dict[str, Any]) -> None:
    args = (case["ts"], case["level"], case["message"], case["fields"])
    assert format_json_line(*args) == case["json"]
    assert format_key_value_line(*args) == case["kv"]


@pytest.mark.parametrize("case", FIXTURE["cases"], ids=lambda c: c["name"])
def test_query_case(case: dict[str, Any]) -> None:
    agg = Aggregator()
    for service, line in case["lines"]:
        agg.ingest(service, line)
    assert agg.dropped_count() == case["expected_dropped"]
    assert {level.name: n for level, n in agg.count_by_level().items()} == case["expected_counts"]
    for q in case["queries"]:
        query = LogQuery(**q["query"])
        if q["expected"] == "error":
            with pytest.raises(ValueError):
                agg.query(query)
            continue
        got = [f"{r.timestamp_ms} {r.service} {r.level.name} {r.message}" for r in agg.query(query)]
        assert got == q["expected"], q["query"]
