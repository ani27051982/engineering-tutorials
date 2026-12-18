"""Clocks and id generators: the adapters behind the core's ``Clock`` and ``IdGenerator`` ports.

The domain core never imports ``time`` or ``random`` (the import-boundary
test forbids both). It asks a :class:`~bank.domain.ports.Clock` for the time
and an :class:`~bank.domain.ports.IdGenerator` for new ids, so a test or the
virtual-clock simulation can make every run identical.

Times are milliseconds. :class:`FakeClock` only moves when told to;
:class:`SystemClock` reads the wall clock for ``make run``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import threading
import time


class SystemClock:
    """The real wall clock, used by the HTTP server of ``make run``."""

    def now_ms(self) -> float:
        """Return the current wall-clock time in whole milliseconds."""
        return time.time_ns() // 1_000_000

    def sleep_ms(self, ms: float) -> None:
        """Really wait ``ms`` milliseconds (used by the fake legacy payment system in ``make run``)."""
        if ms > 0:
            time.sleep(ms / 1000)


class FakeClock:
    """A clock that only moves when a test tells it to. Thread-safe."""

    def __init__(self, start_ms: float = 0) -> None:
        """Start the clock at ``start_ms``."""
        self._now = float(start_ms)
        self._lock = threading.Lock()

    def now_ms(self) -> float:
        """Return the current fake time."""
        with self._lock:
            return self._now

    def advance(self, ms: float) -> None:
        """Move time forward by ``ms``; going backwards is refused."""
        if ms < 0:
            raise ValueError("the clock cannot go backwards")
        with self._lock:
            self._now += ms

    def sleep_ms(self, ms: float) -> None:
        """A sleep on a fake clock just moves it forward."""
        self.advance(max(0.0, ms))


class SequentialIds:
    """``tr_000001``, ``ev_000002``... one counter per prefix. Thread-safe and deterministic.

    ``run`` adds a per-process part (``tr_mj3k2a_000001``) so a process that
    restarts on the same sqlite files never reuses an id; tests leave it empty.
    """

    def __init__(self, run: str = "") -> None:
        """Start every prefix at 1."""
        self._run = f"{run}_" if run else ""
        self._counters: dict[str, itertools.count] = {}
        self._lock = threading.Lock()

    def next_id(self, prefix: str) -> str:
        """Return the next id for ``prefix``."""
        with self._lock:
            counter = self._counters.setdefault(prefix, itertools.count(1))
            return f"{prefix}_{self._run}{next(counter):06d}"


def run_ids() -> SequentialIds:
    """Ids unique across restarts: the run part is the start time in base 36 milliseconds."""
    n, digits = time.time_ns() // 1_000_000, ""
    while n:
        n, r = divmod(n, 36)
        digits = "0123456789abcdefghijklmnopqrstuvwxyz"[r] + digits
    return SequentialIds(digits)
