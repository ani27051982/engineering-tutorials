"""Unit tests for the PromQL subset, rollups, tier choice and percentiles.

Author: Animesh Kumar Dubey
"""

import pytest

from stores.rollup import DAY_MS, HOUR_MS, MINUTE_MS, ROW_FIELDS, Rollups, choose_tier
from stores.tsdb import TSDB, Matcher, QueryCost, QueryLimitError, make_labels
from stores.tsquery import MAX_NESTING, Agg, Call, Engine, QueryError, Selector, max_resolution, parse, quantile

pytestmark = pytest.mark.unit

COUNTER = [0, 10, 20, 30, 5, 15, 25, 35, 45, 55]  # a restart after 30


def counter_db():
    db = TSDB()
    for i, v in enumerate(COUNTER):
        db.append(make_labels({"__name__": "c", "job": "a"}), i * 10_000, float(v))
    return db


def test_parser():
    e = parse('sum by (job) (rate(c{job=~"a|b",x!="y"}[5m]))')
    assert isinstance(e, Agg) and e.op == "sum" and e.by == ("job",)
    assert isinstance(e.expr, Call) and e.expr.func == "rate" and e.expr.arg.range_ms == 300_000
    assert Matcher("x", "!=", "y") in e.expr.arg.matchers
    q = parse("quantile_over_time(0.99, lat[90s])")
    assert q.param == 0.99 and q.arg.range_ms == 90_000
    assert isinstance(parse("up"), Selector)
    deep = "sum(" * MAX_NESTING + "c" + ")" * MAX_NESTING
    for bad in ("rate(c)", "sum(", "c{job=}", "nosuch(c[5m])", "c[5m]x", "", 'c{job=~"("}', deep,
                "quantile(2, c)", "quantile_over_time(1.5, c[5m])"):
        with pytest.raises(QueryError):
            parse(bad)


def test_strings_keep_their_letters_and_only_the_usual_escapes_are_read():
    def value(q):
        return parse(q).matchers[1].value

    assert value('c{city="Z\u00fcrich"}') == "Z\u00fcrich"
    assert value(r'c{path="a\\b\"c\n"}') == 'a\\b"c\n'
    assert value(r'c{host=~"api\.v1"}') == r"api\.v1"


def test_two_metrics_that_become_one_label_set_are_refused():
    """rate() drops the metric name: without the check two series were mixed into one answer."""
    db = TSDB()
    for name in ("c1", "c2"):
        for i in range(3):
            db.append(make_labels({"__name__": name, "job": "a"}), i * 10_000, float(i))
    e = Engine(db.select)
    with pytest.raises(QueryError, match="same labels"):
        e.range('rate({job="a"}[1m])', 10_000, 20_000, 10_000)
    assert len(e.instant('{job="a"}', 20_000)[0]) == 2  # a plain selector keeps the names


def test_rate_and_increase_handle_a_counter_reset():
    e = Engine(counter_db().select)
    (labels, rate), = e.instant("rate(c[2m])", 90_000)[0]
    assert labels == (("job", "a"),)  # rate drops the metric name
    assert rate == pytest.approx(85 / 90)  # 0->30, then 5 after the restart, then 5->55
    (_, inc), = e.instant("increase(c[2m])", 90_000)[0]
    assert inc == pytest.approx(85 / 90 * 120)


def test_over_time_functions_and_instant_lookback():
    e = Engine(counter_db().select)
    v = lambda q, at=90_000: e.instant(q, at)[0][0][1]  # noqa: E731
    assert v("max_over_time(c[30s])") == 55 and v("min_over_time(c[45s])") == 15
    assert v("count_over_time(c[1m])") == 6 and v("sum_over_time(c[20s])") == 100
    assert v("avg_over_time(c[20s])") == 50
    assert v("c") == 55 and v("c", 90_000 + 4 * MINUTE_MS) == 55  # 5 min lookback
    assert e.instant("c", 90_000 + 6 * MINUTE_MS)[0] == []


def test_range_query_selects_once_and_evaluates_each_step():
    calls = []
    db = counter_db()

    def source(*a):
        calls.append(a)
        return db.select(*a)

    out, _ = Engine(source).range("max_over_time(c[30s])", 30_000, 90_000, 30_000)
    assert out == [((("job", "a"),), [(30_000, 30.0), (60_000, 25.0), (90_000, 55.0)])]
    assert len(calls) == 1
    with pytest.raises(QueryError):
        Engine(source).range("c", 0, 10**9, 1)


def test_aggregations():
    db = TSDB()
    for i, (job, v) in enumerate([("a", 1), ("a", 3), ("b", 10), ("b", 30)]):
        db.append(make_labels({"__name__": "g", "job": job, "i": str(i)}), 0, float(v))
    e = Engine(db.select)
    assert e.instant("sum by (job) (g)", 0)[0] == [((("job", "a"),), 4.0), ((("job", "b"),), 40.0)]
    assert e.instant("count(g)", 0)[0] == [((), 4.0)]
    assert e.instant("max(g)", 0)[0] == [((), 30.0)]
    assert e.instant("quantile(0.5, g)", 0)[0][0][1] == pytest.approx(6.5)


def test_quantile_interpolates():
    assert quantile(0.5, [1, 2, 3, 4]) == 2.5 and quantile(0.99, [5]) == 5
    assert quantile(1.0, [3, 1, 2]) == 3 and quantile(0.0, [3, 1, 2]) == 1


def test_rollup_rows_and_counter_column_survive_a_reset():
    r = Rollups((MINUTE_MS,))
    labels = make_labels({"__name__": "c"})
    r.add(labels, [(i * 10_000, float(v)) for i, v in enumerate(COUNTER[:6])])
    r.add(labels, [(i * 10_000, float(v)) for i, v in enumerate(COUNTER[6:], start=6)])
    rows = dict(r.select(MINUTE_MS, [Matcher("__name__", "=", "c")], 0, 10**9)[0][1])
    first, second = rows[0], rows[60_000]
    assert dict(zip(ROW_FIELDS, first)) == {"count": 6, "sum": 80.0, "min": 0.0, "max": 30.0, "last": 15.0,
                                            "counter": 45.0}
    assert second[5] == 85.0  # running total 0..30, +5 after the restart, ..55
    assert r.row_count(MINUTE_MS) == 2 and r.drop_before(MINUTE_MS, 60_000) == 1


def test_a_series_without_rows_is_forgotten():
    r = Rollups((MINUTE_MS, HOUR_MS))
    for pod in range(20):  # churn: every pod lives for a minute
        r.add(make_labels({"__name__": "c", "pod": str(pod)}), [(pod * MINUTE_MS, 1.0)])
    assert r.drop_before(MINUTE_MS, 10 * MINUTE_MS) == 10
    assert len(r.rows[MINUTE_MS]) == 10 and len(r._counter_state) == 20  # the 1h rows still need their totals
    r.drop_before(HOUR_MS, HOUR_MS)
    assert len(r.rows[HOUR_MS]) == 0 and len(r._counter_state) == 10
    r.drop_before(MINUTE_MS, HOUR_MS)
    assert not r.rows[MINUTE_MS] and not r._counter_state


def test_rollup_rows_are_read_under_the_query_limits():
    r = Rollups((MINUTE_MS,))
    for pod in range(5):
        r.add(make_labels({"__name__": "c", "pod": str(pod)}), [(i * MINUTE_MS, 1.0) for i in range(10)])
    every = [Matcher("__name__", "=", "c")]
    assert len(r.select(MINUTE_MS, every, 0, HOUR_MS, max_series=5, max_rows=50)) == 5
    with pytest.raises(QueryLimitError, match="5 series"):
        r.select(MINUTE_MS, every, 0, HOUR_MS, max_series=4)
    with pytest.raises(QueryLimitError, match="49 rollup rows"):
        r.select(MINUTE_MS, every, 0, HOUR_MS, max_rows=49)


def test_rate_over_rollups_matches_rate_over_raw_and_percentiles_are_refused():
    labels = make_labels({"__name__": "c"})
    raw, r = TSDB(), Rollups((MINUTE_MS,))
    samples = [(i * 10_000, float(i * 7 if i < 300 else (i - 300) * 7)) for i in range(720)]
    for t, v in samples:
        raw.append(labels, t, v)
    r.add(labels, samples)
    at = 6 * MINUTE_MS * 10 - 1  # just before a window boundary: both see whole minutes
    q = "rate(c[30m])"
    a = Engine(raw.select).instant(q, at)[0][0][1]
    b = Engine(lambda m, s, e: (r.select(MINUTE_MS, m, s, e), QueryCost()), tier=MINUTE_MS)
    assert b.instant(q, at)[0][0][1] == pytest.approx(a, rel=0.01)
    with pytest.raises(QueryError, match="roll up"):
        b.instant("quantile_over_time(0.99, c[30m])", at)


@pytest.mark.parametrize("age,step,tier", [
    (HOUR_MS, 15_000, "raw"),
    (2 * DAY_MS, 5 * MINUTE_MS, "1m"),
    (7 * DAY_MS, HOUR_MS, "1h"),
    (30 * DAY_MS, 15_000, "1m"),
    (200 * DAY_MS, 5 * MINUTE_MS, "1h"),
    (3 * 365 * DAY_MS, DAY_MS, None),
])
def test_choose_tier(age, step, tier):
    now = 10_000 * DAY_MS
    assert choose_tier(now, now - age, step) == tier


@pytest.mark.parametrize("query,window,tier", [
    ("rate(m[5m])", 150_000, "1m"),  # an hour row never has two points inside 5 minutes
    ("sum by (pod) (rate(m[2h]))", HOUR_MS, "1h"),
    ("increase(m[1h])", 30 * MINUTE_MS, "1m"),
    ("max_over_time(m[1h])", HOUR_MS, "1h"),
    ("rate(m[1m])", 30_000, "raw"),
    ("m", 5 * MINUTE_MS, "1m"),  # a plain selector looks back 5 minutes
    ("quantile_over_time(0.99, m[1h])", 0, "raw"),  # percentiles need the samples
])
def test_the_window_of_the_query_limits_the_tier(query, window, tier):
    now = 10_000 * DAY_MS
    assert max_resolution(query) == window
    assert choose_tier(now, now - 7 * DAY_MS, HOUR_MS, max_resolution=window) == tier
