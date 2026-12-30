"""Time and order: one list of timed events, moved by a simulation, by a test, or by the real clock.

Every service in this lesson says "do this at time t". Nothing sleeps and nothing reads the wall clock. So the same
code runs in three ways:

* :meth:`Loop.run_until`: a simulation jumps from event to event, a day in a minute;
* :meth:`Loop.advance`: a test over real HTTP moves the clock in steps. Before each step it waits until every message
  that is on its way has been read (:meth:`Loop.settle`). An answer is a stream here, so each word is a message of its
  own. The result does not depend on how fast the machine is;
* :class:`RealTime`: ``make run``, one thread that follows the real clock.

All state of the services is changed under :attr:`Loop.lock`. A simulation has one thread and never takes it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import logging
import threading
import time
from collections import Counter
from collections.abc import Callable
from typing import Any


class Loop:
    """A clock that only moves when somebody moves it, and the events that wait for it."""

    def __init__(self, now: float = 0.0) -> None:
        """Nothing to do. Simulations and tests begin at second 0, a real service at the time of day."""
        self.now = now
        self.lock = threading.RLock()
        self._heap: list[list[Any]] = []
        self._count = 0
        self._change = threading.Condition(self.lock)
        self._callers: set[str] = set()  # calls whose sender still listens
        self._served: set[str] = set()  # calls that some server is working on
        self._moving: Counter[str] = Counter()  # call to messages that were sent and not read yet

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
    def cancel(event: list[Any] | None) -> None:
        """Take an event back. It stays in the list and does nothing, which is cheaper than finding it. What it would have
        been called with is let go at once: the patience with a job ends hours after the job, and its prompt is long."""
        if event is not None:
            event[2], event[3] = None, ()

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
            self._callers.add(call)
            self._moving[call] += 1

    def arrived(self, call: str) -> None:
        """The other side has read the request. From now on only the clock can make it go on."""
        with self.lock:
            if call in self._callers:
                self._served.add(call)
                self._read(call)

    def answered(self, call: str) -> None:
        """A piece of an answer leaves. If the sender has given up, nobody will read it and nobody waits for that."""
        with self.lock:
            if call in self._callers:
                self._moving[call] += 1

    def received(self, call: str) -> None:
        """The sender has read one piece, and everything that follows from it has been done."""
        with self.lock:
            if call in self._callers:
                self._read(call)

    def _read(self, call: str) -> None:
        self._moving[call] -= 1
        if self._moving[call] <= 0:
            del self._moving[call]
        self._change.notify_all()

    def finished(self, call: str) -> bool:
        """The sender has the end of its answer. False if it had stopped listening before."""
        with self.lock:
            if call not in self._callers:
                return False  # it has hung up, and the clock still waits until the other side knows
            self._callers.discard(call)
            self._moving.pop(call, None)
            self._change.notify_all()
            return True

    def left(self, call: str) -> None:
        """The sender hangs up in the middle. The clock waits until the server has noticed, see :meth:`over`."""
        with self.lock:
            if self.finished(call) and call in self._served:
                self._moving[call] = 1

    def over(self, call: str) -> None:
        """The server is done with this call, or has noticed that the caller has left."""
        with self.lock:
            self._served.discard(call)
            if call not in self._callers:
                self._moving.pop(call, None)
                self._change.notify_all()

    def settle(self, limit: float = 30.0) -> None:
        """Wait until no message is on its way. ``limit`` is in real seconds, and only a broken test reaches it."""
        with self.lock:
            if not self._change.wait_for(lambda: not self._moving, timeout=limit):
                raise TimeoutError(f"still on their way: {sorted(self._moving)[:3]}")

    def advance(self, seconds: float) -> None:
        """Move the clock over real HTTP: run the events of one moment, let their messages arrive, go on."""
        end = self.now + seconds
        while True:
            self.settle()
            with self.lock:
                if self._moving:
                    continue  # a customer has just come, between the look and the lock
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
                except Exception:  # one event has failed. Without a clock every answer would stop
                    logging.getLogger("serving").exception("an event failed, the clock goes on")

    def stop(self) -> None:
        """Stop the clock and wait for the thread."""
        self._stop.set()
        self._thread.join()
