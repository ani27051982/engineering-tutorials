"""The servers: ordering one, loading its weights, taking it out without cutting an answer.

A new server is ready after minutes. It needs a machine, then the weights of the model from the weights store, then a
moment to get warm. It costs money from the first of these minutes on.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import Counter, defaultdict, deque
from collections.abc import Callable
from dataclasses import dataclass

from serving.engine import Counts, ModelServer
from serving.loop import Loop
from serving.router import Direct, Router, ServerClient
from serving.settings import HOUR, Batching, Model


class WeightsStore:
    """Where the weights of the models lie. It may be slow, or away; what was loaded so far is not lost."""

    def __init__(self, loop: Loop) -> None:
        """As quick as the models say."""
        self.loop = loop
        self.slow = 1.0
        self.up = True

    def load(self, model: Model, done: Callable[[], None], left: float | None = None) -> None:
        """Call ``done`` when everything is there. ``left`` is in seconds at the usual speed."""
        left = model.weights if left is None else left
        if left <= 1e-9:
            done()
            return
        # While the store is away nothing comes, and once a second is often enough to look whether it is back.
        step, comes = (min(1.0, left * self.slow), 1 / self.slow) if self.up else (1.0, 0.0)
        self.loop.after(step, self.load, model, done, left - step * comes)


@dataclass
class Member:
    """One server of the fleet, from the order to the end."""

    name: str
    model: Model
    ordered: float
    state: str = "machine"  #: then "weights", "warming", "ready", "draining"
    ready: float | None = None
    server: ModelServer | None = None


#: So many servers that are gone are kept with everything they have counted. Of older ones only the sum is left.
GONE = 1_000


class Fleet:
    """All servers of both models."""

    def __init__(self, loop: Loop, router: Router, batching: Batching, weights: WeightsStore,
                 opens: Callable[[ModelServer], ServerClient] = Direct, closes: Callable[[str], None] = lambda name: None) -> None:
        """``opens`` puts a new server on the network and ``closes`` takes it off again."""
        self.loop, self.router, self.batching, self.weights = loop, router, batching, weights
        self._opens, self._closes = opens, closes
        self.members: dict[str, Member] = {}
        self.done: deque[ModelServer] = deque()  #: servers that are gone, the last :data:`GONE`
        self.before = Counts()  #: the sum of what servers have done that are not even in there any more
        self.dead: deque[Model] = deque(maxlen=GONE)  #: models of servers that died, or never got a port, and that nobody has replaced
        self.count: Counter[str] = Counter()
        self._numbers: Counter[str] = Counter()
        self._seconds: dict[str, float] = defaultdict(float)
        router.on_gone = self._gone

    # -- in ----------------------------------------------------------------------------------------------------
    def order(self, model: Model, at_once: bool = False) -> str:
        """One more server. ``at_once`` is for those that are there when everything begins."""
        self._numbers[model.name] += 1
        member = Member(f"{model.name}-{self._numbers[model.name]}", model, self.loop.now)
        self.members[member.name] = member
        self.count["ordered"] += 1
        if model in self.dead:
            self.dead.remove(model)  # whoever has ordered it, one is replaced
        if at_once:
            self._ready(member)
        else:
            self.loop.after(model.machine, self._load, member)
        return member.name

    def _is_here(self, member: Member) -> bool:
        return self.members.get(member.name) is member  # it may have been taken back while it was starting

    def _load(self, member: Member) -> None:
        if self._is_here(member):
            member.state = "weights"
            self.weights.load(member.model, lambda: self._warm(member))

    def _warm(self, member: Member) -> None:
        member.state = "warming"
        self.loop.after(member.model.warm_up, self._ready, member)

    def _ready(self, member: Member) -> None:
        if self._is_here(member):
            server = ModelServer(self.loop, member.name, member.model, self.batching)
            try:
                way = self._opens(server)
            except Exception:  # no port or no thread for it. Nobody could reach it, so it must not count as a server
                self._out(member)
                self.dead.append(member.model)
                raise
            member.server, member.state, member.ready = server, "ready", self.loop.now
            self.router.add(member.name, way, member.model)

    # -- out ---------------------------------------------------------------------------------------------------
    def retire(self, name: str, drain: bool = True, longest: float = 600.0) -> None:
        """One server less. With ``drain`` it gets nothing new and finishes its answers, for ``longest`` seconds at most.
        What it still has after that goes on at another server."""
        member = self.members[name]
        if member.server is None or not drain:
            self._out(member)
            return
        member.state = "draining"
        self.router.drain(name)
        self._empty(member, self.loop.now + longest)

    def _empty(self, member: Member, end: float) -> None:
        if not self._is_here(member):
            return
        entry = self.router.entries.get(member.name)
        if entry is None or not entry.trips or self.loop.now >= end:
            self._out(member)
        else:
            self.loop.after(1.0, self._empty, member, end)

    def _out(self, member: Member) -> None:
        del self.members[member.name]
        self._seconds[member.model.name] += self.loop.now - member.ordered
        if member.server is not None:
            self.router.drain(member.name)  # or what it loses would come right back
            member.server.crash()
            if member.name in self.router.entries:
                self.router.remove(member.name)
            self.done.append(member.server)
            if len(self.done) > GONE:
                self.before.add(self.done.popleft().count)
            self._closes(member.name)

    def kill(self, name: str) -> None:
        """A fault: the server is dead from one moment to the next. Nobody is told; the router finds out."""
        member = self.members[name]
        assert member.server is not None
        self.count["killed"] += 1
        member.server.crash()
        self._closes(name)

    def _gone(self, name: str) -> None:
        member = self.members.get(name)
        if member is not None:
            if member.state != "draining":
                self.dead.append(member.model)
            self._out(member)

    # -- looking -------------------------------------------------------------------------------------------------
    def here(self, model: str, *states: str) -> list[Member]:
        """The members with this model in one of these states."""
        return [m for m in self.members.values() if m.model.name == model and m.state in states]

    def servers(self) -> list[ModelServer]:
        """All servers that there are, and those that were."""
        return [*self.done, *(m.server for m in self.members.values() if m.server is not None)]

    def hours(self, model: str) -> float:
        """Hours that have to be paid, from the order of each server on."""
        now = sum(self.loop.now - m.ordered for m in self.members.values() if m.model.name == model)
        return (self._seconds[model] + now) / HOUR
