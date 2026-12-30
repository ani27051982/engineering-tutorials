"""Unit: servers that come slowly and leave politely, and the one who orders them.

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

import pytest

from serving.fleet import WeightsStore
from serving.loop import Loop
from serving.settings import LARGE, Routing, Scaling
from tests.helpers import ask, drawn, system, text, undisturbed

pytestmark = pytest.mark.unit

SCALING = Scaling(signal="inside", target=2.0, spare=0, least=1, most=5, every=10.0, calm=60.0, drain_most=30.0)


def states(s):
    return [m.state for m in s.fleet.members.values()]


# -- the fleet -------------------------------------------------------------------------------------------------------
def test_a_new_server_goes_through_all_stations_before_it_gets_a_request():
    s = system(servers=1)
    name = s.fleet.order(LARGE)
    seen = []
    for at in (59, 61, 209, 211, 239, 241):
        s.loop.run_until(at)
        seen.append((s.fleet.members[name].state, name in s.router.entries))
    assert seen == [("machine", False), ("weights", False), ("weights", False), ("warming", False), ("warming", False), ("ready", True)]
    assert s.fleet.members[name].ready == LARGE.start == 240 and name == "large-1-2"


def test_slow_weights_take_longer_and_a_store_that_is_away_loses_nothing():
    loop, done = Loop(), []
    store = WeightsStore(loop)
    store.slow = 3.0
    store.load(LARGE, lambda: done.append(loop.now))
    loop.run_until(150.0)
    store.up = False
    loop.run_until(250.0)
    store.up, store.slow = True, 1.0
    loop.run_until(1_000)
    assert done == [pytest.approx(350.0, abs=1.5)]  # 50 seconds' worth in 150 s, nothing in 100 s, and then the rest
    store.load(replace(LARGE, weights=0.0), lambda: done.append("at once"))
    assert done[-1] == "at once"


def test_nobody_asks_a_store_that_is_away_ten_thousand_times_a_second():
    loop, store = Loop(), None
    store = WeightsStore(loop)
    store.up = False
    store.load(LARGE, lambda: None, left=0.0001)
    before = loop._count
    loop.run_until(10.0)
    assert loop._count - before == 10


def test_a_server_that_is_taken_back_while_it_starts_never_comes():
    for at in (30, 100, 220):
        s = system(servers=1)
        name = s.fleet.order(LARGE)
        s.loop.run_until(at)
        s.fleet.retire(name)
        s.loop.run_until(1_000)
        assert list(s.fleet.members) == ["large-1-1"] == list(s.router.entries)
        assert s.fleet.hours(LARGE.name) == pytest.approx((1_000 + at) / 3_600)


def test_a_server_that_leaves_finishes_its_answers_first():
    s = system()
    heard = [ask(s, text(f"question {n} write 100 words")) for n in range(6)]
    s.loop.run_until(1.0)
    [first, second] = s.fleet.servers()
    s.fleet.retire(first.name)
    assert s.fleet.members[first.name].state == "draining"
    late = ask(s, text("late write 5 words"))
    s.loop.run_until(30.0)
    assert late.end.server == second.name and {h.end.moves for h in heard} == {0} and {h.end.server for h in heard} == {first.name, second.name}
    assert list(s.fleet.members) == [second.name] and first in s.fleet.servers() and not first.alive


def test_who_is_not_done_in_time_goes_on_at_another_server():
    s = system()
    heard = [ask(s, text(f"question {n} write 600 words", largest=1_000)) for n in range(4)]
    s.loop.run_until(1.0)
    s.fleet.retire("large-1-1", longest=3.0)
    s.loop.run_until(60.0)
    assert sorted(h.end.moves for h in heard) == [0, 0, 1, 1]
    assert all(h.said == undisturbed(f"question {n} write 600 words", 600) for n, h in enumerate(heard))


def test_without_a_drain_the_server_says_how_far_it_was():
    """The bug: a drawn prompt has no single words, so the router believed that only the first one was written."""
    s = system()
    heard = ask(s, drawn(100, 500, largest=1_000))
    s.loop.run_until(5.0)
    s.fleet.retire(heard_at(s), drain=False)
    s.loop.run_until(5.0)
    assert s.router._trips == {} or next(iter(s.router._trips)).total.written > 200
    s.loop.run_until(60.0)
    assert heard.end.moves == 1 and heard.end.written == 500 and heard.end.again < 400


def test_a_server_that_is_taken_out_gets_nobody_from_the_line():
    s = system(servers=2, routing=Routing(unread=1, longs=None, rule="in turn"))
    heard = [ask(s, drawn(10_000, 5, own=n)) for n in range(4)]  # two are read, two wait
    s.fleet.retire("large-1-1", drain=False)
    s.loop.run_until(60.0)
    # Only the one that was there has lost its place. Nobody else was sent to a server that was about to end.
    assert sorted(h.end.moves for h in heard) == [0, 0, 0, 1]


def test_a_server_is_paid_from_its_order_to_its_end():
    s = system(servers=0)
    name = s.fleet.order(LARGE)
    s.loop.run_until(1_000.0)
    s.fleet.retire(name)
    s.loop.run_until(9_000.0)
    assert s.fleet.hours(LARGE.name) == pytest.approx(1_000 / 3_600) and s.fleet.hours("small-1") == 0


def heard_at(s):
    return next(e.name for e in s.router.entries.values() if e.trips)


def test_a_dead_server_is_found_out_and_taken_from_the_fleet():
    s = system()
    s.fleet.kill("large-1-1")
    assert states(s) == ["ready", "ready"]  # nobody has been told
    s.loop.run_until(2.0)
    assert list(s.fleet.members) == ["large-1-2"] and s.fleet.count["killed"] == 1
    s.fleet._gone("large-1-1")  # a second message about the same one changes nothing
    s.router.remove("large-1-2")
    s.fleet.retire("large-1-2")  # the router has lost it already
    s.loop.run_until(5.0)
    assert not s.fleet.members


# -- the signals -------------------------------------------------------------------------------------------------------
def test_the_signals_of_one_moment():
    s = system(servers=2)
    gauges = s.autoscaler.gauges
    assert set(gauges.read().values()) == {0.0}
    for n in range(6):
        ask(s, drawn(1_000, 1_000, n, largest=2_000))
    s.loop.run_until(10.0)
    ask(s, drawn(9_000, 5, "new"))
    seen = gauges.read()
    assert seen["rate"] == pytest.approx(7 / 10 / 2) and seen["queue"] == 0.5 and seen["inside"] == 3.5
    assert 0.9 < seen["busy"] <= 1.0 and 0.06 < seen["memory"] < 0.08 and 0.3 < seen["first"] < 1.0
    s.loop.run_until(20.0)
    assert gauges.read()["rate"] == 0  # over the time since the last look, not since the beginning


def test_servers_that_are_leaving_and_small_ones_are_not_counted():
    s = system(servers=3, small_servers=1)
    for n in range(6):
        ask(s, drawn(1_000, 1_900, n, largest=2_000))
    s.loop.run_until(5.0)
    s.autoscaler.gauges.read()
    s.fleet.retire("large-1-1")
    s.loop.run_until(10.0)
    ask(s, drawn(9_000, 5, "new"))
    seen = s.autoscaler.gauges.read()
    # Two servers have two requests each, and one is reading for the new one. What the first one still has is its own matter.
    assert seen["inside"] == 2.5 and seen["queue"] == 0.5 and seen["busy"] > 0.9 and 0.03 < seen["memory"] < 0.06


def test_the_line_in_front_of_all_servers_is_part_of_the_queue():
    s = system(servers=2, routing=Routing(unread=1))
    for n in range(6):
        ask(s, drawn(1_000, 100, n))
    assert s.autoscaler.gauges.read()["queue"] == 3.0


def test_the_first_word_is_looked_at_over_the_time_that_the_settings_say():
    for window, seen in ((60.0, 0.0), (300.0, 0.221)):
        s = system(servers=1, scaling=Scaling(signal=None, window=window))
        ask(s, drawn(1_000, 5))
        s.loop.run_until(120.0)
        assert s.autoscaler.gauges.read()["first"] == pytest.approx(seen, abs=0.05)


def test_without_servers_there_are_signals_too():
    s = system(servers=0)
    ask(s, drawn())
    assert s.autoscaler.gauges.read()["inside"] == 1


# -- the autoscaler ------------------------------------------------------------------------------------------------------
def busy_system(**changes):
    return system(servers=1, scaling=replace(SCALING, **changes))


def test_it_orders_what_is_missing_once_and_not_again_while_that_starts():
    s = busy_system()
    for n in range(7):
        ask(s, drawn(100, 2_000, n, largest=2_000))
    s.loop.run_until(10.0)
    assert s.autoscaler.want == 4 and states(s) == ["ready", "machine", "machine", "machine"]
    s.loop.run_until(30.0)
    assert len(s.fleet.members) == 4 and [e["what"] for e in s.autoscaler.log] == ["order"] * 3 and s.autoscaler.log[0]["value"] == 7.0


def test_it_stays_between_the_least_and_the_most_and_adds_the_spare_ones():
    s = busy_system(spare=2)
    s.autoscaler.look()
    assert s.autoscaler.want == 2 + 0  # nothing to do needs none, and two are spare
    for n in range(40):
        ask(s, drawn(100, 2_000, n, largest=2_000))
    s.autoscaler.look()
    assert s.autoscaler.want == 5
    s = busy_system(least=3)
    s.autoscaler.look()
    assert s.autoscaler.want == 3


def test_a_server_goes_only_after_a_calm_time_and_the_others_a_minute_apart():
    s = system(servers=4, scaling=SCALING)
    s.loop.run_until(59.0)
    assert len(s.fleet.members) == 4
    counts = []
    for at in (61, 119, 121, 179, 181, 400):
        s.loop.run_until(at)
        counts.append(len(s.fleet.members))
    assert counts == [3, 3, 2, 2, 1, 1]


def test_a_new_crowd_begins_the_calm_time_again():
    s = system(servers=2, scaling=SCALING)
    s.loop.run_until(55.0)
    for n in range(4):
        ask(s, drawn(100, 1_800, n, largest=2_000))
    s.loop.run_until(65.0)
    assert len(s.fleet.members) == 2
    s.loop.run_until(115.0)
    assert len(s.fleet.members) == 2


def test_first_goes_who_is_not_ready_and_then_who_has_the_least_to_do():
    s = system(servers=2, scaling=replace(SCALING, signal=None))
    ask(s, drawn(100, 2_000, "a", largest=2_000))
    s.loop.run_until(1.0)
    coming = s.fleet.order(LARGE)
    s.autoscaler._needed_at = -100.0
    s.autoscaler.look()
    assert coming not in s.fleet.members and s.autoscaler.log[-1]["server"] == coming
    s.autoscaler._needed_at = -100.0
    s.autoscaler.look()
    assert s.autoscaler.log[-1]["server"] == "large-1-2"


def test_a_server_that_the_router_has_lost_can_be_retired():
    s = system(servers=2, scaling=replace(SCALING, signal=None))
    s.router.remove("large-1-1")
    s.autoscaler._needed_at = -100.0
    s.autoscaler.look()
    assert s.autoscaler.log[-1]["server"] == "large-1-1"


def test_a_server_may_also_go_without_finishing():
    for drain, moves in ((True, 0), (False, 1)):
        s = system(servers=2, scaling=replace(SCALING, target=100.0, calm=10.0, drain=drain))
        heard = [ask(s, drawn(100, 1_900, n, largest=2_000)) for n in range(2)]
        s.loop.run_until(15.0)
        assert [line["what"] for line in s.autoscaler.log] == ["retire"]
        s.loop.run_until(200.0)
        assert sum(h.end.moves for h in heard) == moves


def test_switched_on_again_it_looks_before_it_orders():
    s = system(servers=2, scaling=replace(SCALING, signal="rate", target=1.0, most=9))
    s.loop.run_until(10.0)
    s.autoscaler.switch(False)
    s.loop.run_until(1_000.0)
    for n in range(500):  # ten a second, just before it comes back
        s.loop.at(1_000.0 + n / 10, ask, s, drawn(100, 5, n))
    s.loop.run_until(1_005.0)
    s.autoscaler.switch(True)
    s.autoscaler.switch(True)  # twice is once
    s.loop.run_until(1_010.0)
    assert s.autoscaler.looked == 1_010.0 and len(s.fleet.members) == 2 and not s.autoscaler.log
    s.loop.run_until(1_020.0)
    assert s.autoscaler.want == 9  # ten a second, and not the average of the quarter of an hour before


def test_a_smaller_server_that_has_died_is_replaced_and_one_that_was_sent_home_is_not():
    s = system(servers=2, small_servers=2, scaling=SCALING)
    s.fleet.kill("small-1-1")
    s.fleet.retire("small-1-2")
    s.loop.run_until(100.0)
    assert [m.name for m in s.fleet.members.values() if m.model.name == "small-1"] == ["small-1-3"]
    assert [line["what"] for line in s.autoscaler.log].count("replace") == 1


def test_switched_off_it_does_nothing_and_everybody_is_served():
    s = busy_system()
    s.autoscaler.on = False
    heard = [ask(s, drawn(100, 100, n)) for n in range(7)]
    s.loop.run_until(60.0)
    assert len(s.fleet.members) == 1 and {h.end.finish for h in heard} == {"stop"} and s.autoscaler.looked == 0.0


def test_one_look_that_fails_is_not_the_last_one():
    s = busy_system()
    real, looks = s.autoscaler.look, []

    def broken():
        looks.append(s.loop.now)
        if len(looks) == 1:
            raise RuntimeError("a mistake")
        real()

    s.autoscaler.look = broken
    with pytest.raises(RuntimeError):
        s.loop.run_until(10.0)
    s.loop.run_until(20.0)
    assert looks == [10.0, 20.0] and s.autoscaler.looked == 20.0


def test_the_scaler_replaces_a_server_that_has_died():
    s = system(servers=2, scaling=replace(SCALING, least=2), routing=Routing())
    s.fleet.kill("large-1-1")
    s.loop.run_until(10.0)
    assert states(s) == ["ready", "machine"]
