"""The guard's notebook: who is in charge, and how far the recovery has come.

It is the guard's own small store. One entry says who holds the lease and until when. The term goes up each
time somebody else takes over. The other entry is the state of the recovery, written *before* a step is
done, so that the next guard can go on from there.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from dataclasses import dataclass


@dataclass(frozen=True)
class Recovery:
    """How far a recovery has come."""

    step: str = "idle"
    since: float = 0.0  #: when this step began
    began: float = 0.0  #: when the recovery began
    limit: float | None = None  #: the limit at the gateway that belongs to this step
    base: float = 0.0  #: the limit to fall back to when a raise was too much
    falls: int = 0  #: how often that has happened
    reason: str = ""


class Notebook:
    """Lease and recovery, with compare-and-set. Thread-safe. Its content outlives any guard."""

    def __init__(self) -> None:
        """Nobody in charge, nothing going on."""
        self._lock = threading.Lock()
        self._holder = ""
        self._until = 0.0
        self.term = 0
        self.recovery = Recovery()
        self.up = True

    def lead(self, name: str, now: float, seconds: float) -> int | None:
        """Take or extend the lease. The term if ``name`` is in charge, None if somebody else is."""
        with self._lock:
            if not self.up or (self._holder != name and now < self._until):
                return None
            if self._holder != name or now >= self._until:
                # Also when it is the same guard: it was away for longer than its lease, and others may have acted.
                self.term += 1
            self._holder, self._until = name, now + seconds
            return self.term

    def take_over(self, name: str, now: float, seconds: float) -> int:
        """Take the lease from whoever has it. For people only; a guard has to wait.

        This also works while the notebook is down (``up`` is False): the new term is then only in the memory of this
        process. That is on purpose. When everything is broken, a person must still be able to move a lever, and the
        services take the order, because its term is higher than any they have seen. Nothing is written: no recovery
        begins, none is ended, and no guard acts until the notebook is back. A recovery that was running then goes on
        and moves the levers again, so switch the guard off first.
        """
        with self._lock:
            self.term += 1
            self._holder, self._until = name, now + seconds
            return self.term

    def release(self, term: int) -> None:
        """Give the lease back, so that the next guard need not wait for its end."""
        with self._lock:
            if term == self.term:
                self._until = 0.0

    def leader(self, now: float) -> str | None:
        """Who is in charge, if anybody is."""
        with self._lock:
            return self._holder if now < self._until else None

    def write(self, term: int, recovery: Recovery) -> bool:
        """Save the next step. False for a guard whose term is over."""
        with self._lock:
            if not self.up or term != self.term:
                return False
            self.recovery = recovery
            return True
