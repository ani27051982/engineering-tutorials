"""Unit tests for log aggregation (microservices/logaggregation).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.logaggregation import (
    Aggregator,
    LogLevel,
    LogQuery,
    LogRecord,
    ServiceLogger,
    format_json_line,
    format_key_value_line,
    parse_json_line,
    parse_key_value_line,
    parse_line,
)
from tests.helpers import FakeClock

pytestmark = pytest.mark.unit


def test_json_line_becomes_a_record_with_string_fields() -> None:
    rec = parse_line("orders", '{"ts":1000,"level":"info","msg":"created","order_id":42,"vip":false}')
    assert rec == LogRecord(1000, "orders", LogLevel.INFO, "created", {"order_id": "42", "vip": "false"})


def test_key_value_line_becomes_the_same_shape() -> None:
    rec = parse_line("payments", 'ts=1000 level=INFO msg=created order_id=42 vip=false')
    assert rec == LogRecord(1000, "payments", LogLevel.INFO, "created", {"order_id": "42", "vip": "false"})


def test_key_value_quoting_and_escapes() -> None:
    rec = parse_key_value_line("s", r'ts=1 level=WARN msg="a \"b\" c\\d\ne" empty="" bare=x=y')
    assert rec is not None
    assert rec.message == 'a "b" c\\d\ne'
    assert rec.fields == {"empty": "", "bare": "x=y"}


@pytest.mark.parametrize(
    "line",
    [
        "",
        "   ",
        "ts=1 level=INFO",  # no msg
        "level=INFO msg=x",  # no ts
        "ts=1 level=TRACE msg=x",
        "ts=1x level=INFO msg=x",
        "ts=1 level=INFO msg=x stray",
        'ts=1 level=INFO msg="open',
        'ts=1 level=INFO msg="a"b',
        r'ts=1 level=INFO msg="bad \t escape"',
        'ts=1 level=INFO msg=x 9key=v',
        'ts=1 level=INFO msg=a"b',
        '{"ts":1,"level":"INFO","msg":"x","f":1.5}',
        '{"ts":1,"level":"INFO","msg":"x","f":[1]}',
        '{"ts":1,"level":"INFO","msg":"x","f":null}',
        '{"ts":1,"level":"INFO","msg":42}',
        '{"ts":-1,"level":"INFO","msg":"x"}',
        '{"ts":1,"level":"INFO","msg":"x"} trailing',
        '{"ts":NaN,"level":"INFO","msg":"x"}',
        '{"ts":1,"level":"INFO","msg":"x","n":1234567890123456789}',
    ],
)
def test_unparseable_lines_return_none(line: str) -> None:
    assert parse_line("s", line) is None


def test_json_parser_accepts_whitespace_and_eighteen_digit_integers() -> None:
    rec = parse_json_line("s", '{ "ts" : 5 , "level" : "ERROR" , "msg" : "x" , "n" : -123456789012345678 }')
    assert rec is not None and rec.fields == {"n": "-123456789012345678"}


def test_formatters_round_trip() -> None:
    fields = {"z": "last", "a": "with space", "q": 'say "hi"', "e": ""}
    for line in (format_json_line(7, "WARN", "multi\nline", fields), format_key_value_line(7, "WARN", "multi\nline", fields)):
        assert parse_line("s", line) == LogRecord(7, "s", LogLevel.WARN, "multi\nline", fields)
    assert format_key_value_line(1, LogLevel.INFO, "ok", {"b": "2", "a": "1"}) == "ts=1 level=INFO msg=ok a=1 b=2"
    assert format_json_line(1, "info", "ok", {}) == '{"ts":1,"level":"INFO","msg":"ok"}'


def test_service_logger_writes_through_the_sink() -> None:
    lines: list[tuple[str, str]] = []
    clock = FakeClock(50)
    logger = ServiceLogger("orders", "json", clock, lambda s, line: lines.append((s, line)))
    logger.log("INFO", "created", {"order_id": "1"})
    assert lines == [("orders", '{"ts":50,"level":"INFO","msg":"created","order_id":"1"}')]
    with pytest.raises(ValueError):
        ServiceLogger("orders", "xml", clock, lambda s, line: None)


def build() -> Aggregator:
    agg = Aggregator()
    agg.ingest("orders", '{"ts":300,"level":"INFO","msg":"c","cid":"1"}')
    agg.ingest("payments", "ts=100 level=ERROR msg=a cid=1")
    agg.ingest("orders", "ts=200 level=DEBUG msg=b cid=2")
    agg.ingest("gateway", "ts=200 level=WARN msg=b2 cid=1")
    return agg


def messages(records: list[LogRecord]) -> list[str]:
    return [r.message for r in records]


def test_ingest_counts_dropped_lines_and_keeps_arrival_order() -> None:
    agg = build()
    assert agg.ingest("orders", "nonsense") is False
    assert agg.dropped_count() == 1
    assert messages(agg.records()) == ["c", "a", "b", "b2"]


def test_query_sorts_by_time_then_arrival() -> None:
    assert messages(build().query()) == ["a", "b", "b2", "c"]


def test_query_filters_combine_with_and() -> None:
    agg = build()
    assert messages(agg.query(LogQuery(service="orders"))) == ["b", "c"]
    assert messages(agg.query(LogQuery(min_level="warn"))) == ["a", "b2"]
    assert messages(agg.query(LogQuery(from_ts=200, to_ts=300))) == ["b", "b2"]
    assert messages(agg.query(LogQuery(fields={"cid": "1"}, min_level=LogLevel.INFO))) == ["a", "b2", "c"]
    assert agg.query(LogQuery(fields={"cid": "9"})) == []


def test_invalid_queries_raise() -> None:
    with pytest.raises(ValueError):
        build().query(LogQuery(min_level="TRACE"))
    with pytest.raises(ValueError):
        build().query(LogQuery(from_ts=5, to_ts=4))


def test_count_by_level_includes_zero_counts() -> None:
    agg = build()
    assert agg.count_by_level() == {LogLevel.DEBUG: 1, LogLevel.INFO: 1, LogLevel.WARN: 1, LogLevel.ERROR: 1}
    assert agg.count_by_level(LogQuery(service="orders")) == {
        LogLevel.DEBUG: 1, LogLevel.INFO: 1, LogLevel.WARN: 0, LogLevel.ERROR: 0}
