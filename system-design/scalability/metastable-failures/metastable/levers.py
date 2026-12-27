"""What the guard can read and what it can change, for a shop in the same process.

The running system does the same over signed HTTP calls (:class:`metastable.live.HttpFleet`). Every change
carries the term of the guard that makes it, and a service takes no order from an older term. So a guard
that slept for a minute and wakes up in the middle of somebody else's recovery can do no harm.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Protocol

from metastable.gateway import Gateway
from metastable.price_service import PriceService
from metastable.shop import Shop
from metastable.shop_service import ShopService


@dataclass(frozen=True)
class Levers:
    """The position of the two levers that stay where they are put."""

    limit: float | None = None  #: pages a second at the gateway
    retries: bool = True


class StaleTerm(Exception):
    """The order comes from a guard that is no longer in charge, or it has been here before."""


class Unreachable(Exception):
    """A service gives no answer. The guard then does nothing, because it does not know enough."""


class Fleet(Protocol):
    """All services, as the guard sees them."""

    def read(self) -> dict[str, dict[str, Any]]:
        """The counters of every service, by name: ``gateway``, ``shop``, ``price``, ``database``."""

    def apply(self, term: int, levers: Levers) -> None:
        """Put both levers into this position."""

    def set_limit(self, term: int, limit: float | None) -> None:
        """Move only the limit at the gateway."""

    def set_retries(self, term: int, on: bool) -> None:
        """Switch only the retries of the shop."""

    def empty(self, term: int) -> int:
        """Throw away everything that waits; returns how much."""

    def warm(self, term: int, popular: int, lanes: int) -> int:
        """Load popular products that are missing, ``lanes`` at a time; returns how many have not been asked for yet."""


def gateway_stats(gateway: Gateway) -> dict[str, Any]:
    """The numbers of the gateway since it started."""
    c = gateway.count
    # What one customer asks beyond their own limit is left out everywhere. It costs nothing, and it is not more
    # people: otherwise one script that is refused all day would look like a crowd, and stop every recovery.
    ended = sum(c[name] for name in Gateway.STATUS if name != "rate_limit")
    refused = c["full"] + c["limited"]
    good = c["ok"] + c["no_such_product"]
    return {"offered": c["offered"] - c["rate_limit"], "again": c["again"], "good": good, "bad": ended - good - refused,
            "limit": gateway.limit, "inside": gateway.inside}


def shop_stats(shop: ShopService) -> dict[str, Any]:
    """The numbers of the shop service since it started."""
    return {"pages": shop.count["pages"], "attempts": shop.count["attempts"], "retries_on": shop.retries_on,
            "retries": shop.count["retries"], "timeouts": shop.count["timeouts"],
            "breaker": shop.breaker.state(shop.loop.now) if shop.breaker else "none",
            "breaker_opened": shop.breaker.opened if shop.breaker else 0}


def _station(station: Any) -> dict[str, Any]:
    return {"done": station.stats.done, "busy": round(station.stats.busy, 6), "line": len(station.waiting),
            "workers": station.workers - station.away}


def price_stats(prices: PriceService) -> dict[str, Any]:
    """The numbers of the price service since it started."""
    c = prices.count
    return {**_station(prices.station), "hits": c["hits"], "misses": c["misses"], "queries": c["queries"],
            "warm": round(prices.cache.warm_share(prices.loop.now), 4)}


def database_stats(prices: PriceService) -> dict[str, Any]:
    """The numbers of the database since it started."""
    return {**_station(prices.database.station), "up": prices.database.up}


class Gate:
    """Lets each order of the newest term pass once. One of these stands in front of the levers of each service."""

    def __init__(self) -> None:
        """No order yet."""
        self.term = self.number = 0

    def check(self, term: int, number: int | None = None) -> None:
        """Raise :class:`StaleTerm` for an order from the past.

        ``number`` goes up with every order that comes over a network. Without it, somebody who has recorded an order
        could send it again while its signature is young, and bring back a limit that has been changed since.
        """
        if term < self.term:
            raise StaleTerm(f"term {term} is over, now it is {self.term}")
        if term > self.term:
            self.term, self.number = term, 0
        if number is not None:
            if number <= self.number:
                raise StaleTerm(f"order {number} of term {term} has come after order {self.number}")
            self.number = number


class DirectFleet:
    """:class:`Fleet` for a shop in the same process."""

    def __init__(self, shop: Shop) -> None:
        """One gate is enough where there is one process."""
        self._shop = shop
        self._gate = Gate()

    def read(self) -> dict[str, dict[str, Any]]:
        """See :class:`Fleet`."""
        shop = self._shop
        return {"gateway": gateway_stats(shop.gateway), "shop": shop_stats(shop.service),
                "price": price_stats(shop.prices), "database": database_stats(shop.prices)}

    def apply(self, term: int, levers: Levers) -> None:
        """See :class:`Fleet`."""
        self.set_limit(term, levers.limit)
        self.set_retries(term, levers.retries)

    def set_limit(self, term: int, limit: float | None) -> None:
        """See :class:`Fleet`."""
        self._gate.check(term)
        self._shop.gateway.set_limit(limit)

    def set_retries(self, term: int, on: bool) -> None:
        """See :class:`Fleet`."""
        self._gate.check(term)
        self._shop.service.retries_on = on

    def empty(self, term: int) -> int:
        """See :class:`Fleet`."""
        self._gate.check(term)
        return self._shop.empty_queues()

    def warm(self, term: int, popular: int, lanes: int) -> int:
        """See :class:`Fleet`."""
        self._gate.check(term)
        return self._shop.prices.warm(popular, lanes)
