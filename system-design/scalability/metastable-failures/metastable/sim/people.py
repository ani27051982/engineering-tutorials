"""The people in front of the shop: they come at random, look at popular products, and some press reload.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import itertools
import random
from dataclasses import dataclass, field
from typing import TYPE_CHECKING

from metastable.database import product_name
from metastable.shop_service import Page

if TYPE_CHECKING:
    from metastable.shop import Shop

#: How unequal the products are: number n is asked for in proportion to 1 / n to this power.
SKEW = 0.8


@dataclass
class Second:
    """What happened in one second. Visits, served and failed belong to the second in which the visit began."""

    visits: int = 0
    pages: int = 0  #: pages that were asked for in this second, reloads included
    served: int = 0  #: visits that got their page in the end
    failed: int = 0
    answers: int = 0  #: good pages that went out in this second, whenever they were asked for
    old: int = 0
    refused: int = 0  #: pages that the gateway did not let in
    waits: list[float] = field(default_factory=list)  #: seconds until the page came, for those served


class People:
    """Visits at a rate that can be changed at any time."""

    def __init__(self, shop: Shop, rate: float, seed: int = 11, reloads: int = 0, reload_share: float = 1.0,
                 checkout_share: float = 0.1, keep: int | None = None) -> None:
        """After a failure, ``reload_share`` of the people try again after about a second, up to ``reloads`` times.

        ``keep`` is how many seconds of records to keep; None keeps all.
        """
        self.keep = keep
        self.shop, self.loop = shop, shop.loop
        self.rate = 0.0
        self.reloads, self.reload_share, self.checkout_share = reloads, reload_share, checkout_share
        self.random = random.Random(seed)
        weights = [1 / (n + 1) ** SKEW for n in range(shop.settings.products)]
        self.popularity = [w / sum(weights) for w in weights]
        self._cumulative = list(itertools.accumulate(self.popularity))
        self._names = [product_name(n) for n in range(shop.settings.products)]
        self.seconds: dict[int, Second] = {}
        self._next: list | None = None
        self.set_rate(rate)

    def set_rate(self, rate: float) -> None:
        """More or fewer people from now on."""
        if self._next is not None:
            self.loop.cancel(self._next)
            self._next = None
        self.rate = rate
        if rate > 0:
            self._wait()

    def _wait(self) -> None:
        # Rounded, so that the last bit of a logarithm cannot change a golden file on another machine.
        self._next = self.loop.after(round(self.random.expovariate(self.rate), 6), self._come)

    def _come(self) -> None:
        self._wait()
        roll = self.random.random
        product = self._names[min(bisect.bisect(self._cumulative, roll()), len(self._names) - 1)]
        kind = "checkout" if roll() < self.checkout_share else "browse"
        begin = self.second()
        begin.visits += 1
        self._ask(begin, f"c-{int(roll() * 5_000):04d}", kind, product, self.loop.now, 0)

    def second(self) -> Second:
        """The record of the current second."""
        number = int(self.loop.now)
        record = self.seconds.get(number)
        if record is None:
            record = self.seconds[number] = Second()
            if self.keep is not None:
                for old in [n for n in self.seconds if n < number - self.keep]:
                    del self.seconds[old]
        return record

    def _ask(self, begin: Second, customer: str, kind: str, product: str, came: float, reloads: int) -> None:
        self.second().pages += 1  # not the second of the visit: a reload comes a second or more later

        def reply(page: Page) -> None:
            if page.status == "ok":
                now = self.second()
                now.answers += 1
                now.old += page.old
                begin.served += 1
                begin.waits.append(self.loop.now - came)
                return
            if page.status in ("rate_limit", "full", "limited"):
                self.second().refused += 1
            if reloads < self.reloads and self.random.random() < self.reload_share:
                self.loop.after(0.5 + self.random.random(), self._ask, begin, customer, kind, product, came, reloads + 1)
            else:
                begin.failed += 1

        self.shop.gateway.open(customer, "standard", kind, product, reply)

    def fill_cache(self, share: float = 1.0) -> None:
        """Put the cache into the state that it has on a quiet day at this rate, or with less than that."""
        shop, now = self.shop, self.loop.now
        ttl = shop.settings.ttl
        for name, p in zip(self._names, self.popularity):
            asked = self.rate * p * ttl
            if self.random.random() < share * asked / (1 + asked):
                shop.prices.cache.fill(name, shop.database.rows[name], now - ttl * 0.9 * self.random.random())
            shop.prices.cache.asked[name] = max(1, round(1_000 * p))


def hit_ratio(rate: float, ttl: float, products: int) -> float:
    """The share of questions that the cache answers on a quiet day, from the popularity and the time to live."""
    weights = [1 / (n + 1) ** SKEW for n in range(products)]
    total = sum(weights)
    ttl *= 0.95  # an entry lives up to a tenth shorter, see PriceCache.fill
    return sum((w / total) * (a := rate * w / total * ttl) / (1 + a) for w in weights)
