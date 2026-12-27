"""The whole shop in one process: gateway, shop service, price service, cache and database, wired directly.

This is what the simulations drive. The running system uses the same classes with HTTP between them
(:mod:`metastable.live`).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable

from metastable.database import Database
from metastable.gateway import Gateway
from metastable.loop import Loop
from metastable.price_service import PriceCall, PriceService, Reply
from metastable.settings import USUAL, Settings
from metastable.shop_service import Page, PageCall, ShopService


class _Direct:
    """A network without distance: a call is a function call."""

    def __init__(self, service: PriceService | ShopService) -> None:
        self._service = service

    def send(self, call: PriceCall | PageCall, reply: Reply | Callable[[Page], None]) -> None:
        self._service.handle(call, reply)


class Shop:
    """All services on one loop."""

    def __init__(self, settings: Settings = USUAL, loop: Loop | None = None, seed: int = 1) -> None:
        """Everything is up, and the cache is empty."""
        self.settings = settings
        self.loop = loop or Loop()
        self.database = Database(self.loop, settings)
        self.prices = PriceService(self.loop, settings, self.database, seed)
        self.service = ShopService(self.loop, settings, _Direct(self.prices), seed + 1)
        self.gateway = Gateway(self.loop, settings, _Direct(self.service))

    def empty_queues(self) -> int:
        """Throw away everything that waits anywhere; returns how much."""
        return self.service.station.empty() + self.prices.station.empty() + self.database.station.empty()
