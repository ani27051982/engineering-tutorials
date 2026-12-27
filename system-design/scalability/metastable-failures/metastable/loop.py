"""Time and order: one list of timed events, moved by a simulation, by a test, or by the real clock.

Every service in this lesson is written as "do this now, and that at time t". Nothing sleeps and nothing
reads the wall clock. So the same code runs in three ways:

* :meth:`Loop.run_until`: a simulation jumps from event to event, a day in seconds;
* :meth:`Loop.advance`: a test over real HTTP moves the clock in explicit steps. Before each step it waits
  until every message that is on its way has arrived (:meth:`Loop.settle`), so the result does not depend
  on how fast the machine is;
* :class:`RealTime`: ``make run``, one thread that follows the real clock.

All state of the services is changed under :attr:`Loop.lock`. A simulation has one thread and never takes it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import logging
import threading
import time
from collections.abc import Callable
from typing import Any


class Loop:
    """A clock that only moves when somebody moves it, and the events that wait for it."""

    def __init__(self) -> None:
        """Start at second 0 with nothing to do."""
        self.now = 0.0
        self.lock = threading.RLock()
        #: If set, the services tell it what happens to each call. Example 1 follows one page with it.
        self.trace: Callable[[str, str, float], None] | None = None
        self._heap: list[list[Any]] = []
        self._count = 0
        self._change = threading.Condition(self.lock)
        self._calls: set[str] = set()  # calls whose sender still waits
        self._travelling: set[tuple[str, str]] = set()  # messages that somebody has sent and nobody has read

    # -- events ------------------------------------------------------------------------------------------
    def at(self, when: float, action: Callable[..., None], *args: Any) -> list[Any]:
        """Run ``action(*args)`` at time ``when``. The result can be given to :meth:`cancel`."""
        self._count += 1
        event = [when, self._count, action, args]
        heapq.heappush(self._heap, event)
        return event

    def after(self, delay: float, action: Callable[..., None], *args: Any) -> list[Any]:
        """Run ``action(*args)`` in ``delay`` seconds."""
        return self.at(self.now + delay, action, *args)

    @staticmethod
    def cancel(event: list[Any]) -> None:
        """Take an event back. It stays in the list and does nothing, which is cheaper than finding it."""
        event[2] = None

    def next_time(self) -> float | None:
        """When the next event is due; None if there is none."""
        while self._heap and self._heap[0][2] is None:
            heapq.heappop(self._heap)
        return self._heap[0][0] if self._heap else None

    def run_until(self, end: float) -> None:
        """Run everything that is due up to ``end``, in order, and leave the clock there."""
        heap, pop = self._heap, heapq.heappop
        while heap and heap[0][0] <= end:
            when, _, action, args = pop(heap)
            if action is not None:
                self.now = max(self.now, when)
                action(*args)
        self.now = max(self.now, end)

    # -- messages between services that talk over a network ------------------------------------------------
    def sent(self, call: str) -> None:
        """A request leaves its sender."""
        with self.lock:
            self._calls.add(call)
            self._travelling.add((call, "request"))

    def arrived(self, call: str) -> None:
        """The other side has the request, and from now on only the clock can make it go on."""
        with self.lock:
            self._travelling.discard((call, "request"))
            self._change.notify_all()

    def answered(self, call: str) -> None:
        """An answer leaves. If the sender has given up there is nobody to wait for it."""
        with self.lock:
            if call in self._calls:
                self._travelling.add((call, "answer"))

    def finished(self, call: str) -> bool:
        """The sender has its answer, or has given up. False if that had happened before."""
        with self.lock:
            known = call in self._calls
            self._calls.discard(call)
            self._travelling -= {(call, "request"), (call, "answer")}
            self._change.notify_all()
            return known

    def settle(self, limit: float = 30.0) -> None:
        """Wait until no message is on its way. ``limit`` is in real seconds, and only a broken test reaches it."""
        with self.lock:
            if not self._change.wait_for(lambda: not self._travelling, timeout=limit):
                raise TimeoutError(f"still on their way: {sorted(self._travelling)[:3]}")

    def advance(self, seconds: float) -> None:
        """Move the clock over real HTTP: run the events of one moment, let their messages arrive, go on."""
        end = self.now + seconds
        while True:
            self.settle()
            with self.lock:
                due = self.next_time()
                if due is None or due > end:
                    self.now = end
                    return
                self.run_until(max(due, self.now))


class RealTime:
    """Drives a :class:`Loop` with the real clock, on a thread of its own."""

    def __init__(self, loop: Loop, tick: float = 0.005) -> None:
        """``tick`` is how late an event may run. The thread looks that often and holds the lock only briefly."""
        self._loop = loop
        self._tick = tick
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._run, name="clock", daemon=True)

    def start(self) -> None:
        """Begin at the time that the loop has now."""
        self._thread.start()

    def _run(self) -> None:
        begin = time.monotonic() - self._loop.now
        while not self._stop.wait(self._tick):
            with self._loop.lock:
                try:
                    self._loop.run_until(time.monotonic() - begin)
                except Exception:  # one event has failed. Without a clock every other request would wait for ever
                    logging.getLogger("metastable").exception("an event failed, the clock goes on")

    def stop(self) -> None:
        """Stop the clock and wait for the thread."""
        self._stop.set()
        self._thread.join()
