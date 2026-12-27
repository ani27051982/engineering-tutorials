"""The failure test: THE DRILL, over real HTTP.

The shop is brought into the stuck state, the cause is taken away, and it stays down. Then the wrong way out and the
right one. After that the same on worse days: the guard is dead, the database dies in the middle of the recovery.

Author: Animesh Kumar Dubey
"""

import pytest

from tests.integration.conftest import LOAD, Stage, Street

pytestmark = pytest.mark.integration


def knock_over(s: Stage) -> Street:
    """Ten good seconds, then the cache is lost and the database stops for five seconds. Returns the customers."""
    s.warm()
    street = Street(s, LOAD)
    s.go(10)
    assert street.served(2, 10) > 0.9 and s.guards[0].state == "fragile"
    assert s.admin("POST", "lab/shock", {"seconds": 5, "flush": 1.0, "where": "database"})[0] == 200
    s.go(5)
    return street


def everything_is_repaired(s: Stage) -> bool:
    price, database = s.shop.prices.station, s.shop.database.station
    return price.away == database.away == 0 and price.slow == database.slow == 1.0 and s.shop.database.up


def close_the_street(s: Stage, street: Street) -> None:
    """Let the last customers finish and check that every request ended exactly once, with the right page."""
    street.rate = 0
    s.go(6)
    assert set(street.ended.values()) == {1} and not street.wrong
    assert s.shop.gateway.count["offered"] == len(street.ended) and s.shop.gateway.inside == 0
    assert s.shop.database.station.stats.peak_running <= s.shop.settings.db_limit


def test_the_drill(stage):
    s = stage()
    s.guards[0].on = False  # it looks, and people do the work
    street = knock_over(s)

    # The cause is gone, and the shop stays down.
    s.go(30)
    assert everything_is_repaired(s) and street.served(25, 45) == 0
    assert s.guards[0].state == "stuck"
    done = s.shop.database.station.stats.done
    s.go(5)
    assert s.shop.database.station.stats.done - done >= 45  # and the database works as hard as it can

    # The wrong way: close the door, throw the lines away, and let everybody back at once.
    s.admin("POST", "levers", {"limit": 1})
    s.go(1)
    assert s.admin("POST", "empty")[1]["thrown_away"] > 0
    s.admin("POST", "levers", {"limit": None})
    begin = s.now
    s.go(50)
    assert street.served(begin + 35, begin + 50) < 0.1 and s.guards[0].state == "stuck"

    # The right way: the operator presses the button, and the guard does the steps in their order.
    status, answer = s.admin("POST", "recover")
    assert status == 200 and answer["began"]
    assert s.admin("POST", "guard/on") == (200, {"guard": "on"})
    s.go(70)
    assert s.shop.notebook.recovery.step == "idle" and s.shop.gateway.limit is None and s.shop.service.retries_on
    assert [line["reason"] for line in list(s.guards[0].log)[:3]] == ["levers moved by operator"] * 2 + ["asked for by operator"]
    steps = list(dict.fromkeys(line["step"] for line in list(s.guards[0].log)[2:]))
    assert steps == ["cut", "no_retries", "empty", "warm", "raise", "watch", "lift", "idle"]
    begin = s.now
    s.go(20)
    assert street.served(begin, begin + 20) > 0.9
    assert {line["what"] for line in s.admin("GET", "audit", role="viewer")[1]["audit"]} >= {"POST /admin/levers", "POST /admin/recover"}
    close_the_street(s, street)


def test_the_guard_does_the_drill_alone(stage):
    s = stage()
    street = knock_over(s)
    s.go(75)
    assert s.shop.notebook.recovery.step == "idle" and s.guards[0].log[0]["reason"] == "stuck for 5 rounds"
    begin = s.now
    s.go(20)
    assert street.served(begin, begin + 20) > 0.9
    close_the_street(s, street)


def test_the_guard_is_dead_that_day_and_people_do_the_steps_by_hand(stage):
    s = stage()
    street = knock_over(s)
    s.guards.clear()  # no guard makes a round from here on
    s.go(20)
    assert street.served(25, 35) == 0

    s.admin("POST", "levers", {"limit": 1, "retries": False})
    s.go(1)
    s.admin("POST", "empty")
    s.admin("POST", "warm", {"popular": 150})
    s.go(20)
    assert s.shop.prices.cache.warm_share(s.shop.now()) > 0.5
    for limit in (4, 8, 16):
        s.admin("POST", "levers", {"limit": limit, "retries": False})
        s.go(5)
    s.admin("POST", "levers", {"limit": None, "retries": True})
    begin = s.now
    s.go(20)
    assert street.served(begin, begin + 20) > 0.9
    close_the_street(s, street)


def test_a_guard_that_dies_leaves_its_last_limit_and_nobody_waits_for_it(stage):
    s = stage()
    street = knock_over(s)
    while s.shop.notebook.recovery.step != "raise":
        s.go(1)
    limit = s.shop.gateway.limit
    s.guards.clear()
    begin = s.now
    s.go(20)
    assert s.shop.gateway.limit == limit and not s.shop.service.retries_on
    assert 0 < sum(street.good[n] for n in range(begin, begin + 20)) <= limit * 20 + 2
    close_the_street(s, street)


@pytest.mark.parametrize("step", ["cut", "empty", "raise", "lift"])
def test_another_guard_goes_on_from_the_saved_step(stage, step):
    s = stage()
    street = knock_over(s)
    s.guards.append(s.shop.new_guard("guard-2"))
    while s.shop.notebook.recovery.step != step:
        s.go(1)
    first = s.guards.pop(0)
    s.go(75)
    assert s.shop.notebook.recovery.step == "idle" and s.shop.gateway.limit is None and s.shop.notebook.term == 2
    assert {line["guard"] for line in s.guards[0].log} == {"guard-2"}

    # The first one was not dead, only asleep. Its orders are refused, and it finds out that it is not in charge.
    before = s.shop.gateway.limit
    first.round()
    assert s.shop.gateway.limit == before and s.shop.notebook.leader(s.shop.now()) == "guard-2"
    begin = s.now
    s.go(10)
    assert street.served(begin, begin + 10) > 0.8
    close_the_street(s, street)


def test_the_database_dies_in_the_middle_of_the_recovery(stage):
    s = stage()
    street = knock_over(s)
    while s.shop.notebook.recovery.step != "raise":
        s.go(1)
    with s.shop.loop.lock:
        s.shop.database.die()
    s.go(40)
    assert s.guards[0].state in ("cause_still_there", "quiet", "fragile") and s.shop.notebook.recovery.step not in ("idle", "lift", "watch")
    assert s.shop.gateway.limit is not None and s.shop.gateway.limit < LOAD  # the door never opened over a dead database
    with s.shop.loop.lock:
        s.shop.database.come_back()
    s.go(110)
    assert s.shop.notebook.recovery.step == "idle" and s.shop.gateway.limit is None
    begin = s.now
    s.go(20)
    assert street.served(begin, begin + 20) > 0.9
    close_the_street(s, street)
