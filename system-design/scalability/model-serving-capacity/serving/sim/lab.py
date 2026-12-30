"""The laboratory: send requests, write down what became of each, and sum it up.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import gc
import multiprocessing
import os
import signal
from collections import Counter
from collections.abc import Callable, Iterable, Iterator, Sequence
from concurrent.futures import ProcessPoolExecutor
from statistics import median
from typing import Any

from serving.engine import ModelServer
from serving.formulas import percentile
from serving.loop import Loop
from serving.settings import Batching, Model, Promise
from serving.system import System
from serving.work import Client, End, Hangup, Listener, Work

PROMISE = Promise()
#: Every experiment is run with this many different crowds. The golden files have four; ``SEEDS=8 make examples`` checks
#: that nothing on the page hangs on that.
SEEDS = tuple(range(1, int(os.environ.get("SEEDS", 4)) + 1))


class Asked:
    """One request of a simulation and what became of it. It listens to its own answer."""

    __slots__ = ("came", "end", "first", "last", "loop", "work")

    def __init__(self, loop: Loop, work: Work) -> None:
        self.loop, self.work = loop, work
        self.came = loop.now
        self.first: float | None = None
        self.last: float | None = None
        self.end: End | None = None

    def words(self, number: int, words: Sequence[str]) -> None:
        """The first word; a drawn prompt says no more, unless it has changed the server."""
        if self.first is None:
            self.first = self.loop.now

    def ended(self, end: End) -> None:
        """The end."""
        self.end, self.last = end, self.loop.now

    @property
    def waited(self) -> float | None:
        """Seconds until the first word."""
        return None if self.first is None else self.first - self.came

    @property
    def pace(self) -> float:
        """Seconds between two words, on average over the answer."""
        assert self.first is not None and self.last is not None and self.end is not None
        return (self.last - self.first) / max(1, self.end.written - 1)

    def good(self, promise: Promise = PROMISE) -> bool:
        """Whether it was answered as promised."""
        if self.end is None or not self.end.answered or self.last is None or self.waited is None:
            return False
        if self.work.kind != "chat":
            return self.last - self.came <= promise.job
        return self.waited <= promise.first + 1e-9 and self.pace <= promise.word + 1e-9


class Crowd:
    """Sends requests to somebody and keeps all of them."""

    def __init__(self, loop: Loop, send: Callable[[Work, Listener], Any], *streams: Iterator[tuple[float, Work]]) -> None:
        """Every stream gives times and requests, in order."""
        self.loop, self._send = loop, send
        self.asked: list[Asked] = []
        for stream in streams:
            self._next(stream)

    def _next(self, stream: Iterator[tuple[float, Work]]) -> None:
        found = next(stream, None)
        if found is not None:
            self.loop.at(found[0], self._come, stream, found[1])

    def _come(self, stream: Iterator[tuple[float, Work]], work: Work) -> None:
        one = Asked(self.loop, work)
        self.asked.append(one)
        self._send(work, one)
        self._next(stream)


class Lone:
    """One server without a gateway or a router, for the examples about the batch and the memory."""

    def __init__(self, model: Model, batching: Batching) -> None:
        """An empty server on a loop of its own."""
        self.loop = Loop()
        self.server = ModelServer(self.loop, "alone", model, batching)
        self._number = 0

    def send(self, work: Work, listener: Listener) -> Hangup:
        """See :class:`~serving.work.Client`."""
        self._number += 1
        work.id = work.id or f"r-{self._number}"
        run = self.server.submit(work, listener)
        return lambda: self.server.cancel(run)


def crowd(system: System, *streams: Iterator[tuple[float, Work]]) -> Crowd:
    """People in front of a whole system: through the gateway."""
    return Crowd(system.loop, lambda work, one: system.gateway.open(work.customer, work, one), *streams)


def behind(loop: Loop, client: Client, *streams: Iterator[tuple[float, Work]]) -> Crowd:
    """People in front of a router or of one server, without a gateway."""
    return Crowd(loop, client.send, *streams)


# -- summing up ------------------------------------------------------------------------------------------------
def of_counter(count: Counter[float], share: float) -> float | None:
    """The same for a counter of values."""
    total, seen = sum(count.values()), 0
    for value in sorted(count):
        seen += count[value]
        if seen >= share * total:
            return value
    return None


def firsts(asked: Iterable[Asked], digits: int = 2) -> dict[str, float | None]:
    """Seconds until the first word: half, 95 and 99 of 100 have it by then. Who never got one is not in here."""
    waited = [a.waited for a in asked if a.waited is not None]
    return {f"first_p{round(100 * s)}_s": round(percentile(waited, s), digits) if waited else None for s in (0.5, 0.95, 0.99)}


def gaps(servers: Iterable[ModelServer]) -> dict[str, float | None]:
    """Milliseconds between two words of chats, over all words."""
    total: Counter[float] = Counter()
    for server in servers:
        total += server.count.gaps
    return {f"gap_p{round(100 * s)}_ms": None if (v := of_counter(total, s)) is None else round(1000 * v)
            for s in (0.5, 0.95, 0.99)}


def pct(part: float, whole: float, digits: int = 1) -> float | None:
    """Percent. None if there is no whole."""
    return round(100 * part / whole, digits) if whole else None


def between(asked: Iterable[Asked], begin: float, end: float) -> list[Asked]:
    """Those who came in this time."""
    return [a for a in asked if begin <= a.came < end]


def useful(asked: Sequence[Asked], promise: Promise = PROMISE) -> float | None:
    """Percent of the requests that got what was promised."""
    return pct(sum(a.good(promise) for a in asked), len(asked))


def middle(values: Iterable[float | None], digits: int = 1) -> float | None:
    """The median of those that are numbers. None if there is none: with other settings a whole crowd may get nothing."""
    known = [v for v in values if v is not None]
    return round(median(known), digits) if known else None


def middles(runs: Sequence[dict[str, Any]], digits: int = 1) -> dict[str, Any]:
    """The same for each field of several runs."""
    return {key: middle([r[key] for r in runs], digits) for key in runs[0]}


# -- many experiments at once --------------------------------------------------------------------------------------
def _worker() -> None:
    signal.signal(signal.SIGINT, signal.SIG_DFL)  # see spread()
    # A simulation makes millions of small objects and hardly any rubbish. Looking for it costs time.
    gc.set_threshold(200_000, 50, 50)


def _call(function: Callable[..., Any], arguments: tuple[Any, ...]) -> Any:
    return function(*arguments)


def spread(calls: Iterable[tuple[Any, ...]]) -> list[Any]:
    """Each call is ``(function, argument, ...)``. All of them, on all processors, results in the order of the calls."""
    calls = list(calls)
    processes = min(len(calls), len(os.sched_getaffinity(0)))
    if processes < 2:
        return [function(*arguments) for function, *arguments in calls]
    # "spawn", because a copy of a process that has threads (a test run with servers) may never wake up.
    # Ctrl-C reaches all processes, and ends each of them on the spot. As an exception it could stop the pool while that is
    # closing, and then workers and program would wait for each other for ever.
    before = signal.signal(signal.SIGINT, signal.SIG_DFL)
    try:
        with ProcessPoolExecutor(processes, multiprocessing.get_context("spawn"), _worker) as pool:
            return list(pool.map(_call, [c[0] for c in calls], [tuple(c[1:]) for c in calls]))
    finally:
        signal.signal(signal.SIGINT, before)
