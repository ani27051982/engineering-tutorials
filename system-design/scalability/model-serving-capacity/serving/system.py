"""The whole system in one process, without a network: for the examples, the simulated day and most tests.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from functools import partial

from serving.autoscaler import Autoscaler
from serving.fleet import Fleet, WeightsStore
from serving.gateway import Gateway
from serving.loop import Loop
from serving.router import Direct, Router
from serving.settings import Settings
from serving.usage import UsageLog, UsageStore


class System:
    """Gateway, router, servers, autoscaler and usage log on one loop."""

    def __init__(self, settings: Settings, loop: Loop | None = None) -> None:
        """All servers of the start are ready."""
        self.settings = settings
        self.loop = loop or Loop()
        self.router = Router(self.loop, settings.model.name, settings.routing, settings.small.name)
        self.usage = UsageLog(UsageStore())
        self.gateway = Gateway(self.loop, settings, self.router, self.usage)
        self.weights = WeightsStore(self.loop)
        self.fleet = Fleet(self.loop, self.router, settings.batching, self.weights, partial(Direct, old=settings.routing.age > 0))
        self.autoscaler = Autoscaler(self.loop, settings.scaling, settings.model, self.gateway, self.router, self.fleet)
        self.start()

    def start(self) -> None:
        """Put the first servers up."""
        for _ in range(self.settings.servers):
            self.fleet.order(self.settings.model, at_once=True)
        for _ in range(self.settings.small_servers):
            self.fleet.order(self.settings.small, at_once=True)
