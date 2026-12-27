"""Unit: the arithmetic, checked by hand.

Author: Animesh Kumar Dubey
"""

import pytest

from metastable.formulas import attempts_on_average, attempts_sent, capacity, line_after, line_stays_useful, pages_inside, pages_per_visit, predict
from metastable.settings import FULL, USUAL
from metastable.sim.lab import Shock, hidden_capacity
from metastable.sim.loops import RETRIES

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("changes, sent", [
    ({}, 3), ({"attempts": 1}, 1), ({"attempts": 9}, 3), ({"attempts": 9, "page_deadline": 5.5}, 6),
    ({"backoff": 0.1}, 3), ({"backoff": 2.0, "backoff_cap": 2.0}, 2), ({"attempt_timeout": 0.5, "attempts": 5}, 5)])
def test_attempts_end_with_the_page(changes, sent):
    assert attempts_sent(USUAL.but(**changes)) == sent


def test_pages_per_visit():
    assert [pages_per_visit(0), pages_per_visit(1), pages_per_visit(2, 0.5)] == [1.0, 2.0, 1.75]


def test_the_two_capacities():
    both = capacity(USUAL, hit=0.8)
    assert (both.advertised, both.advertised_limit) == (100.0, "price")
    assert (both.hidden, both.hidden_limit) == (pytest.approx(25 / 3), "database")
    assert capacity(USUAL, 0.5).advertised == 50.0 and capacity(USUAL, 0.5).advertised_limit == "database"
    assert capacity(USUAL, 0.8, reloads=2).hidden == pytest.approx(25 / 6)
    assert capacity(USUAL, 1.0).hidden == pytest.approx(100 / 3)
    assert capacity(USUAL.but(slow_from=10.0, slowest=2.0), 1.0).hidden == pytest.approx(100 / 6)
    assert capacity(USUAL, 0.8, prices=20, queries=90).hidden == pytest.approx(20 / 3)


def test_a_retry_budget_is_part_of_the_formula():
    assert attempts_on_average(USUAL) == 3 and attempts_on_average(USUAL.but(retry_budget=0.1)) == 1.1
    assert attempts_on_average(USUAL.but(attempts=1, retry_budget=0.1)) == 1
    assert capacity(USUAL.but(retry_budget=0.1), 0.8, reloads=2).hidden == pytest.approx(25 / 2.2)


@pytest.mark.parametrize("budget", [0.1, 0.3])
def test_a_retry_budget_does_in_the_shop_what_the_formula_says(budget):
    s = RETRIES.but(retry_budget=budget)
    said = capacity(s, 1.0).hidden
    assert said == pytest.approx(100 / (1 + budget))
    assert 0.85 * said < hidden_capacity(s, Shock(1.0, 10.0), said) <= said


def test_the_hidden_capacity_is_never_above_the_advertised_one():
    for hit in (0.0, 0.3, 0.9, 1.0):
        for s in (USUAL, FULL, USUAL.but(attempts=1)):
            both = capacity(s, hit)
            assert both.hidden <= both.advertised


@pytest.mark.parametrize("fix", [{"drop_expired": True}, {"pass_deadline": True}, {"newest_first": True}, {"queue_cap": 0.5}, {"in_flight": 20}])
def test_a_rule_for_the_line_breaks_the_loops(fix):
    s = USUAL.but(**fix)
    assert line_stays_useful(s, 0.8, 25.0) and capacity(s, 0.8).hidden == 100.0


def test_what_does_not_break_them():
    for s in (USUAL, USUAL.but(queue_cap=2.0), USUAL.but(in_flight=26)):
        assert not line_stays_useful(s, 0.8, 25.0)
    assert capacity(USUAL.but(one_fetch=True), 0.8).hidden == pytest.approx(25 / 3)
    assert capacity(USUAL.but(one_fetch=True, late_fill=True), 0.8).hidden == pytest.approx(100 / 3)


def test_the_line_after_a_stop():
    assert line_after(load=60, attempts=1, timeout=1, rate=100, depth=1.0, duration=5) == 300
    assert line_after(60, 3, 1, 100, 1.0, 5) == 60 * (5 + 4 + 3)
    assert line_after(60, 1, 1, 100, 0.5, 5) == 50
    assert line_after(60, 1, 1, 100, 0.1, 5) == 0


def test_pages_inside():
    assert pages_inside(USUAL, 25 / 3) == 25


def ask(settings, load, duration, hit=1.0, where="price", depth=1.0, **more):
    return predict(settings, hit, load, depth, duration, where, **more)


def test_the_prediction_for_retries():
    assert ask(USUAL, 60, 1.0) == "at once"  # the line is shorter than an attempt lasts
    assert ask(USUAL, 60, 2.0) == "stuck"
    assert ask(USUAL, 30, 5.0) == "slowly" and ask(USUAL, 30, 5.0, reloads=2.0) == "stuck"
    assert ask(USUAL, 10, 5.0) == "at once"


def test_the_prediction_for_a_cold_cache():
    cold = USUAL.but(attempts=1)
    assert ask(cold, 60, 1.0, 0.86, "database") == "at once"
    assert ask(cold, 60, 8.0, 0.86, "database") == "stuck"  # the cache cools faster than the line drains
    assert ask(cold, 60, 40.0, 0.86, "database") == "stuck"  # nothing is left of the cache
    assert ask(cold, 20, 30.0, 0.76, "database") == "slowly"
    assert ask(cold, 60, 40.0, 1.0, "database") == "at once"  # a cache that never forgets needs no database
    assert ask(cold, 60, 8.0, 0.86, "both") == "stuck"
