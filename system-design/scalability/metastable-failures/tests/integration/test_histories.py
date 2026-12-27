"""Integration: random histories on the virtual clock, with the real services and one or two guards.

Each seed picks the settings, the load, the shocks, new prices, and guards that die or sleep. After every history the
same things have to be true. Two tests at the end break something on purpose, to show that this one would notice.

Author: Animesh Kumar Dubey
"""

import random
from collections import Counter

import pytest

from metastable.guard import Guard, Plan
from metastable.levers import DirectFleet
from metastable.settings import FULL, USUAL
from metastable.shop_service import DISCOUNT
from metastable.sim.lab import Shock, strike
from metastable.sim.people import People
from metastable.shop import Shop
from metastable.store import Notebook

pytestmark = pytest.mark.integration

#: With every fix, the shop is well again this many seconds after the last shock.
BOUND = 60


class History:
    """One random history of about five minutes."""

    def __init__(self, seed, full):
        self.rng = rng = random.Random(seed)
        settings = FULL if full else USUAL.but(
            attempts=rng.randint(1, 4), backoff=rng.choice((0.0, 0.1, 1.0)), retry_budget=rng.choice((None, 0.1, 0.3)), breaker=rng.random() < 0.3,
            pass_deadline=rng.random() < 0.3, drop_expired=rng.random() < 0.3, newest_first=rng.random() < 0.3, queue_cap=rng.choice((0.5, 2.0, float("inf"))),
            one_fetch=rng.random() < 0.4, late_fill=rng.random() < 0.4, serve_old=rng.choice((0.0, 60.0)), in_flight=rng.choice((30, float("inf"))))
        self.settings = settings.but(price_workers=2, db_limit=rng.randint(1, 3), products=150)
        self.shop = Shop(self.settings, seed=seed)
        self.loop = self.shop.loop
        self.replies = Counter()
        self.pages = 0
        self.problems = []
        self.floor = {}  # product to the version that every page must have that was asked for from now on
        self._listen()
        self.load = rng.uniform(5, 35)
        self.people = People(self.shop, self.load, seed=seed, reloads=rng.randint(0, 1))
        self.people.fill_cache()
        self.book = Notebook()
        self.guards = [self._guard("guard-1"), self._guard("guard-2")]
        self.asleep = {}
        self.last_shock = 0.0
        self._plan()
        self.loop.at(1.0, self._round)

    def _guard(self, name):
        return Guard(name, self.settings, DirectFleet(self.shop), self.book, lambda: self.loop.now, Plan(rest=10.0), 2.0)

    def _listen(self):
        """Look at every page on its way in and out."""
        gateway, real = self.shop.gateway, self.shop.gateway.open

        def open_(customer, group, kind, product, reply):
            self.pages += 1
            number, floor = self.pages, self.floor.get(product, 1)
            group = "member" if number % 2 else "standard"

            def answered(page):
                self.replies[number] += 1
                if page.customer != customer or page.product != product:
                    self.problems.append(f"page {number} is somebody else's")
                if page.status == "ok":
                    possible = {row.price_cents * (100 - DISCOUNT[group]) // 100 for row in self.versions[product] if row.version >= floor}
                    if page.price_cents not in possible:
                        self.problems.append(f"page {number}: a wrong price or one from before it was asked")
                reply(page)

            real(customer, group, kind, product, answered)

        gateway.open = open_
        self.versions = {name: [row] for name, row in self.shop.database.rows.items()}

    def _plan(self):
        rng = self.rng
        for _ in range(rng.randint(1, 3)):
            begin, shock = rng.uniform(5, 100), Shock(rng.choice((0.5, 1.0)), rng.uniform(1, 10), rng.choice(("price", "database", "both")), rng.choice((0.0, 1.0)))
            self.loop.at(begin, strike, self.shop, shock)
            self.last_shock = max(self.last_shock, begin + shock.duration)
        for _ in range(8):
            self.loop.at(rng.uniform(1, 150), self._new_price, f"p-{int(150 * rng.random() ** 3):03d}")
        for _ in range(rng.randint(0, 3)):
            self.loop.at(rng.uniform(5, 150), self._sleep, rng.randrange(2), rng.uniform(3, 40))
        if rng.random() < 0.3:
            begin = rng.uniform(5, 100)
            self.loop.at(begin, self.shop.database.die)
            self.loop.at(begin + 5, self.shop.database.come_back)
            self.last_shock = max(self.last_shock, begin + 5)

    def _new_price(self, product):
        row = self.shop.prices.set_price(product, self.rng.randrange(100, 9_000))
        self.versions[product].append(row)
        self.floor[product] = row.version

    def _sleep(self, which, seconds):
        self.asleep[which] = self.loop.now + seconds

    def _round(self):
        for which, guard in enumerate(self.guards):
            if self.loop.now >= self.asleep.get(which, 0.0):
                guard.round()
        self.loop.after(1.0, self._round)

    def play(self):
        """Run it, let the street empty, and return everything that is wrong."""
        settings, shop = self.settings, self.shop
        self.loop.run_until(self.last_shock + BOUND)
        begin = int(self.loop.now)
        self.loop.run_until(begin + 20)
        self.well = self._served(begin, begin + 15)
        self.loop.run_until(320)
        self.people.set_rate(0.0)
        self.loop.run_until(360)
        problems = list(self.problems)
        if set(self.replies.values()) != {1} or len(self.replies) != self.pages:
            problems.append("a page without an answer, or with two")
        if shop.database.station.stats.peak_running > settings.db_limit:
            problems.append("too many queries at a time")
        budget = shop.service.budget
        if settings.retry_budget is not None and budget.retries > settings.retry_budget * budget.firsts + 1e-6:
            problems.append("more retries than the budget has")
        if shop.gateway.inside:
            problems.append("somebody is still inside")
        if self.book.recovery.step != "idle":
            problems.append(f"the recovery has not ended: {self.book.recovery}")
        return problems

    def _served(self, begin, end):
        seconds = [self.people.seconds[n] for n in range(begin, end) if n in self.people.seconds]
        return sum(s.served for s in seconds) / max(1, sum(s.visits for s in seconds))


@pytest.mark.parametrize("block", range(4))
def test_random_histories_of_random_shops(block):
    for seed in range(block * 10, block * 10 + 10):
        assert History(seed, full=False).play() == [], seed


@pytest.mark.parametrize("block", range(4))
def test_with_every_fix_it_always_comes_back(block):
    for seed in range(100 + block * 10, 110 + block * 10):
        history = History(seed, full=True)
        assert history.play() == [], seed
        assert history.well > 0.9, f"seed {seed}: only {history.well:.0%} served {BOUND} s after the last shock"


def test_the_histories_notice_a_fetch_that_is_joined_after_a_write(monkeypatch):
    """The bug: a reader who comes after a write joins the query that began before it."""
    def set_price(prices, product, price_cents):
        row = prices.database.write(product, price_cents)
        prices.cache.forget(product, row.version)
        return row  # and the shared query stays where it is

    monkeypatch.setattr("metastable.price_service.PriceService.set_price", set_price)
    assert any(any("from before" in p for p in History(seed, full=True).play()) for seed in range(100, 140))


def test_the_histories_notice_that_the_usual_shop_does_not_come_back():
    histories = []
    for seed in range(100, 110):
        history = History(seed, full=True)
        shop = History(seed, full=True)
        del history
        for guard in shop.guards:
            guard.on = False
        shop.shop.prices.settings = shop.shop.service.settings = USUAL.but(price_workers=2, db_limit=shop.settings.db_limit, products=150)
        for station in (shop.shop.prices.station, shop.shop.database.station):
            station.rules.cap, station.rules.drop_expired = float("inf"), False
        shop.shop.gateway.settings = USUAL
        shop.play()
        histories.append(shop.well)
    assert min(histories) < 0.1
