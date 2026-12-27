"""Unit: the retry client with its two brakes, and the gateway.

Author: Animesh Kumar Dubey
"""

import pytest

from metastable.breaker import CircuitBreaker, RetryBudget
from metastable.database import Row
from metastable.gateway import Gateway, TokenBucket
from metastable.levers import gateway_stats, shop_stats
from metastable.loop import Loop
from metastable.settings import USUAL
from metastable.shop_service import Page, PageCall, ShopService
from tests.helpers import TINY, Answers, Scripted, open_page, small_shop

pytestmark = pytest.mark.unit

ROW = Row("p-001", 1_000, 7, 1)


class Bench:
    """The shop service in front of a price service that the test plays."""

    def __init__(self, **changes):
        self.loop, self.prices, self.pages = Loop(), Scripted(), Answers()
        self.shop = ShopService(self.loop, USUAL.but(shop_cost=TINY, **changes), self.prices)

    def open(self, left=3.0, group="standard"):
        self.shop.handle(PageCall(f"r-{len(self.pages)}", "mia", group, "browse", "p-001", left), self.pages.append)
        self.loop.run_until(self.loop.now + 2 * TINY)
        return self


def test_a_good_answer_makes_a_page_and_the_discount_belongs_to_the_customer():
    b = Bench().open(group="member")
    b.prices.answer(0, row=ROW, old=True)
    assert b.pages == [Page("ok", "mia", "p-001", 900, 7, True, 1)]


def test_a_product_that_does_not_exist_is_an_answer_and_not_a_failure():
    b = Bench().open()
    b.prices.answer(0, "no_such_product")
    assert b.pages.statuses == ["no_such_product"] and len(b.prices.calls) == 1


def test_an_attempt_that_gets_no_answer_is_given_up_after_a_second_and_made_again():
    b = Bench().open()
    b.loop.run_until(1.5)
    assert len(b.prices.calls) == 2 and b.prices.hung_up == 1
    b.prices.answer(0, row=ROW)  # the first one comes now, for nobody
    assert b.pages == [] and b.shop.count["late_answers"] == 1
    b.prices.answer(1, row=ROW)
    assert b.pages.statuses == ["ok"] and b.pages[0].attempts == 2


def test_after_the_last_attempt_the_reason_is_told():
    b = Bench(attempts=2).open()
    b.prices.answer(0, "busy")
    b.loop.run_until(0.1)
    b.prices.answer(1, "database")
    assert b.pages.statuses == ["database"] and b.shop.count["errors"] == 2


def test_the_page_ends_before_its_attempts_do():
    b = Bench(attempts=9).open(left=2.5)
    b.loop.run_until(9)
    assert len(b.prices.calls) == 3 and b.pages.statuses == ["too_late"]


def test_the_time_that_is_left_is_told_only_if_switched_on():
    assert Bench().open().prices.calls[0][0].left is None
    b = Bench(pass_deadline=True).open(left=1.4)
    b.loop.run_until(1.2)
    assert [round(call.left, 3) for call, _ in b.prices.calls] == [1.0, 0.4]


def test_backoff_waits_a_random_part_of_a_growing_pause():
    b = Bench(backoff=0.2, backoff_cap=0.5)
    pauses = {n: [b.shop.pause(n) for _ in range(200)] for n in (2, 3, 4)}
    for n, longest in ((2, 0.2), (3, 0.4), (4, 0.5)):
        assert 0 <= min(pauses[n]) < 0.1 * longest and 0.9 * longest < max(pauses[n]) <= longest
    assert Bench().shop.pause(2) == 0.0


def test_an_answer_during_the_pause_is_too_late():
    b = Bench(backoff=0.5).open()
    b.loop.run_until(1.0 + 3 * TINY)
    b.prices.answer(0, row=ROW)
    assert b.pages == [] and b.shop.count["late_answers"] == 1
    b.loop.run_until(1.6)
    b.prices.answer(1, row=ROW)
    assert b.pages.statuses == ["ok"]


def test_a_pause_longer_than_the_page_has_time_is_the_end():
    b = Bench(backoff=8.0, backoff_cap=8.0).open(left=1.0)
    b.prices.answer(0, "busy")
    b.loop.run_until(9)
    assert b.pages.statuses == ["busy"] and b.shop.budget.retries == 0


def test_the_guard_can_switch_retries_off():
    b = Bench()
    b.shop.retries_on = False
    b.open()
    b.prices.answer(0, "busy")
    assert b.pages.statuses == ["busy"] and len(b.prices.calls) == 1


def test_a_page_that_waited_too_long_for_the_shop_itself_is_not_begun():
    b = Bench(shop_workers=1)
    b.shop.station.take_workers(1.0)
    b.open(left=1.0)
    b.loop.run_until(2.0)
    b.shop.station.take_workers(0.0)
    b.loop.run_until(2.1)
    assert b.pages.statuses == ["too_late"] and not b.prices.calls


def test_the_shop_refuses_when_its_line_is_full_and_drops_what_expired():
    b = Bench(shop_workers=1, queue_cap=TINY)
    b.shop.station.take_workers(1.0)
    b.open().open()
    assert b.pages.statuses == ["busy"]
    b = Bench(shop_workers=1, drop_expired=True)
    b.shop.station.take_workers(1.0)
    b.open(left=1.0)
    b.loop.run_until(2.0)
    b.shop.station.take_workers(0.0)
    assert b.pages.statuses == ["dropped"]


def test_a_restart_ends_every_page_and_hangs_up():
    b = Bench(breaker=True, backoff=1.0).open().open()
    b.prices.answer(1, "busy")  # this one is in its pause
    b.shop.budget.firsts = 99
    b.shop.restart()
    b.loop.run_until(9)
    assert b.pages.statuses == ["down", "down"] and b.prices.hung_up == 1 and b.shop.budget.firsts == 0
    assert b.shop.breaker.state(9) == "closed" and len(b.prices.calls) == 2


def test_a_restarted_shop_has_a_new_breaker():
    b = Bench(breaker=True, breaker_window=2, attempts=1).open().open()
    b.prices.answer(0, "busy")
    b.prices.answer(1, "busy")
    assert b.shop.breaker.state(b.loop.now) == "open"
    b.shop.restart()
    assert b.shop.breaker.state(b.loop.now) == "closed" and b.shop.breaker.opened == 0
    b.open()
    assert len(b.prices.calls) == 3


def test_the_numbers_of_the_brakes_come_from_the_settings():
    b = Bench(breaker=True, breaker_window=2, breaker_pause=2.0, attempts=1, retry_budget=0.5, retry_budget_most=1.0).open().open()
    b.prices.answer(0, "busy")
    b.prices.answer(1, "busy")
    assert b.shop.breaker.state(1.9) == "open" and b.shop.breaker.state(2.1) == "half_open"
    assert (b.shop.budget.ratio, b.shop.budget.most) == (0.5, 1.0)


def test_only_retries_that_were_sent_are_counted_as_such():
    b = Bench(breaker=True, breaker_window=2, backoff=1.0).open().open()
    b.prices.answer(0, "busy")
    b.prices.answer(1, "busy")  # now the breaker is open, and it refuses both second attempts
    b.loop.run_until(3)
    assert b.pages.statuses == ["breaker_open"] * 2 and b.shop.budget.retries == 2
    assert b.shop.count["attempts"] == 2 and shop_stats(b.shop)["retries"] == 0
    b = Bench().open()
    b.loop.run_until(9)
    assert shop_stats(b.shop)["retries"] == 2 and shop_stats(b.shop)["timeouts"] == 3 and b.shop.count["attempts"] == 3


def test_an_open_breaker_ends_the_page_at_once():
    b = Bench(breaker=True, breaker_window=2, attempts=1).open().open()
    b.prices.answer(0, "busy")
    b.prices.answer(1, "busy")
    b.open()
    assert b.pages.statuses == ["busy", "busy", "breaker_open"] and len(b.prices.calls) == 2


# -- the two brakes -----------------------------------------------------------------------------------------
def test_ten_first_attempts_pay_for_one_retry():
    budget = RetryBudget(0.1, most=10.0)
    assert not budget.take()
    for _ in range(10):
        budget.first()
    assert budget.take() and not budget.take()
    assert (budget.firsts, budget.retries) == (10, 1)


def test_the_budget_saves_only_so_much():
    budget = RetryBudget(0.5, most=2.0)
    for _ in range(100):
        budget.first()
    assert [budget.take() for _ in range(3)] == [True, True, False]


def test_without_a_budget_every_retry_is_allowed():
    budget = RetryBudget(None, most=10.0)
    assert all(budget.take() for _ in range(5)) and budget.retries == 5


def test_the_breaker_opens_at_half_and_one_call_looks_after_the_pause():
    breaker = CircuitBreaker(window=4, share=0.5, pause=5.0)
    tickets = [breaker.allow(0) for _ in range(5)]
    for ok, ticket in zip((True, True, False), tickets):
        breaker.result(ticket, ok, 1)
    assert breaker.state(1) == "closed"
    breaker.result(tickets[3], False, 1)
    assert breaker.state(1) == "open" and breaker.allow(1) is None and breaker.opened == 1
    breaker.result(tickets[4], True, 2)  # an old call; it says nothing about now
    assert breaker.state(5.9) == "open" and breaker.state(6) == "half_open"
    probe = breaker.allow(6)
    assert probe is not None and breaker.allow(6) is None
    breaker.result(probe, False, 7)
    assert breaker.state(11.9) == "open" and breaker.opened == 2
    breaker.result(breaker.allow(12), True, 12.5)
    assert breaker.state(12.5) == "closed" and breaker.allow(12.5) is not None


def test_a_breaker_that_has_closed_again_has_forgotten_the_bad_calls():
    breaker = CircuitBreaker(window=4, share=0.5, pause=5.0)
    for ticket in [breaker.allow(0) for _ in range(4)]:
        breaker.result(ticket, False, 0)
    breaker.result(breaker.allow(5), True, 5)
    for n in range(3):  # with the four old failures in its memory the first bad call would open it
        breaker.result(breaker.allow(5), False, 5)
        assert breaker.state(5) == "closed", n
    breaker.result(breaker.allow(5), True, 5)
    assert breaker.state(5) == "open"


# -- the gateway --------------------------------------------------------------------------------------------
class Door:
    """The gateway in front of a shop that the test plays."""

    def __init__(self, **changes):
        self.loop, self.shop, self.pages = Loop(), Scripted(), Answers()
        self.gateway = Gateway(self.loop, USUAL.but(**changes), self.shop)

    def open(self, customer="mia", kind="browse", product="p-001"):
        self.gateway.open(customer, "standard", kind, product, self.pages.append)
        return self

    def answer(self, number, status="ok"):
        call, reply = self.shop.calls[number]
        reply(Page(status, call.customer, call.product))


def test_a_page_is_answered_once_whoever_comes_first():
    d = Door().open().open()
    d.answer(0)
    d.loop.run_until(5)
    d.answer(1)  # after the gateway has given up
    assert d.pages.statuses == ["ok", "too_late"] and [p.id for p in d.pages] == ["r-000001", "r-000002"]
    assert d.gateway.inside == 0 and d.shop.hung_up == 1


def test_a_shop_that_cannot_be_hung_up_is_fine_as_well():
    shop = small_shop()
    shop.prices.station.take_workers(1.0)
    pages = open_page(shop)
    shop.loop.run_until(9)
    assert pages.statuses == ["too_late"]


def test_each_customer_has_a_bucket_of_their_own():
    d = Door(rate_per_customer=1.0, burst_per_customer=2.0)
    for _ in range(3):
        d.open("mia")
    d.open("noor")
    assert d.pages.statuses == ["rate_limit"] and len(d.shop.calls) == 3
    assert d.gateway.retry_after("mia", "rate_limit") == 1 and d.gateway.retry_after("mia", "busy") == 2
    d.loop.run_until(1.0)
    d.open("mia")
    assert len(d.shop.calls) == 4


def test_products_that_do_not_exist_cost_more():
    d = Door(rate_per_customer=1.0, burst_per_customer=6.0, missing_costs=4.0)
    d.open(product="p-900")
    d.answer(0, "no_such_product")
    d.open().open()
    assert d.pages.statuses == ["no_such_product", "rate_limit"]
    assert d.gateway.retry_after("mia", "rate_limit") == 1


def test_a_full_house_keeps_its_last_places_for_those_who_buy():
    d = Door(in_flight=5, checkout_share=0.2)
    for _ in range(4):
        d.open()
    d.open().open(kind="checkout").open(kind="checkout")
    assert d.pages.statuses == ["full", "full"] and d.gateway.inside == 5


def test_the_limit_of_the_guard_lets_checkouts_in_first():
    d = Door()
    d.gateway.set_limit(20.0)  # a burst of 5, one of them for checkouts
    for _ in range(6):
        d.open("a").open("b")
    assert d.pages.statuses == ["limited"] * 8
    d.open("c", "checkout")
    assert len(d.shop.calls) == 5
    d.gateway.set_limit(None)
    d.open("c")
    assert len(d.shop.calls) == 6 and d.gateway.limit is None


def test_a_very_low_limit_still_lets_somebody_look_around():
    d = Door()
    d.gateway.set_limit(1.0)
    for second in range(20):
        d.loop.run_until(second)
        d.open(f"c-{second}")
    assert len(d.shop.calls) >= 19


def test_somebody_who_presses_reload_is_counted_as_such():
    d = Door(in_flight=0)
    d.open().open()  # the second one comes just after the first has failed
    d.open(product="p-002")
    d.loop.run_until(6)
    d.open()
    assert d.gateway.count["offered"] == 4 and d.gateway.count["again"] == 1


def test_a_failed_page_is_remembered_for_one_reload_and_not_for_the_next_visit():
    d = Door().open()
    d.answer(0, "busy")
    d.open()  # the reload
    d.answer(1)
    d.open()  # she got her page, and looks at it once more
    assert d.gateway.count["again"] == 1


def test_what_one_customer_asks_beyond_their_limit_is_nobody_s_load():
    d = Door(rate_per_customer=1.0, burst_per_customer=2.0)
    for _ in range(50):
        d.open("script")
    d.open("noor").answer(0)
    d.answer(1, "busy")
    d.gateway.set_limit(1e-9)
    for name in "abc":  # two places at the door, and a third customer who finds none
        d.open(name, "checkout")
    assert d.gateway.count["offered"] == 54 and d.gateway.count["rate_limit"] == 48
    stats = gateway_stats(d.gateway)
    assert (stats["offered"], stats["again"], stats["good"], stats["bad"]) == (6, 0, 1, 1)


def test_the_list_of_failed_pages_has_an_end():
    d = Door(in_flight=0)
    for n in range(10_050):
        d.open(f"c-{n}")
    assert len(d.gateway._failed) == 10_000


def test_a_bucket_fills_at_its_rate_and_never_above_its_size():
    bucket = TokenBucket(rate=2.0, burst=3.0, now=0.0)
    assert [bucket.take(0) for _ in range(4)] == [True, True, True, False]
    assert not bucket.take(0.4) and bucket.wait() == pytest.approx(0.1)
    assert bucket.take(0.5)
    assert [bucket.take(100) for _ in range(4)] == [True, True, True, False]
    assert not bucket.take(100.5, keep=1.0) and bucket.take(101.0, keep=1.0)
    assert not bucket.full(101.9) and bucket.full(102.0)


def test_a_bucket_that_was_full_and_is_gone_can_still_be_charged():
    """The page of a product that does not exist takes three seconds. In the meantime the bucket was thrown away."""
    d = Door(rate_per_customer=1.0, burst_per_customer=6.0, missing_costs=4.0)
    d.open(product="p-900")
    del d.gateway._customers["mia"]
    d.answer(0, "no_such_product")
    d.open().open().open()
    assert d.pages.statuses == ["no_such_product", "rate_limit"]
