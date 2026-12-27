"""Unit: the people, the experiments, and the small parts of the examples.

The golden files hold the results of whole examples. Here are the pieces, with numbers that can be checked by hand.

Author: Animesh Kumar Dubey
"""

import inspect

import pytest

from metastable.settings import FULL, USUAL
from metastable.sim import day, drill, early, fixes, front, lab, loops
from metastable.sim.lab import Shock, experiment, follow, spread, start, strike
from metastable.sim.people import People, hit_ratio
from tests.helpers import small_shop

pytestmark = pytest.mark.unit


def test_people_come_at_their_rate_and_the_same_way_every_time():
    counts = []
    for _ in range(2):
        shop, crowd, watch = start(USUAL, 50.0, seed=3)
        shop.loop.run_until(60)
        counts.append([r["visits"] for r in watch.rows])
    assert counts[0] == counts[1] and 2_800 < sum(counts[0]) < 3_200


def test_the_rate_can_change_and_nobody_comes_at_zero():
    shop, crowd, _ = start(USUAL, 50.0)
    shop.loop.run_until(10)
    crowd.set_rate(0.0)
    shop.loop.run_until(20)
    assert not any(crowd.seconds[n].visits for n in crowd.seconds if n >= 10)


def test_people_reload_only_as_often_as_they_are_told():
    shop = small_shop(in_flight=0)
    crowd = People(shop, 5.0, reloads=2)
    shop.loop.run_until(20)
    crowd.set_rate(0.0)
    shop.loop.run_until(30)
    seconds = crowd.seconds.values()
    assert sum(s.pages for s in seconds) == 3 * sum(s.visits for s in seconds)
    assert sum(s.failed for s in seconds) == sum(s.visits for s in seconds) and sum(s.refused for s in seconds) == sum(s.pages for s in seconds)


def test_a_reload_belongs_to_the_second_in_which_it_happens():
    shop = small_shop(in_flight=0)
    crowd = People(shop, 20.0, reloads=1)
    offered = [0]
    for second in range(1, 21):
        shop.loop.run_until(second)
        offered.append(shop.gateway.count["offered"])
    assert [crowd.seconds[n].pages for n in range(20)] == [after - before for before, after in zip(offered, offered[1:])]
    assert crowd.seconds[0].pages < crowd.seconds[10].pages  # nobody reloads in the first moment


def test_old_seconds_can_be_forgotten():
    shop = small_shop()
    crowd = People(shop, 2.0, keep=5)
    shop.loop.run_until(60)
    assert max(crowd.seconds) - min(crowd.seconds) <= 6


def test_the_hit_ratio_of_the_model_is_what_the_cache_reaches():
    shop, _, _ = start(USUAL, 60.0)
    shop.loop.run_until(90)
    c = shop.prices.count
    assert c["hits"] / (c["hits"] + c["misses"]) == pytest.approx(hit_ratio(60.0, 30.0, 500), abs=0.03)


def test_how_a_shop_does_at_the_end():
    shop, _, watch = start(loops.COLD.but(in_flight=10), 80.0)
    shop.loop.run_until(60)
    door = lab.at_the_end(shop, watch.rows)
    assert door["served_at_the_end_pct"] + door["refused_at_the_end_pct"] in (99, 100, 101) and door["refused_at_the_end_pct"] > 5
    assert door["line_at_the_end_s"] < 1
    stuck = experiment(loops.RETRIES, 60.0, Shock(1.0, 5.0))
    end = lab.at_the_end(stuck.shop, stuck.rows)
    assert end["served_at_the_end_pct"] == end["refused_at_the_end_pct"] == 0
    assert end["line_at_the_end_s"] == pytest.approx(stuck.rows[-1]["price_line"] / 100, rel=0.2)


@pytest.mark.parametrize("share, value", [(0.0, 1), (0.01, 1), (0.5, 50), (0.95, 95), (0.99, 99), (0.991, 100), (1.0, 100)])
def test_a_percentile_is_the_nearest_rank(share, value):
    assert fixes.percentile(list(range(100, 0, -1)), share) == value and fixes.percentile([7.0], share) == 7.0


def test_a_shock_ends_by_itself():
    shop = small_shop()
    strike(shop, Shock(1.0, 2.0, "both", flush=1.0))
    assert shop.prices.station.away == shop.database.station.away == 1
    shop.loop.run_until(2.0)
    assert shop.prices.station.away == shop.database.station.away == 0
    assert Shock(0.5, 4.0).size == 2.0


def test_the_three_verdicts():
    alone = loops.LATE
    short = experiment(alone, 60.0, Shock(1.0, 1.0))
    long = experiment(alone, 80.0, Shock(1.0, 5.0))
    stuck = experiment(loops.RETRIES, 60.0, Shock(1.0, 3.0))
    assert (short.verdict, long.verdict, stuck.verdict) == ("at once", "slowly", "stuck")
    assert long.seconds > 5 and stuck.seconds is None and stuck.failed() > 1_000 > short.failed()


def test_a_line_that_shrinks_is_not_called_stuck_only_because_it_is_long():
    slower = loops.LATE.but(**loops.SLOWER)
    result = experiment(slower, 57.0, Shock(1.0, 10.0))
    assert result.verdict == "slowly" and result.seconds > 60


def test_patience_ends():
    shop, _, watch = start(loops.LATE, 90.0)
    shop.loop.run_until(5)
    strike(shop, Shock(1.0, 10.0))
    assert follow(shop, watch, 15, longest=30) == ("stuck", None)


@pytest.mark.parametrize("load, duration", [(20.0, 12.0), (40.0, 3.0), (60.0, 3.0), (20.0, 20.0)])
def test_who_is_called_well_stays_well(load, duration):
    """The experiments stop soon after a recovery. Here it goes on for three minutes."""
    shop, _, watch = start(loops.COLD, load)
    shop.loop.run_until(5)
    strike(shop, Shock(1.0, duration, "database"))
    verdict, _ = follow(shop, watch, 5 + duration)
    assert verdict != "stuck"
    shop.loop.run_until(shop.loop.now + 180)
    last = watch.rows[-60:]
    assert sum(r["answers"] for r in last) > 0.97 * sum(r["visits"] for r in last)


def test_bisection_finds_the_danger_point():
    assert 28 < lab.hidden_capacity(loops.RETRIES, Shock(1.0, 5.0), 100 / 3) < 35


def test_spread_keeps_the_order_and_needs_no_second_processor(monkeypatch):
    assert spread((max, n, 3) for n in range(6)) == [3, 3, 3, 3, 4, 5]
    monkeypatch.setattr(lab.os, "sched_getaffinity", lambda pid: {0})
    assert spread((max, n, 1) for n in range(4)) == [1, 1, 2, 3]
    lab._quicker()
    assert lab._call(max, (1, 2)) == 2


# -- pieces of the examples ------------------------------------------------------------------------------------
def test_smallest_shock_and_its_formula():
    found, said = loops.smallest_shock(loops.RETRIES, 60.0, longest=3.0), loops.predicted_shock(loops.RETRIES, 60.0)
    assert abs(found - said) <= 0.2
    assert loops.smallest_shock(loops.LATE, 40.0, longest=1.0) is None and loops.predicted_shock(loops.LATE, 40.0) is None


def test_a_page_in_the_stuck_shop_and_the_front_door(golden):
    assert loops.one_request() == golden("one_request")
    assert front.front_door() == golden("front_door")


def test_runs_of_the_loops_have_what_the_tables_need(golden):
    run = loops._retry_run(1, 60.0, Shock(1.0, 5.0))
    assert run == golden("retries")["runs"][0]
    assert loops._cold_run(20.0, "cache lost", Shock(0.0, 1.0, "database", 1.0)) == golden("cold_cache")["runs"][0]
    assert loops._line_run("short line", "alone", 60.0) == golden("late_work")["runs"][3]
    assert loops._ratio_row(0.001) == golden("cold_cache")["ratios"][0]
    assert loops._dominoes() == golden("together")["dominoes"]
    assert loops._hidden_with("cold cache") == golden("together")["rows"][1]["measured"]


def test_squares_fixes_and_days(golden):
    square = golden("danger_map")["maps"][2]["rows"][-1]["squares"][0]
    assert fixes._square("late work", 10.0, 0.5, 2.0) == square
    rows = {r["fix"]: r for r in golden("which_fix")["rows"]}
    assert fixes._repair("every fix", "retries") == rows["every fix"]["loops"]["retries"]
    assert fixes.ordinary_day("no retries at all") == rows["no retries at all"]["day"]
    assert fixes.settings_for("no retries at all", USUAL).attempts == 1
    assert fixes.settings_for("fewer attempts: 2 instead of 3", loops.COLD).attempts == 1
    assert fixes.settings_for("every fix", loops.RETRIES).ttl == loops.ALWAYS


def test_most_of_the_price_of_every_fix_is_the_limit_on_pages_inside(monkeypatch):
    price = fixes.ordinary_day("every fix")["failed_pct"]
    monkeypatch.setitem(fixes.BUNDLES, "every fix", FULL.but(in_flight=float("inf")))
    assert fixes.ordinary_day("every fix")["failed_pct"] < price / 2


def test_hours_alarms_and_the_small_test(golden):
    d = golden("early_warning")
    assert early._hour(4) == d["hours"][4] and early._hour(2) == d["hours"][2]
    assert early.small_test() == d["small_test"]
    # One run is one run: with other customers the border is a step higher. So all examples use the same first seed.
    assert (d["small_test"]["safe"], early.small_test(seed=3)["safe"]) == (45, 50)
    assert {inspect.signature(f).parameters["seed"].default for f in (early.small_test, start, experiment)} == {1}
    name = "one of the four price servers is gone"
    assert early._surprise(name) == next(s for s in d["surprises"] if s["what"] == name)


def test_ways_out_and_guards(golden):
    right = golden("recovery_drill")["ways"][0]
    assert drill._way("the right order") == right
    d = golden("guard_alone")
    for scene in d["scenes"]:
        if scene["guard"] == "hasty" or scene["scene"].startswith("more people"):
            assert drill._scene(scene["scene"], scene["guard"]) == scene
    assert drill._patience(3) == d["patience"][1]
    assert drill._guard_dies("empty") == next(x for x in d["deaths"] if x["dies_in"] == "empty")


def acted(act):
    """A shop that has been stuck for a while, one second after somebody has done ``act``."""
    laboratory = drill.Lab()
    laboratory.shop.loop.at(5.0, strike, laboratory.shop, drill.TRIGGER)
    laboratory.run(20.0)
    act(laboratory)
    return laboratory.run(21.0)


def test_what_each_wrong_way_does_at_once():
    waiting = len(acted(drill._nothing).shop.prices.station.waiting)
    assert waiting > 1_000
    restarted = acted(drill._restart)
    assert not restarted.shop.prices.station.waiting and restarted.shop.gateway.limit == 0.001
    assert restarted.run(31.0).shop.gateway.limit is None and restarted.shop.prices.cache.warm_share(31.0) < 0.6
    more = acted(drill._more_servers).shop.prices.station
    assert more.workers == 12 and len(more.waiting) < waiting
    assert len(acted(drill._flush).shop.prices.station.waiting) == waiting
    assert len(acted(drill._empty).shop.prices.station.waiting) < 600
    together = acted(drill._all_at_once)
    assert together.shop.gateway.limit == 2.5 and together.run(30.0).shop.gateway.limit is None


def test_one_square_of_each_sweep(golden):
    d = golden("recovery_drill")
    assert drill._sweep(0.6, 1.0, True) == [r for r in d["how_fast"] if r["warm"]][-1]
    assert drill._sweep(3.0, 0.1, False) == d["how_low"][1]


def test_a_short_day_with_all_four_troubles(monkeypatch):
    monkeypatch.setattr(day, "CURVE", (10, 40, 60, 60, 60, 60))
    monkeypatch.setattr(day, "TROUBLE", {n + 1: trouble for n, trouble in enumerate(day.TROUBLE.values())})
    good = day._one_day("with every fix and the guard")
    assert good["useful_pct"] > 99 and good["down_min"] < 3
    bad = day._one_day("as usually built")
    assert [h["down_min"] > 59 for h in bad["hours"]] == [False, True, True, True, True, True]
    assert bad["hours"][5]["simulated_s"] == day.MINUTE  # it was dead before, and one minute shows that it still is
    assert bad["recoveries"] == 0 and day._by_itself(0.2, 1) and not day._by_itself(0.6, 1)


def test_every_fix_keeps_the_shop_up_near_its_advertised_capacity():
    assert experiment(FULL, 90.0, Shock(1.0, 10.0, "both", 1.0), reloads=1).verdict != "stuck"
