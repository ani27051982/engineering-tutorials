"""How many servers should there be? A signal, a target for it, and some spare ones.

No request waits for the autoscaler. If it is dead, the servers that are there go on. The six signals are the ones that
example 7 compares:

* ``busy``: share of the time in which a step runs. One single request is enough to make it 1;
* ``rate``: requests a second, for each server;
* ``queue``: requests that wait for their first word, for each server;
* ``memory``: share of the prompt memory that is held;
* ``first``: the 95th percentile of the seconds until the first word, over the last ``Scaling.window`` seconds;
* ``inside``: requests that run or wait, for each server.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from collections import deque
from typing import Any

from serving.fleet import Fleet
from serving.formulas import percentile
from serving.gateway import Gateway
from serving.loop import Loop
from serving.router import Router
from serving.settings import MINUTE, Model, Scaling

SIGNALS = ("busy", "rate", "queue", "memory", "first", "inside")


class Gauges:
    """Reads the six signals. Rates are taken over the time since the last look."""

    def __init__(self, loop: Loop, gateway: Gateway, router: Router, window: float = Scaling.window) -> None:
        """Begins to count now. ``window`` is for the first words."""
        self.loop, self.gateway, self.router, self.window = loop, gateway, router, window
        self._at, self._asked = loop.now, gateway.count["asked"]
        self._busy: dict[str, float] = {}

    def read(self) -> dict[str, float]:
        """All signals, each for one server that is ready."""
        now = self.loop.now
        # Who is leaving gets nothing new. What it still has is no reason to order another one, and it is no help either.
        large = [e for e in self.router.entries.values() if e.model.name == self.router.model]
        entries, leaving = [e for e in large if not e.draining], sum(len(e.trips) for e in large if e.draining)
        seconds, n = max(now - self._at, 1e-9), max(1, len(entries))
        asked, load = self.gateway.count["asked"], self.router.load()
        reports = {e.name: self.router.view(e) for e in entries}
        busy = sum(max(0.0, report.busy - self._busy.get(name, 0.0)) for name, report in reports.items())
        first = self.gateway.first_words(now - self.window)
        found = {"busy": min(1.0, busy / seconds / n), "rate": (asked - self._asked) / seconds / n,
                 "queue": (load["waiting"] + sum(e.unread for e in entries)) / n,
                 "memory": sum(1 - report.free / report.limit for report in reports.values()) / n,
                 "first": percentile(first, 0.95) if first else 0.0,
                 "inside": (load["chat"] + load["job"] - leaving) / n}
        self._at, self._asked, self._busy = now, asked, {name: report.busy for name, report in reports.items()}
        return found


class Autoscaler:
    """Looks every few seconds and orders or retires servers of the large model. Of the smaller one it only replaces
    those that have died."""

    def __init__(self, loop: Loop, scaling: Scaling, model: Model, gateway: Gateway, router: Router, fleet: Fleet) -> None:
        """The first look comes after ``scaling.every`` seconds."""
        self.loop, self.scaling, self.model, self.router, self.fleet = loop, scaling, model, router, fleet
        self.gauges = Gauges(loop, gateway, router, scaling.window)
        self.on = True  #: see :meth:`switch`
        self._new = False  # just switched on: it has not seen anything yet
        self.want = 0  #: what the last look has found
        self.looked = loop.now
        self.log: deque[dict[str, Any]] = deque(maxlen=1_000)  #: every order, with its reason
        self._needed_at = loop.now  # when the servers of today were all needed for the last time
        if scaling.signal is not None:
            loop.after(scaling.every, self._round)

    def switch(self, on: bool) -> None:
        """Off, it does nothing. Switched on again it begins anew: what it saw before, and how calm it was then, say
        nothing about now. Its first look only reads the signals, and the second one may order or retire."""
        if on and not self.on:
            self.gauges = Gauges(self.loop, self.gauges.gateway, self.router, self.scaling.window)
            self._new = True
        self.on = on

    def _round(self) -> None:
        self.loop.after(self.scaling.every, self._round)
        if self.on and self._new:
            self._new, self.looked, self._needed_at = False, self.loop.now, self.loop.now
            self.gauges.read()
        elif self.on:
            self.look()

    def look(self) -> None:
        """One decision."""
        s, now = self.scaling, self.loop.now
        name = self.model.name
        ready, coming = self.fleet.here(name, "ready"), self.fleet.here(name, "machine", "weights", "warming")
        value = self.gauges.read()[s.signal or "inside"]
        # So many servers would have the target. The small number keeps 2.0000001 from becoming 3.
        need = math.ceil(max(1, len(ready)) * value / s.target - 1e-6)
        self.want = min(s.most, max(s.least, need + s.spare))
        self.looked = now
        # The number of the smaller ones is not decided here. But one that has died is replaced.
        for model in list(self.fleet.dead):  # each order takes one out
            if model.name != name:
                self._note("replace", self.fleet.order(model), value)
        self.fleet.dead.clear()
        there = len(ready) + len(coming)
        if self.want >= there:
            self._needed_at = now
        if self.want > there:
            for _ in range(self.want - there):
                self._note("order", self.fleet.order(self.model), value)
        elif self.want < there and now - self._needed_at >= s.calm:
            # One at a time, first one that is not ready yet, otherwise the one with the least to do.
            member = coming[-1] if coming else min(ready, key=lambda m: len(self.router.entries[m.name].trips)
                                                   if m.name in self.router.entries else 0)
            self._note("retire", member.name, value)
            self.fleet.retire(member.name, s.drain, s.drain_most)
            self._needed_at = now - s.calm + min(s.calm, MINUTE)

    def _note(self, what: str, name: str, value: float) -> None:
        self.log.append({"at": round(self.loop.now, 3), "what": what, "server": name, "signal": self.scaling.signal,
                         "value": round(value, 3)})
