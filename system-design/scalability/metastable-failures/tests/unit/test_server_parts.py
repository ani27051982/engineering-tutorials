"""Unit: metrics text, the tables, the claims, and the pieces of ``make run``.

Author: Animesh Kumar Dubey
"""

from collections import deque
from types import SimpleNamespace

import pytest

from metastable import demo, tables
from metastable.breaker import CircuitBreaker
from metastable.guard import Guard
from metastable.levers import DirectFleet
from metastable.metrics import Requests, _line, expose, parse
from metastable.scenarios import SCENARIOS
from metastable.store import Notebook, Recovery
from metastable.watching import STATES
from tests.helpers import small_shop

pytestmark = pytest.mark.unit


def test_metric_lines_and_back():
    text = "\n".join(["# HELP x y", _line("a_total", {"b": "c", "d": "e"}, 3), _line("f", {}, 0.25), ""])
    assert parse(text) == {'a_total{b="c",d="e"}': 3.0, "f": 0.25}
    requests = Requests()
    requests.count("shop", 200)
    requests.count("shop", 200)
    assert requests.samples() == [({"service": "shop", "status": "200"}, 2)]


class Board:
    """A small shop whose counters the test sets, each to another number, and a guard that has looked at it."""

    def __init__(self, breaker=None):
        self.shop = shop = small_shop(price_workers=5, db_limit=6)
        self.book = Notebook()
        self.guard = Guard("guard-1", shop.settings, DirectFleet(shop), self.book, lambda: shop.loop.now)
        self.live = SimpleNamespace(loop=shop.loop, gateway=shop.gateway, service=shop.service, prices=shop.prices, notebook=self.book, guards=[self.guard])
        shop.service.breaker = breaker

    def read(self):
        text = expose(self.live, self.requests)
        types = dict(line.split()[2:4] for line in text.splitlines() if line.startswith("# TYPE"))
        assert [line.split()[2] for line in text.splitlines() if line.startswith("# HELP")] == list(types)
        return parse(text), types

    requests = Requests()


def test_metrics_show_every_number_under_its_own_name():
    board = Board(breaker := CircuitBreaker(2, 1.0, 5.0))
    shop, guard = board.shop, board.guard
    for second in (1.0, 2.0):
        shop.loop.run_until(second)
        guard.round()
    shop.loop.run_until(9.5)
    shop.gateway.count.update({"offered": 1_000_101, "again": 102, "ok": 103, "no_such_product": 104, "rate_limit": 105, "limited": 106, "full": 107,
                               "busy": 108, "breaker_open": 109, "down": 110, "database": 111, "dropped": 112, "too_late": 113})
    shop.gateway.inside, shop.gateway.limit = 114, 11.5
    shop.service.count.update({"attempts": 115, "retries": 116, "timeouts": 117})
    shop.prices.count.update({"late_rows": 118, "old": 119, "hits": 120, "misses": 121})
    shop.prices.station.stats.done, shop.database.station.stats.done = 122, 123
    shop.prices.station.waiting, shop.database.station.waiting = deque(range(124)), deque(range(125))
    shop.prices.station.away, shop.database.station.away = 1, 3
    shop.prices.cache.asked.update({"p-001": 1, "p-002": 3})
    shop.prices.cache.fill("p-001", shop.database.rows["p-001"], 9.5)
    breaker.opened, breaker._open_until = 126, 11.0
    guard.state, board.book.term, board.book.recovery = "stuck", 127, Recovery("warm")
    limits = guard.judge.capacity()
    assert limits.advertised > 2 * limits.hidden
    seen, types = board.read()
    pages = {"ok": 103, "no_such_product": 104, "rate_limit": 105, "limited": 106, "full": 107, "busy": 108, "breaker_open": 109,
             "down": 110, "database": 111, "dropped": 112, "too_late": 113}
    assert seen == {
        **{f'pages_total{{result="{name}"}}': n for name, n in pages.items()}, "pages_offered_total": 1_000_101, "pages_again_total": 102,
        "pages_inside": 114, "gateway_limit": 11.5, "attempts_total": 115, "retries_total": 116, "timeouts_total": 117, "late_rows_total": 118,
        "old_prices_total": 119, 'cache_lookups_total{result="hit"}': 120, 'cache_lookups_total{result="miss"}': 121,
        'work_done_total{station="price"}': 122, 'work_done_total{station="database"}': 123, 'waiting{station="price"}': 124,
        'waiting{station="database"}': 125, 'workers{station="price"}': 4, 'workers{station="database"}': 3, "cache_warm_share": 0.25,
        **{f'breaker_state{{state="{name}"}}': name == "open" for name in ("none", "closed", "open", "half_open")}, "breaker_opened_total": 126,
        **{f'guard_state{{state="{name}"}}': name == "stuck" for name in STATES}, "guard_term": 127, "guard_on": 1, "recovery_running": 1,
        "guard_seconds_since_look": 7.5, 'capacity_pages{kind="advertised"}': pytest.approx(limits.advertised),
        'capacity_pages{kind="hidden"}': pytest.approx(limits.hidden)}
    assert types == {name: "counter" if name.endswith("_total") else "gauge" for name in types}
    assert {name.partition("{")[0] for name in seen} | {"http_requests_total"} == set(types)


def test_metrics_of_a_guard_that_is_off_and_has_seen_nothing():
    board = Board()
    board.guard.on, board.shop.database.up = False, False
    board.shop.loop.run_until(4.0)
    seen, types = board.read()
    assert (seen["guard_on"], seen["recovery_running"], seen["guard_seconds_since_look"], seen["gateway_limit"]) == (0, 0, 4, -1)
    assert seen['breaker_state{state="none"}'] == 1 and seen["breaker_opened_total"] == 0 and seen['workers{station="database"}'] == 0
    assert "capacity_pages" in types and not [name for name in seen if name.startswith("capacity_pages")]


def test_every_scenario_has_tables_and_claims(golden):
    assert set(SCENARIOS) == set(tables.TABLES) == set(demo.CLAIMS)
    lines = []
    assert demo.show(SCENARIOS, golden, lines.append)
    assert sum(line.startswith("[ok]") for line in lines) == sum(map(len, demo.CLAIMS.values()))


def test_a_claim_that_does_not_hold_is_shown_and_fails(golden):
    data = golden("together")
    data["rows"][0]["measured"] = 99.0
    lines = []
    assert not demo.show(["together"], lambda name: data, lines.append)
    assert "[FAIL] the factors multiply" in lines


def test_the_demo_fails_the_build_with_a_claim(monkeypatch, golden, capsys):
    monkeypatch.setattr(demo, "SCENARIOS", {"together": lambda: golden("together"), "day": None})
    assert demo.main() == 0
    monkeypatch.setitem(demo.CLAIMS, "together", [("never", lambda d: False)])
    assert demo.main() == 1 and "[FAIL] never" in capsys.readouterr().out


def test_how_an_end_is_written():
    assert tables._end({"verdict": "slowly", "seconds": 7}) == "7 s"
    assert tables._end({"verdict": "stuck"}) == "**stuck**"
    assert tables._end({"verdict": "stuck", "served_at_the_end_pct": 40}) == "**down**, 40% served"
    assert tables._end({"verdict": "stuck", "served_at_the_end_pct": 93}).startswith("93% served")
    door = {"verdict": "stuck", "served_at_the_end_pct": 85, "refused_at_the_end_pct": 15, "line_at_the_end_s": 0.2}
    assert tables._end(door) == "85% served, the door refuses the rest"
    assert tables._end({**door, "line_at_the_end_s": 1.0}) == "**down**, 85% served"  # something waits: that is another case
    assert tables._end({**door, "refused_at_the_end_pct": 5}) == "**down**, 85% served"  # and here a tenth fails inside
    assert tables._n(None) == "none" and tables._n(1200.0) == "1,200" and tables._n(2.5) == "2.5"
