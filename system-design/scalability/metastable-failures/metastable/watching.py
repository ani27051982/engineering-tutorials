"""From counters to a judgement: how is the shop, how much could it take, and is it stuck?

Three things look the same on a dashboard: a shop that is stuck, a shop with more customers than it can
serve, and a shop whose database is slow. In all three the errors are high. They need different answers, and
one of the answers makes the other two worse. This module tells them apart by what the workers do.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import deque
from dataclasses import dataclass
from statistics import median
from typing import Any

from metastable.formulas import Capacity, capacity
from metastable.settings import ALWAYS, Settings

#: Below this share of good answers something is wrong.
GOOD_ENOUGH = 0.9
#: Work counts as slow when it takes this many times longer than usual.
SLOW = 1.5
#: The prices or the database count as busy from this share of what they can do. One of the two is enough.
BUSY = 0.7


@dataclass(frozen=True)
class Reading:
    """What happened between two looks, as rates per second."""

    at: float
    offered: float  #: pages that customers asked for
    again: float  #: of these, by somebody whose page had just failed
    good: float
    bad: float  #: pages that were let in and failed
    attempts: float
    prices: float  #: prices looked up
    price_cost: float | None  #: seconds of work for one, None if there was none
    price_workers: int
    price_line: int
    queries: float
    query_cost: float | None
    query_workers: int  #: queries at a time; 0 if the database is down
    query_line: int
    hit: float | None
    warm: float

    @property
    def useful(self) -> float | None:
        """The share of the pages that ended well. None if none ended."""
        ended = self.good + self.bad
        return self.good / ended if ended else None


def reading(before: dict[str, dict[str, Any]], after: dict[str, dict[str, Any]], at: float, seconds: float) -> Reading:
    """The difference between two reads of all counters."""
    def rate(service: str, name: str) -> float:
        # A service that was restarted counts from 0 again. Its own number is then the best that is known.
        old, new = before[service][name], after[service][name]
        return (new - old if new >= old else new) / seconds

    gate, price, db = after["gateway"], after["price"], after["database"]
    hits, misses = rate("price", "hits"), rate("price", "misses")
    done, queries = rate("price", "done"), rate("database", "done")
    return Reading(
        at=at, offered=rate("gateway", "offered"), again=rate("gateway", "again"), good=rate("gateway", "good"),
        bad=rate("gateway", "bad"), attempts=rate("shop", "attempts"), prices=done, price_cost=rate("price", "busy") / done if done else None, price_workers=price["workers"],
        price_line=price["line"], queries=queries, query_cost=rate("database", "busy") / queries if queries else None,
        query_workers=db["workers"] if db["up"] else 0, query_line=db["line"],
        hit=hits / (hits + misses) if hits + misses else None, warm=price["warm"])


class Judge:
    """Remembers the last readings and says what state the shop is in."""

    def __init__(self, settings: Settings, reloads: float = 1.0, remember: int = 30, hit: float = 0.8) -> None:
        """``reloads`` is how many pages a visit asks for when all fail. No counter shows that on a good day.

        ``hit`` is the hit ratio to expect until a healthy minute has shown the real one. Without it, a shop that
        never came up after a cold start would look like one with too many customers.
        """
        self.settings = settings
        self.reloads = reloads
        self.last: deque[Reading] = deque(maxlen=remember)
        # What is expected counts like ten good seconds. One lucky second of a bad start must not outweigh it.
        self._price_cost: deque[float] = deque([settings.price_cost] * 10, maxlen=remember)
        self._query_cost: deque[float] = deque([settings.query_cost] * 10, maxlen=remember)
        self._hit: deque[float] = deque([hit] * 10, maxlen=remember)

    # -- how much could it take? ---------------------------------------------------------------------------
    def capacity(self) -> Capacity:
        """Both capacities from live numbers: what a price and a query cost today, and how many workers are up."""
        queries = self.last[-1].query_workers / median(self._query_cost)
        hit = median(self._hit)
        if self.settings.ttl < ALWAYS:
            # Seconds without one miss prove that the cache is good, not that it can never go cold.
            hit = min(hit, 0.99)
        return capacity(self.settings, hit, self.reloads, self.prices(), queries)

    def prices(self) -> float:
        """What the price workers can do today, however warm the cache is."""
        return self.last[-1].price_workers / median(self._price_cost)

    def load(self, rounds: int = 5) -> float:
        """How many pages people want, over the last rounds. Somebody who presses reload is not one more person."""
        last = list(self.last)[-rounds:]
        return sum(r.offered - r.again for r in last) / len(last)

    # -- how is it? ----------------------------------------------------------------------------------------
    def look(self, r: Reading) -> str:
        """Take a reading and name the state. The names are explained in :data:`STATES`."""
        self.last.append(r)
        s = self.settings
        if r.useful is not None and r.useful >= GOOD_ENOUGH:
            # Only a healthy minute teaches what is usual.
            for memory, value in ((self._price_cost, r.price_cost), (self._query_cost, r.query_cost), (self._hit, r.hit)):
                if value is not None:
                    memory.append(value)
            return "fragile" if self.load() > self.capacity().hidden else "healthy"
        if r.useful is None:
            return "quiet"
        slow = any(cost is not None and cost > SLOW * usual * (s.slowest if queue else 1.0) for cost, usual, queue in (
            (r.price_cost, median(self._price_cost), s.slow_from), (r.query_cost, median(self._query_cost), 0)))
        if slow or r.price_workers < s.price_workers or r.query_workers < s.db_limit:
            return "cause_still_there"
        if self.load() > self.capacity().advertised * 1.05:
            return "too_much_load"
        # Against what they can do today: a release may have made each price slower for good, and a long line does it too.
        prices = self.prices() / (s.slowest if s.slow_from else 1.0)
        if r.prices < BUSY * prices and r.queries < BUSY * r.query_workers / median(self._query_cost):
            return "broken"
        return "draining" if self._drains() else "stuck"

    def _drains(self, rounds: int = 5, soon: float = 20.0) -> bool:
        """Do the lines get shorter, fast enough to be gone soon? Then waiting is the best thing to do."""
        if len(self.last) < rounds:
            return False
        first, last = self.last[-rounds], self.last[-1]
        lines = [(first.price_line, last.price_line), (first.query_line, last.query_line)]
        falls = [(a - b) / (last.at - first.at) for a, b in lines]
        return all(b == 0 or (fall > 0 and b / fall <= soon) for (_, b), fall in zip(lines, falls)) and any(
            fall > 0 for fall in falls)


STATES = {
    "blind": "a service does not answer the guard, so it does nothing",
    "quiet": "no page ended in the last second: nobody asked, or everybody still waits or was refused",
    "healthy": "pages come out well, and the load is below the hidden capacity",
    "fragile": "pages come out well, but one shock would be enough to keep it down",
    "cause_still_there": "workers are missing or slow: repair that, nothing else will help",
    "too_much_load": "more customers than it can serve on its best day: limit, scale out, or wait",
    "broken": "pages fail and the workers have little to do: look for a fault, this is not a loop",
    "draining": "a line is left over and gets shorter: wait",
    "stuck": "the prices or the database are busy, nothing is slow, and hardly any page comes out: recover",
}
