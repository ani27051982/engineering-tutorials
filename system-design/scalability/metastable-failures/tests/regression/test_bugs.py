"""Named regressions: each test guards against one bug that is easy to put into such a shop or into its guard.

Most of these were in the code of this lesson, for an hour, a day, or until somebody read it again from the start.
Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import json
import threading
from collections import Counter

import pytest

from metastable.admin import AdminDoor
from metastable.breaker import CircuitBreaker, RetryBudget
from metastable.doors import GatewayControl, Request
from metastable.gateway import Gateway
from metastable.guard import Guard, Plan
from metastable.keys import Keys, make_login, sign_call
from metastable.levers import DirectFleet, Levers, StaleTerm, Unreachable
from metastable.loop import Loop, RealTime
from metastable.metrics import _line, parse
from metastable.settings import USUAL
from metastable.shop_service import Page
from metastable.sim import drill, early, loops
from metastable.sim.lab import Shock, experiment, start, strike
from metastable.store import Notebook, Recovery
from metastable.watching import Judge, reading
from tests.helpers import TINY, Answers, Scripted, ask_price, open_page, small_shop

pytestmark = pytest.mark.regression


def test_bug_age_limit_of_the_database_line_taken_from_another_service():
    """Bug: every line threw away what had waited for 1 s, because the shop waits 1 s. But at the database it is
    the price service that waits, and it leaves after 0.8 s. The rows came just too late, for ever."""
    shock = Shock(1.0, 5.0, "database", 1.0)
    fixed = experiment(loops.COLD.but(drop_expired=True), 80.0, shock)
    wrong = experiment(loops.COLD.but(drop_expired=True, query_patience=1.0), 80.0, shock, longest=60)
    assert (fixed.verdict, wrong.verdict) == ("at once", "stuck")


def test_bug_reader_joins_a_fetch_that_began_before_a_write():
    """Bug: "one fetch per product" let a reader who came after a price change wait for the query from before it.
    The cache refused the old row, and the reader got it all the same."""
    shop = small_shop(one_fetch=True, price_cost=TINY, db_limit=2)
    ask_price(shop.prices)
    shop.loop.run_until(0.1)
    shop.prices.set_price("p-001", 5)
    after = ask_price(shop.prices)
    shop.loop.run_until(2.0)
    assert after[0].row.price_cents == 5


def test_bug_shared_fetch_carries_the_discount_of_the_first_customer():
    """Bug: the discount was taken off before the price went into the cache."""
    shop = small_shop(one_fetch=True)
    member, other = open_page(shop, customer="mia", group="member"), open_page(shop, customer="noor")
    shop.loop.run_until(2.0)
    assert (member[0].price_cents, other[0].price_cents) == (906, 1_007)


def test_bug_warming_all_at_once_is_the_next_shock():
    """Bug: warming sent 15 queries in one moment. The customers behind them waited longer than the price service
    does, their pages failed, and the guard fell back because of its own work."""
    shop, _, _ = start(USUAL, 10.0)
    shop.prices.cache.flush()
    for _ in range(3):
        shop.prices.warm(popular=300, lanes=3)
        assert shop.prices._warming == 3 and len(shop.database.station.waiting) <= 1
        shop.loop.run_until(shop.loop.now + 1)
    assert all(shop.loop.now - job.came < 0.2 for job in shop.database.station.waiting)


def test_bug_lines_emptied_while_the_retries_go_on_are_full_again_at_once():
    """Bug: the recovery emptied the lines first and stopped the retries afterwards. Every attempt that was thrown
    away came back in the same moment."""
    waiting = {}
    for retries_on in (True, False):
        shop, _, _ = start(USUAL, 60.0)
        shop.loop.run_until(5)
        strike(shop, Shock(1.0, 5.0, "both", 1.0))
        shop.loop.run_until(20)
        shop.service.retries_on = retries_on
        shop.empty_queues()
        shop.loop.run_until(20.01)
        waiting[retries_on] = len(shop.prices.station.waiting)
    assert waiting[True] > 50 > waiting[False]


def test_bug_reloads_counted_as_people_make_a_stuck_shop_look_busy():
    """Bug: the guard compared all pages with the capacity. In a stuck shop each visitor asks twice, so it saw 120
    pages a second, called it "too much load", and waited for the crowd to go home."""
    lab = drill.Lab()
    guard = lab.add_guard(on=False)
    lab.shop.loop.at(5.0, strike, lab.shop, drill.TRIGGER)
    lab.run(40)
    offered = sum(r.offered for r in list(guard.judge.last)[-5:]) / 5
    assert offered > 100 * 1.05 > guard.judge.load() and guard.state == "stuck"


def test_bug_a_shop_that_never_came_up_was_too_much_load():
    """Bug: before its first good minute the guard took the hit ratio for 0, or for what one lucky second showed.
    That makes a capacity of 25 for 60 people. A shop that is started cold under full load is stuck, and the guard
    has to say so."""
    lab = drill.Lab()
    lab.shop.prices.cache.flush()
    guard = lab.add_guard()
    lab.shop.loop.at(0.5, strike, lab.shop, Shock(1.0, 5.0, "database"))
    lab.run(100)
    assert [line["step"] for line in guard.log][:1] == ["cut"] and guard.state in ("fragile", "healthy")


def test_bug_full_retry_budget_at_the_start_is_a_storm_of_its_own():
    """Bug: each process began with a full purse. After a deploy, a thousand processes had ten retries each."""
    budget = RetryBudget(0.1, most=10.0)
    assert not budget.take() and budget.saved == 0.0


def test_bug_ten_deposits_of_a_tenth_are_a_little_less_than_one():
    """Bug: 0.1 added ten times is 0.9999999999999999, and the first retry had to wait for the eleventh page."""
    budget = RetryBudget(0.1, most=10.0)
    for _ in range(10):
        budget.first()
    assert budget.saved < 1 and budget.take()


def test_bug_breaker_closed_by_a_call_from_before_it_opened():
    """Bug: a slow call that began before the breaker opened came back well and closed it."""
    breaker = CircuitBreaker(window=2, share=0.5, pause=5.0)
    old, bad, worse = breaker.allow(0), breaker.allow(0), breaker.allow(0)
    breaker.result(bad, False, 1)
    breaker.result(worse, False, 1)
    breaker.allow(6)  # the probe is on its way
    breaker.result(old, True, 6.1)
    assert breaker.state(6.2) == "half_open"


def test_bug_late_answer_during_the_pause_counts_for_the_next_attempt():
    """Bug: the shop had given up attempt 1 and waited for attempt 2. The answer to attempt 1 ended the pause."""
    shop = small_shop(backoff=1.0, attempt_timeout=0.3, breaker=True)
    page = open_page(shop)
    shop.loop.run_until(0.59)
    assert shop.service.count["timeouts"] == 1 and page == []
    shop.loop.run_until(0.7)  # the first attempt is answered now
    assert shop.service.count["late_answers"] == 1 and page == []


def test_bug_guard_that_wakes_up_lifts_the_limit_of_another_one():
    """Bug: orders had no term. A guard that had slept through its lease took the limits away in the middle of
    somebody else's recovery."""
    shop = small_shop()
    fleet = DirectFleet(shop)
    fleet.apply(2, Levers(5.0, False))
    with pytest.raises(StaleTerm):
        fleet.apply(1, Levers())
    assert shop.gateway.limit == 5.0


def test_bug_a_recorded_order_brings_the_old_limit_back():
    """Bug: an order of the guard was good for ten seconds and as often as somebody sent it. Whoever had recorded "let
    in 2 pages a second" on the network could close the door again after the guard had opened it, in the same term."""
    shop, keys, answers = small_shop(), Keys.from_env({}), Answers()
    door = GatewayControl(shop.gateway, keys)

    def signed(number, limit):
        body = json.dumps({"term": 1, "number": number, "limit": limit}).encode()
        return Request("POST", "/control/limit", {"x-signature": sign_call(keys.control, "gateway", "/control/limit", body, 0.0)}, body)

    recorded = signed(1, 2.0)
    for request in (recorded, signed(2, None), recorded):
        door.handle(request, answers.append)
    assert [answer.status for answer in answers] == [200, 200, 409] and shop.gateway.limit is None


def test_bug_step_done_before_it_is_written_down():
    """Bug: the guard moved the levers first and wrote the step afterwards. When it died in between, nobody knew
    about the change. Now the notebook comes first, and whoever takes over does the written step again."""
    shop = small_shop()
    fleet, seen, book = DirectFleet(shop), [], Notebook()
    guard = Guard("guard-1", USUAL, fleet, book, lambda: shop.loop.now, Plan())
    real = fleet.apply
    fleet.apply = lambda term, levers: (seen.append(book.recovery.step), real(term, levers))
    guard.round()
    shop.loop.run_until(1.0)
    guard.round()
    guard.begin(book.term, "test")
    for second in (2.0, 3.0):
        shop.loop.run_until(second)
        guard.round()
    assert seen == ["cut", "no_retries", "empty"]


def test_bug_recovery_judged_by_a_single_page():
    """Bug: with two pages a second one unlucky page is half of them, and the guard went back to the start."""
    shop = small_shop()
    book = Notebook()
    guard = Guard("guard-1", shop.settings, DirectFleet(shop), book, lambda: shop.loop.now, Plan())
    guard.round()
    book.write(book.term, Recovery("raise", 0.0, 0.0, 2.0, 2.0, 0, "test"))
    open_page(shop)
    shop.gateway.count["too_late"] += 1
    shop.loop.run_until(1.0)
    guard.round()
    assert book.recovery.step == "raise" and guard.judge.last[-1].useful == 0.5


def test_bug_a_slow_drain_is_called_stuck():
    """Bug: the experiments gave up after 40 s without a page. Close to the danger point a line shrinks for three
    minutes, and that shop does come back by itself."""
    result = experiment(loops.LATE.but(**loops.SLOWER), 60.0, Shock(1.0, 10.0))
    assert result.verdict == "slowly" and result.seconds > 120


def test_bug_an_empty_line_behind_an_open_breaker_is_called_stuck():
    """Bug: "the line does not get shorter" is also true for a line that is empty. Behind an open breaker nothing
    waits, so the experiment gave up after a minute on a shop that was well again fifteen seconds later."""
    result = experiment(loops.COLD.but(breaker=True), 80.0, Shock(1.0, 5.0, "database", 1.0), longest=180)
    assert result.verdict == "slowly" and result.seconds > 60


def test_bug_the_truth_is_measured_without_the_backup():
    """Bug: example 8 watched an hour with a slow database and then measured the truth on a new shop, in which the
    database was as fast as ever. With the backup it takes much longer to come back."""
    hour = early._hour(3)
    usual = experiment(early.SHOP, float(early.CURVE[3]), Shock(1.0, 3.0), seed=4, longest=120)
    assert usual.verdict == "at once" and hour["after_a_shock"] == "slowly" and hour["after_a_shock_s"] > 5


# -- the guard and the people beside it ---------------------------------------------------------------------------
class Desk:
    """A small shop, one or two guards that see what the test wants them to see, and the operators' door."""

    def __init__(self, names=("a",), plan=Plan()):
        self.shop, self.book = small_shop(), Notebook()
        self.fleet = DirectFleet(self.shop)
        self.guards = [Guard(n, self.shop.settings, self.fleet, self.book, lambda: self.shop.loop.now, plan) for n in names]
        self.stuck = False
        for guard in self.guards:
            real = guard.judge.look
            guard.judge.look = lambda r, real=real: "stuck" if real(r) and self.stuck else "healthy"
        keys = Keys(b"l" * 32, b"a" * 32, b"h" * 32, b"c" * 32)
        self.door = AdminDoor(self.guards[0], keys)
        self.logins = {role: make_login(keys.admin, role, 0, role=role) for role in ("viewer", "operator")}

    def rounds(self, count, stuck=False):
        self.stuck = stuck
        for _ in range(count):
            self.shop.loop.run_until(self.shop.loop.now + 1)
            for guard in self.guards:
                guard.round()

    def order(self, path, role="operator", **body):
        answers = Answers()
        self.door.handle(Request("POST", f"/admin/{path}", {"authorization": f"Bearer {self.logins[role]}"}, json.dumps(body).encode()), answers.append)
        return answers[0]


def test_bug_an_order_for_one_lever_moves_the_other_one():
    """Bug: a lever that the order did not name went back to its usual place. "Switch the retries on again" opened
    the door in the middle of a recovery."""
    desk = Desk()
    desk.order("levers", limit=2.5, retries=False)
    desk.order("levers", retries=True)
    assert desk.shop.gateway.limit == 2.5 and desk.shop.service.retries_on
    desk.order("levers", retries=False)
    desk.order("levers", limit=None)
    assert desk.shop.gateway.limit is None and not desk.shop.service.retries_on


def test_bug_a_recovery_that_nobody_went_on_with_closes_the_door_weeks_later():
    """Bug: somebody pressed the button while the guard was off, and did the rest by hand. The notebook said "cut"
    for ever. The button answered "already recovering", and the guard, switched on weeks later, went on from there and
    closed the door of a healthy shop."""
    desk = Desk()
    desk.rounds(2)
    desk.order("guard/off")
    assert desk.order("recover").status == 200 and desk.shop.gateway.limit is not None
    assert desk.order("recover").status == 200  # nobody goes on with it, so it may begin once more
    assert desk.order("levers", limit=None, retries=True).body["ended_a_recovery"]
    desk.rounds(1_000)
    desk.order("guard/on")
    desk.rounds(10)
    assert desk.shop.gateway.limit is None and desk.shop.service.retries_on and desk.book.recovery.step == "idle"


def test_bug_the_guard_moves_back_what_a_person_has_moved():
    """Bug: an operator set another limit during a recovery. A few seconds later the guard put its own one back, and
    with the next raise it opened the door further. Now a hand on a lever ends the recovery, and the guard rests."""
    desk = Desk()
    desk.rounds(6, stuck=True)
    assert desk.book.recovery.step == "cut"
    desk.order("levers", limit=0.01)
    desk.rounds(50, stuck=True)
    assert desk.shop.gateway.limit == 0.01 and desk.book.recovery.step == "idle"
    desk.rounds(20, stuck=True)
    assert desk.book.recovery.step != "idle"  # after a minute it is the guard's turn again


def test_bug_a_thousand_refused_orders_push_out_the_one_that_counted():
    """Bug: the log of the orders had one list of a thousand lines. A viewer with a script emptied it in a second."""
    desk = Desk()
    desk.order("levers", limit=1)
    for _ in range(1_100):
        desk.order("empty", role="viewer")
    assert [line["who"] for line in desk.door.audit] == ["operator"] and len(desk.door.turned_away) == 1_000


def test_bug_what_the_guard_saw_before_it_was_blind_counts_as_proof():
    """Bug: four rounds of "stuck", ten minutes without any numbers, one more round, and the guard closed the door."""
    desk = Desk()
    desk.rounds(5, stuck=True)  # the first round only takes the counters
    real = desk.fleet.read

    def gone():
        raise Unreachable("price: no answer")

    desk.fleet.read = gone
    desk.rounds(600)
    desk.fleet.read = real
    desk.rounds(5, stuck=True)
    assert desk.book.recovery.step == "idle"
    desk.rounds(1, stuck=True)
    assert desk.book.recovery.step == "cut"


def test_bug_the_second_guard_knows_nothing_of_the_rest():
    """Bug: only the guard that had finished a recovery knew that it had to rest. When it died, the other one began
    the next recovery five seconds later. The end of the last one is in the notebook."""
    desk = Desk(names=("a", "b"))
    desk.rounds(2)
    desk.book.write(desk.book.term, Recovery("lift", desk.shop.loop.now, 0.0, None, 1.0, 0, "test"))
    desk.rounds(1)
    assert desk.book.recovery.step == "idle"
    desk.guards.pop(0)
    desk.rounds(55, stuck=True)
    assert desk.book.recovery.step == "idle"
    desk.rounds(10, stuck=True)
    assert desk.book.recovery.step != "idle"


def test_bug_after_a_fall_the_retries_are_back_for_one_round():
    """Bug: after "too much, back to the start" the first step came again with everything that belongs to it, and that
    was a round with the retries switched on. All pages inside sent their calls again at the worst moment."""
    desk = Desk(plan=Plan(raise_every=1.0))
    desk.rounds(2)
    desk.fleet.apply(desk.book.term, Levers(2.0, False))
    desk.book.write(desk.book.term, Recovery("raise", desk.shop.loop.now, 0.0, 2.0, 1.0, 0, "test"))
    desk.shop.gateway.count["too_late"] += 9
    desk.rounds(1)
    assert (desk.book.recovery.step, desk.book.recovery.falls) == ("cut", 1)
    assert desk.shop.gateway.limit == 1.0 and not desk.shop.service.retries_on
    desk.guards[0].begin(desk.book.term, "a new one")
    assert desk.shop.service.retries_on  # the first round of a first try is only the door


def test_bug_one_script_that_is_refused_all_day_stops_every_recovery():
    """Bug: pages above the limit of one customer counted as load. They cost nothing, but the guard saw "too much
    load" where the shop was stuck, and waited for a crowd to go home that was one script."""
    lab = drill.Lab()
    guard = lab.add_guard()

    def script():
        lab.shop.gateway.open("one-script", "standard", "browse", "p-007", lambda page: None)
        lab.shop.loop.after(0.005, script)

    lab.shop.loop.at(3.0, script)
    lab.shop.loop.at(5.0, strike, lab.shop, drill.TRIGGER)
    lab.run(80)
    assert guard.log[0]["reason"] == "stuck for 5 rounds" and lab.notebook.recovery.step == "idle" and lab.shop.gateway.limit is None
    assert lab.shop.gateway.count["rate_limit"] > 10_000


def test_bug_a_good_cache_is_taken_for_one_that_never_goes_cold():
    """Bug: in a quiet shop most seconds have no miss at all. The guard took the hit ratio for 1, and a cache that
    always answers has no loop: it called a shop healthy that one flush would keep down."""
    settings = USUAL.but(ttl=600.0, products=400)
    shop, _, _ = start(settings, 15.0)
    fleet, judge = DirectFleet(shop), Judge(settings)
    before = fleet.read()
    for second in range(1, 61):
        shop.loop.run_until(second)
        after = fleet.read()
        state = judge.look(reading(before, after, second, 1.0))
        before = after
    assert max(judge._hit) == 1.0 and state == "fragile" and judge.capacity().hidden < 9
    assert experiment(settings, 15.0, Shock(1.0, 5.0, "database", 1.0)).verdict == "stuck"


# -- the services -----------------------------------------------------------------------------------------------
def test_bug_the_same_order_twice_lets_more_people_in():
    """Bug: a guard may repeat an order, "doing it twice is harmless". But each order made a new bucket, and a new
    bucket is full: with one order a second, twice as many people came in as the limit says."""
    shop = small_shop()
    gateway = Gateway(shop.loop, shop.settings, Scripted())
    for second in range(20):
        gateway.set_limit(2.0)
        for n in range(20):
            shop.loop.run_until(second + n / 20)
            gateway.open(f"c-{second}-{n}", "standard", "checkout", "p-001", lambda page: None)
    assert len(gateway.shop.calls) <= 2.0 * 20 + 2


def test_bug_warming_asks_twice_for_what_is_on_its_way():
    """Bug: the guard asks for warming once a second. A product whose query was still running was on the list again,
    and one query in eight was paid for twice."""
    shop, crowd, _ = start(USUAL, 10.0)
    crowd.set_rate(0.0)
    shop.prices.cache.flush()
    asked, real = Counter(), shop.database.query

    def query(product, *more):
        asked[product] += 1
        return real(product, *more)

    shop.database.query = query
    for second in range(15):
        shop.prices.warm(popular=100, lanes=3)
        shop.loop.run_until(second + 0.95)
    assert len(asked) > 90 and set(asked.values()) == {1}


def test_bug_a_page_that_the_breaker_refuses_pays_for_a_retry():
    """Bug: every page paid into the retry budget, also one for which nothing was ever sent. While the breaker was
    open the purse filled up, and when it closed there was a storm of retries, paid for by nobody."""
    shop = small_shop(breaker=True, breaker_window=2, retry_budget=0.1, attempts=1, query_cost=9.0)
    for n in range(3):
        open_page(shop, customer=f"c-{n}")
    shop.loop.run_until(2.0)
    assert shop.service.breaker.state(2.0) == "open" and shop.service.budget.firsts == shop.service.count["attempts"] == 3
    for n in range(50):
        open_page(shop, customer=f"d-{n}")
    shop.loop.run_until(3.0)
    assert shop.service.count["breaker_open"] == 50 and shop.service.budget.firsts == 3


def test_bug_a_row_for_a_process_that_has_died_fills_the_new_cache():
    """Bug: the price service restarted, and the answers to the queries of the old process still arrived. They filled
    the cache that had just been emptied, and the counter of the warming queries went below zero."""
    shop = small_shop(db_limit=2)
    waiting = ask_price(shop.prices)
    shop.prices.cache.asked["p-002"] = 1
    shop.loop.run_until(0.15)
    shop.prices.warm(popular=1, lanes=1)
    shop.prices.restart()
    shop.loop.run_until(5.0)
    assert waiting.statuses == ["database"] and shop.prices._warming == 0
    assert not shop.prices.cache.has("p-001", 1.0) and not shop.prices.cache.has("p-002", 1.0)


def test_bug_workers_that_have_become_slower_look_idle():
    """Bug: the judge compared the work with what the workers can do on paper. A long line makes each price slower, so
    workers that were busy all the time did less than 70% of that. The guard said "broken, this is no loop" for ever."""
    lab = drill.Lab(loops.LATE.but(**loops.SLOWER), load=80.0, reloads=0)
    guard = lab.add_guard()
    lab.shop.loop.at(40.0, strike, lab.shop, Shock(1.0, 10.0))
    lab.run(140)
    last = lab.watch.rows[-20:]
    assert lab.states.count("broken") <= 3 and [step["step"] for step in guard.log].count("cut") == 1
    assert sum(r["answers"] for r in last) >= 0.9 * sum(r["visits"] for r in last)


def test_bug_a_process_that_dies_answers_with_old_prices():
    """Bug: when the price service was restarted, whoever waited got an old price from a process that was dead."""
    shop = small_shop(serve_old=60.0, ttl=1.0)
    ask_price(shop.prices)
    shop.loop.run_until(2.0)
    shop.database.station.take_workers(1.0)
    waiting = ask_price(shop.prices)
    shop.loop.run_until(2.2)
    shop.prices.restart()
    assert waiting.statuses == ["database"]


def test_bug_whoever_comes_back_on_time_is_refused_again():
    """Bug: the wait in ``Retry-After`` was rounded to the nearest second. Half of the customers who did as they were
    told came back a moment too early."""
    loop, pages = Loop(), Answers()
    gateway = Gateway(loop, USUAL.but(rate_per_customer=1.0, burst_per_customer=2.0, missing_costs=1.4), Scripted())
    gateway.open("mia", "standard", "browse", "p-900", pages.append)
    gateway.shop.calls[0][1](Page("no_such_product", "mia", "p-900"))
    for _ in range(2):
        gateway.open("mia", "standard", "browse", "p-001", pages.append)
    assert pages.statuses == ["no_such_product", "rate_limit", "rate_limit"]
    wait = gateway.retry_after("mia", "rate_limit")  # 1.4 seconds are missing
    loop.run_until(wait)
    gateway.open("mia", "standard", "browse", "p-001", pages.append)
    assert len(gateway.shop.calls) == 2, f"refused again after {wait} s"


def test_bug_everybody_who_ever_came_stays_in_the_memory():
    """Bug: the gateway kept a bucket for each customer it had ever seen."""
    loop = Loop()
    gateway = Gateway(loop, USUAL, Scripted())
    for n in range(20_000):
        loop.run_until(n / 100)
        gateway.open(f"c-{n}", "standard", "browse", "p-001", lambda page: None)
    assert len(gateway._customers) <= 1_000
    for _ in range(20):
        gateway.open("script", "standard", "browse", "p-001", lambda page: None)
    for n in range(2_000):  # and nobody gets a new bucket by waiting for the tidying
        gateway.open(f"d-{n}", "standard", "browse", "p-001", lambda page: None)
    assert gateway._bucket("script").wait() > 0


def test_bug_one_event_that_fails_stops_the_clock_of_everybody():
    """Bug: an exception in one event ended the thread that moves the clock. No request had an end any more, and every
    customer waited for ever, because of a mistake in one page."""
    loop, came = Loop(), threading.Event()
    clock = RealTime(loop, tick=0.001)
    loop.at(0.01, lambda: 1 / 0)
    loop.at(0.02, came.set)
    clock.start()
    try:
        assert came.wait(30)
    finally:
        clock.stop()


def test_bug_a_counter_above_a_million_stands_still():
    """Bug: the metrics had six digits. Above a million, a counter stood still for minutes and then jumped by ten,
    and every rate on the dashboard was wrong."""
    text = "\n".join([_line("pages_total", {}, 1_234_567), _line("pages_total", {"result": "ok"}, 12_345_678_901)])
    assert parse(text) == {"pages_total": 1_234_567, 'pages_total{result="ok"}': 12_345_678_901}
