"""Shared by the integration tests: a shop on real ports whose clock the test moves, and customers who use HTTP.

No test here depends on how fast something runs. The clock stands still until every message has arrived. A request
that waits is held open until the step that answers it, or that ends its time.

Author: Animesh Kumar Dubey
"""

import random
import threading
import time
from collections import Counter

import pytest

from metastable.database import first_rows, product_name
from metastable.keys import Keys, make_login
from metastable.live import LiveShop
from metastable.loadtest import call
from metastable.settings import USUAL

#: Fifty prices and ten queries a second. The hidden capacity is 10 / 6 = 1.7 pages a second.
SMALL = USUAL.but(price_workers=2, db_limit=1, query_cost=0.1, products=240, queue_cap=20.0, rate_per_customer=100.0, burst_per_customer=100.0)
LOAD = 12.0
#: In real seconds, and only a broken test ever waits so long.
LIMIT = 30


def wait_for(condition):
    """Wait for a state, never for a time."""
    deadline = time.monotonic() + LIMIT
    while not condition():
        assert time.monotonic() < deadline, "it never happened"
        time.sleep(0.005)


class Street:
    """Customers who come at random, ask over HTTP, and press reload once when they get nothing."""

    def __init__(self, stage, rate, seed=5):
        self.stage, self.rate = stage, rate
        self.random = random.Random(seed)
        self.ended = Counter()  # request number to how often it has ended
        self.wrong = []  # answers with somebody else's name or a price that is not right
        self.good = Counter()  # second to good pages
        self.came = Counter()  # second to visits
        self.rows = first_rows(stage.shop.settings.products)
        self._numbers = 0
        stage.shop.loop.after(0.0, self._come)

    def _come(self):
        if self.rate:
            self.stage.shop.loop.after(round(self.random.expovariate(self.rate), 6), self._come)
            self.came[int(self.stage.shop.loop.now)] += 1
            self._start(f"c-{self.random.randrange(500)}", product_name(int(240 * self.random.random() ** 3)), True)

    def _start(self, customer, product, may_reload):
        self._numbers += 1
        number = f"client-{self._numbers}"
        self.ended[number] = 0
        self.stage.shop.loop.sent(number)
        threading.Thread(target=self._ask, args=(number, customer, product, may_reload), daemon=True).start()

    def _ask(self, number, customer, product, may_reload):
        loop = self.stage.shop.loop
        status, _, body = call(self.stage.shop.front.port, "GET", f"/products/{product}", self.stage.login(customer), **{"X-Call": number})
        with loop.lock:
            self.ended[number] += 1
            if status == 200:
                self.good[int(loop.now)] += 1
                if (body["customer"], body["product"], body["price_cents"]) != (customer, product, self.rows[product].price_cents):
                    self.wrong.append(body)
            elif may_reload:
                loop.after(1.0, self._start, customer, product, False)
            loop.finished(number)

    def served(self, begin, end):
        """The share of the visits of these seconds that got a page, by the clock."""
        return sum(self.good[n] for n in range(begin, end)) / max(1, sum(self.came[n] for n in range(begin, end)))


class Stage:
    """A shop on real ports, its guards, and the operators."""

    def __init__(self, settings=SMALL, **more):
        self.keys = Keys.from_env({})
        self.shop = LiveShop(settings, self.keys, reloads=2.0, lab=True, **more)
        self.guards = list(self.shop.guards)

    @property
    def now(self):
        return int(self.shop.now())

    def login(self, name, **claims):
        return make_login(self.keys.login, name, self.shop.now(), **{"group": "standard", **claims})

    def go(self, seconds):
        """Second after second: time passes, then every living guard makes its round."""
        for _ in range(seconds):
            self.shop.loop.advance(1.0)
            for guard in self.guards:
                guard.round()

    def admin(self, method, path, body=None, role="operator"):
        login = make_login(self.keys.admin, role, 0.0, 10_000_000, role=role)
        status, _, answer = call(self.shop.back.port, method, f"/admin/{path}", login, body)
        return status, answer

    def ask(self, method, path, customer="mia", body=None, **headers):
        """One request that is answered without time passing."""
        return call(self.shop.front.port, method, path, self.login(customer) if customer else "", body, **headers)

    def warm(self, rate=LOAD):
        """The cache of a shop that has been open for a while."""
        self.shop.people.rate = rate
        self.shop.people.fill_cache()


@pytest.fixture
def stage():
    """Factory for stages. Afterwards every door is closed and no thread is left."""
    before = threading.active_count()
    stages = []

    def build(*args, **more):
        stages.append(Stage(*args, **more))
        return stages[-1]

    yield build
    for one in stages:
        one.shop.close()
    wait_for(lambda: threading.active_count() <= before)
