"""Unit: from counters to a judgement, the notebook, and the steps of the guard.

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

import pytest

from metastable.formulas import prices_per_second, queries_per_second
from metastable.guard import Guard, Plan
from metastable.levers import DirectFleet, Levers, StaleTerm, Unreachable
from metastable.settings import ALWAYS, USUAL
from metastable.store import Notebook, Recovery
from metastable.watching import STATES, Judge, Reading, reading
from tests.helpers import open_page, small_shop

pytestmark = pytest.mark.unit

GOOD = Reading(at=0, offered=60, again=0, good=60, bad=0, attempts=60, prices=60, price_cost=0.04, price_workers=4,
               price_line=0, queries=10, query_cost=0.2, query_workers=5, query_line=0, hit=0.8, warm=0.9)
STUCK = replace(GOOD, good=0, bad=60, attempts=180, prices=100, price_line=500, queries=25, query_line=80, hit=0.0, warm=0.0)


def judge(*readings, settings=USUAL, reloads=1.0):
    """The states for these readings, one second apart."""
    j = Judge(settings, reloads)
    return [j.look(replace(r, at=n)) for n, r in enumerate(readings)], j


def test_a_healthy_shop_is_fragile_above_the_hidden_capacity():
    assert judge(GOOD, replace(GOOD, offered=0))[0] == ["fragile", "fragile"]
    assert judge(replace(GOOD, offered=8))[0] == ["healthy"]
    assert judge(replace(GOOD, good=0))[0] == ["quiet"]


def test_busy_workers_and_no_pages_mean_stuck():
    assert judge(GOOD, STUCK)[0][-1] == "stuck"


@pytest.mark.parametrize("change", [{"price_workers": 3}, {"query_workers": 0}, {"price_cost": 0.08}, {"query_cost": 0.4}])
def test_missing_or_slow_workers_mean_that_the_cause_is_still_there(change):
    assert judge(GOOD, replace(STUCK, **change))[0][-1] == "cause_still_there"


def test_a_long_line_that_makes_work_slower_is_not_a_new_cause():
    slower = USUAL.but(slow_from=200.0, slowest=1.6)
    assert judge(GOOD, replace(STUCK, price_cost=0.064), settings=slower)[0][-1] == "stuck"
    assert judge(GOOD, replace(STUCK, price_cost=0.064))[0][-1] == "cause_still_there"


def test_more_people_are_not_a_loop_and_reloads_are_not_people():
    crowd = replace(STUCK, offered=160)
    assert judge(*[crowd] * 5)[0][-1] == "too_much_load"
    assert judge(*[replace(crowd, again=80)] * 5)[0][-1] == "stuck"


def test_pages_that_fail_while_nobody_works_are_another_problem():
    assert judge(replace(STUCK, prices=10, queries=2))[0] == ["broken"]


@pytest.mark.parametrize("prices, queries, state", [(0.69, 0.69, "broken"), (0.71, 0.0, "stuck"), (0.0, 0.71, "stuck")])
def test_one_of_the_two_that_is_seven_tenths_busy_is_enough_for_stuck(prices, queries, state):
    r = replace(STUCK, prices=prices * prices_per_second(USUAL), queries=queries * queries_per_second(USUAL))
    assert judge(r)[0] == [state]


def test_a_good_cache_is_not_one_that_can_never_go_cold():
    perfect = replace(GOOD, hit=1.0, queries=0, query_cost=None)
    _, j = judge(*[perfect] * 40)
    assert j.capacity().hidden == pytest.approx(25 / 3)
    _, j = judge(*[perfect] * 40, settings=USUAL.but(ttl=ALWAYS))
    assert j.capacity().hidden == pytest.approx(100 / 3)


def test_a_line_that_will_soon_be_gone_is_left_alone():
    lines = [replace(STUCK, price_line=line, query_line=0) for line in (500, 480, 460, 440, 420, 60)]
    states, _ = judge(*lines)
    # 20 a second would take 21 s for 420; then it falls faster and will be gone in a second.
    assert states == ["stuck"] * 5 + ["draining"]
    grows = [replace(STUCK, price_line=0, query_line=line) for line in (10, 20, 30, 40, 50)]
    assert judge(*grows)[0][-1] == "stuck"
    assert judge(*[replace(STUCK, price_line=0, query_line=0)] * 5)[0][-1] == "stuck"  # nothing waits, nothing falls


def test_the_estimate_follows_live_numbers():
    slow = replace(GOOD, price_cost=0.05, query_cost=0.4, hit=0.5)
    _, j = judge(*[slow] * 40, reloads=2.0)
    both = j.capacity()
    assert both.hidden == pytest.approx(5 / 0.4 / 6) and both.advertised == pytest.approx(25.0)
    assert j.prices() == pytest.approx(80.0) and j.load() == 60


def test_a_bad_minute_teaches_nothing():
    _, j = judge(GOOD, *[replace(STUCK, price_cost=0.05, hit=0.0)] * 40)
    assert j.capacity().advertised == pytest.approx(100.0)


def test_before_the_first_good_minute_the_guard_believes_the_settings():
    states, j = judge(*[STUCK] * 3)
    assert states == ["stuck"] * 3 and j.capacity().advertised == pytest.approx(100.0)


def test_a_reading_is_the_difference_of_two_looks_and_survives_a_restart():
    shop = small_shop()
    fleet = DirectFleet(shop)
    before = fleet.read()
    open_page(shop)
    shop.loop.run_until(2.0)
    look = reading(before, fleet.read(), at=2.0, seconds=2.0)
    assert (look.offered, look.good, look.prices, look.queries) == (0.5, 0.5, 0.5, 0.5)
    assert look.price_cost == pytest.approx(0.1) and look.query_cost == pytest.approx(0.5) and look.useful == 1.0
    quiet = reading(fleet.read(), fleet.read(), 3.0, 1.0)
    assert quiet.useful is None and quiet.price_cost is None and quiet.hit is None
    assert reading(fleet.read(), before, 3.0, 1.0).offered == 0.0  # a gateway that counts from 0 again
    shop.database.die()
    assert reading(before, fleet.read(), 3.0, 1.0).query_workers == 0


# -- the notebook ---------------------------------------------------------------------------------------------
def test_only_one_leads_until_the_lease_ends():
    book = Notebook()
    assert book.leader(0) is None
    assert book.lead("a", 0, 5) == 1 and book.lead("b", 4, 5) is None and book.lead("a", 4, 5) == 1
    assert book.leader(8) == "a" and book.lead("b", 9, 5) == 2 and book.lead("a", 10, 5) is None


def test_a_guard_that_slept_through_its_lease_gets_a_new_term():
    book = Notebook()
    book.lead("a", 0, 5)
    assert book.lead("a", 6, 5) == 2 and not book.write(1, Recovery("cut")) and book.recovery.step == "idle"


def test_a_person_may_take_over_and_give_back():
    book = Notebook()
    book.lead("a", 0, 5)
    assert book.take_over("oscar", 1, 5) == 2 and book.lead("a", 2, 5) is None
    book.release(1)
    assert book.lead("a", 2, 5) is None
    book.release(2)
    assert book.lead("a", 2, 5) == 3


def test_a_person_can_move_a_lever_while_the_notebook_is_down():
    """No guard acts and no recovery begins. But the order has a term that the services take, and pages are served."""
    shop, book = small_shop(), Notebook()
    fleet = DirectFleet(shop)
    fleet.apply(book.lead("a", 0, 5), Levers(5.0, False))
    book.up = False
    term = book.take_over("oscar", 1, 5)
    fleet.set_limit(term, None)
    assert term == 2 and shop.gateway.limit is None and not book.write(term, Recovery("cut")) and book.recovery.step == "idle"
    assert book.lead("a", 99, 5) is None
    page = open_page(shop)
    shop.loop.run_until(2.0)
    assert page.statuses == ["ok"]
    book.up = True
    assert book.lead("a", 100, 5) == 3  # and afterwards the terms go on from there


def test_a_notebook_that_is_down_lets_nobody_lead_or_write():
    book = Notebook()
    book.lead("a", 0, 5)
    book.up = False
    assert book.lead("a", 1, 5) is None and not book.write(1, Recovery("cut"))


# -- the guard ------------------------------------------------------------------------------------------------
class Played:
    """A fleet whose counters the test advances, and which remembers every order."""

    def __init__(self):
        self.look = STUCK
        self.orders = []
        self.term = 0
        self.down = False
        self._totals = {}

    def tick(self):
        r = self.look
        add = {"offered": r.offered, "again": r.again, "good": r.good, "bad": r.bad, "attempts": r.attempts,
               "p_done": r.prices, "p_busy": r.prices * r.price_cost, "d_done": r.queries, "d_busy": r.queries * r.query_cost,
               "hits": 80 if r.hit else 0, "misses": 20}
        for key, value in add.items():
            self._totals[key] = self._totals.get(key, 0) + value

    def read(self):
        if self.down:
            raise Unreachable("price: no answer")
        t, r = {k: self._totals.get(k, 0) for k in ("offered", "again", "good", "bad", "attempts", "p_done", "p_busy", "d_done", "d_busy",
                                                    "hits", "misses")}, self.look
        return {"gateway": {k: t[k] for k in ("offered", "again", "good", "bad")}, "shop": {"attempts": t["attempts"]},
                "price": {"done": t["p_done"], "busy": t["p_busy"], "line": r.price_line, "workers": r.price_workers, "hits": t["hits"],
                          "misses": t["misses"], "warm": r.warm},
                "database": {"done": t["d_done"], "busy": t["d_busy"], "line": r.query_line, "workers": r.query_workers, "up": True}}

    def _order(self, term, *what):
        if self.down:
            raise Unreachable("gateway: no answer")
        if term < self.term:
            raise StaleTerm("old")
        self.term = term
        self.orders.append(what)

    def apply(self, term, levers):
        self._order(term, "levers", levers.limit, levers.retries)

    def empty(self, term):
        self._order(term, "empty")
        return 0

    def warm(self, term, popular, lanes):
        self._order(term, "warm", popular, lanes)
        return 0


class Watch:
    """Guards on one played fleet, a round each second."""

    def __init__(self, plan=Plan(), names=("a",)):
        self.now, self.fleet, self.book = 0.0, Played(), Notebook()
        self.guards = [Guard(n, USUAL, self.fleet, self.book, lambda: self.now, plan) for n in names]

    def rounds(self, count, look=None):
        self.fleet.look = look or self.fleet.look
        for _ in range(count):
            self.now += 1
            self.fleet.tick()
            for guard in self.guards:
                guard.round()
        return self

    @property
    def step(self):
        return self.book.recovery.step


def test_the_guard_waits_until_it_has_seen_it_five_times():
    w = Watch().rounds(3, GOOD).rounds(4, STUCK)
    assert w.step == "idle" and not w.fleet.orders
    w.rounds(1, GOOD).rounds(4, STUCK)
    assert w.step == "idle"
    w.rounds(1)
    assert w.step == "cut" and w.fleet.orders == [("levers", 5.0, True)]  # 0.6 x 25 / 3


def test_the_steps_come_in_order_and_each_does_what_it_says():
    w = Watch(Plan(raise_every=1.0, watch=2.0, raise_by=0.3)).rounds(1, GOOD).rounds(5, STUCK).rounds(3)
    assert w.step == "warm" and w.fleet.orders == [("levers", 5.0, True), ("levers", 5.0, False), ("levers", 5.0, False), ("empty",), ("levers", 5.0, False)]
    cold = replace(GOOD, good=5, warm=0.3)
    w.rounds(2, cold)
    assert w.fleet.orders[-2:] == [("warm", 300, 3)] * 2 and w.step == "warm"
    w.rounds(1, replace(cold, warm=0.7))
    assert w.step == "raise"
    w.rounds(2)
    assert w.book.recovery.limit == 65.0 and ("warm", 300, 1) in w.fleet.orders
    w.rounds(2, GOOD)
    assert w.step == "watch"
    w.rounds(2)
    assert w.step == "lift" and w.fleet.orders[-1] == ("levers", None, False)
    w.rounds(1)
    assert w.step == "idle" and w.fleet.orders[-1] == ("levers", None, True)
    seen = [line["step"] for line in w.guards[0].log]
    assert list(dict.fromkeys(seen)) == ["cut", "no_retries", "empty", "warm", "raise", "watch", "lift", "idle"]


def test_emptying_first_is_possible_for_the_comparison():
    w = Watch(Plan(empty_first=True)).rounds(1, GOOD).rounds(8, STUCK)
    assert [line["step"] for line in w.guards[0].log] == ["cut", "empty", "no_retries", "warm"]
    assert w.fleet.orders[1:3] == [("levers", 5.0, True), ("empty",)]


def test_warming_has_an_end_and_can_be_left_out():
    w = Watch(Plan(longest_warm=3.0)).rounds(1, GOOD).rounds(8, STUCK).rounds(3)
    assert w.step == "raise"
    w = Watch(Plan(popular=0)).rounds(1, GOOD).rounds(10, STUCK)
    assert w.step == "warm" and not [o for o in w.fleet.orders if o[0] == "warm"]


@pytest.mark.parametrize("step", ["raise", "watch"])
def test_when_it_was_too_much_the_guard_goes_back_to_the_first_limit(step):
    w = Watch(Plan(raise_every=1.0)).rounds(1, GOOD)
    term = w.book.lead("a", w.now, 5)
    w.book.write(term, Recovery(step, w.now, 0.0, 50.0, 5.0, 0, "test"))
    w.rounds(1, replace(GOOD, good=50, bad=10))
    assert w.step == "cut" and w.book.recovery.limit == 5.0 and w.book.recovery.falls == 1


def test_the_way_up_is_judged_by_its_last_three_rounds():
    """Good rounds from long ago must not outvote what happens now."""
    w = Watch(Plan(raise_every=99.0)).rounds(1, GOOD)
    w.book.write(w.book.lead("a", w.now, 5), Recovery("raise", w.now, 0.0, 50.0, 5.0, 0, "test"))
    w.rounds(20)
    assert w.step == "raise"
    w.rounds(1, replace(GOOD, good=40, bad=20))
    assert w.step == "cut" and w.book.recovery.falls == 1


def test_the_log_of_a_bad_week_does_not_fill_the_memory():
    w = Watch().rounds(1, GOOD)
    for n in range(1_100):
        w.guards[0]._write(w.book.term, Recovery("cut", float(n)))
    assert len(w.guards[0].log) == 1_000


def test_one_bad_page_among_a_few_is_not_a_trend():
    w = Watch().rounds(1, GOOD)
    w.book.write(w.book.lead("a", w.now, 5), Recovery("raise", w.now, 0.0, 2.0, 2.0, 0, "test"))
    w.rounds(1, replace(GOOD, good=1, bad=1))
    assert w.step == "raise"


def test_after_a_recovery_the_guard_rests():
    w = Watch(Plan(rest=20.0)).rounds(1, GOOD)
    w.book.write(w.book.lead("a", w.now, 5), Recovery("lift", w.now, 0.0, None, 5.0, 0, "test"))
    w.rounds(1).rounds(15, STUCK)
    assert w.step == "idle"
    w.rounds(6)
    assert w.step != "idle"


def test_the_rest_counts_from_the_end_of_the_last_recovery_and_not_from_its_beginning():
    w = Watch(Plan(rest=20.0)).rounds(1, GOOD)
    w.now = 40.0
    w.book.write(w.book.lead("a", w.now, 5), Recovery("idle", since=40.0, began=1.0, reason="over after 39 s"))
    w.rounds(18, STUCK)
    assert w.step == "idle"
    w.rounds(4)
    assert w.step != "idle"


def test_a_guard_that_is_switched_off_goes_on_looking():
    w = Watch()
    w.guards[0].on = False
    w.rounds(1, GOOD).rounds(20, STUCK)
    assert w.guards[0].state == "stuck" and w.guards[0].seen_stuck >= 19 and not w.fleet.orders


def test_two_guards_look_and_one_acts():
    w = Watch(names=("a", "b")).rounds(1, GOOD).rounds(9, STUCK)
    assert {line["guard"] for guard in w.guards for line in guard.log} == {"a"} and w.guards[1].state == "stuck"


def test_a_round_that_comes_twice_in_one_moment_changes_nothing():
    w = Watch().rounds(2, GOOD)
    assert w.guards[0].round() == "fragile" and len(w.guards[0].judge.last) == 1


def test_a_blind_guard_does_nothing_and_afterwards_puts_the_levers_again():
    w = Watch().rounds(1, GOOD).rounds(5, STUCK)
    w.fleet.down = True
    w.rounds(2)
    assert w.guards[0].state == "blind" and w.step == "cut" and "blind" in STATES
    w.fleet.down = False
    w.fleet.orders.clear()
    w.rounds(2)
    assert w.fleet.orders[0] == ("levers", 5.0, True)  # nobody knows whether the last order had arrived


def test_a_guard_whose_order_is_refused_as_old_stops():
    w = Watch().rounds(1, GOOD).rounds(5, STUCK)
    assert w.guards[0]._placed == 1
    w.fleet.term = 9  # somebody else gives orders already
    w.rounds(1)
    assert w.guards[0]._placed == 0 and len(w.fleet.orders) == 1


def test_a_guard_whose_order_to_warm_is_refused_puts_the_levers_again():
    """While it warms, a guard only asks for warming. If that is refused, somebody else has moved the levers."""
    w = Watch().rounds(1, GOOD).rounds(8, STUCK)
    assert w.step == "warm" and w.guards[0]._placed == 1
    w.fleet.term = 9
    w.rounds(1)
    assert w.guards[0]._placed == 0
    w.fleet.term = 1
    w.fleet.orders.clear()
    w.rounds(1)
    assert w.fleet.orders[0] == ("levers", 5.0, False)


def test_a_recovery_does_not_begin_if_the_notebook_does_not_take_it():
    w = Watch().rounds(2, GOOD)
    assert not w.guards[0].begin(term=99, reason="test") and not w.fleet.orders and not w.guards[0].log


def test_the_levers_of_a_shop_in_the_same_process():
    shop = small_shop()
    fleet = DirectFleet(shop)
    fleet.apply(2, Levers(70.0, False))
    assert shop.gateway.limit == 70.0 and not shop.service.retries_on
    shop.prices.cache.asked["p-001"] = 1
    assert fleet.warm(2, 5, 1) == 0 and shop.prices.count["queries"] == 1
    for _ in range(3):
        open_page(shop, "p-002")
    shop.loop.run_until(0.05)
    assert fleet.empty(2) == 2
    for order in (lambda: fleet.apply(1, Levers()), lambda: fleet.empty(1), lambda: fleet.warm(1, 1, 1)):
        with pytest.raises(StaleTerm, match="term 1 is over"):
            order()
    assert shop.gateway.limit == 70.0
