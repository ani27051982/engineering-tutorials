"""The circuit breaker in front of one server.

The lesson `patterns/circuit-breaker` builds one in full depth. This is the smallest correct one: when a server dies,
thirty answers break off in the same moment, and the next request should not go there to find out.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


class Breaker:
    """Opens after ``failures`` failures in a row. After ``pause`` seconds it lets one request look."""

    def __init__(self, failures: int, pause: float) -> None:
        """Closed."""
        self.failures, self.pause = failures, pause
        self.in_a_row = 0
        self.opened = 0  #: how often
        self._until: float | None = None
        self._looking = False
        self._age = 0  # goes up when the state changes, so that a call from before says nothing about now

    def state(self, now: float) -> str:
        """``closed``, ``open`` or ``half_open``."""
        if self._until is None:
            return "closed"
        return "open" if now < self._until else "half_open"

    def ready(self, now: float) -> bool:
        """Whether :meth:`enter` may be called."""
        return self._until is None or (now >= self._until and not self._looking)

    def enter(self) -> int:
        """One request goes out. The ticket belongs to its :meth:`result`."""
        self._looking = self._until is not None
        return self._age

    def heard(self, ticket: int, now: float) -> None:
        """The first word has come. For the request that looks this is the success: its end may be minutes away."""
        if self._looking and ticket == self._age:
            self.result(ticket, True, now)

    def result(self, ticket: int, ok: bool | None, now: float) -> None:
        """How the request has ended. None: it says nothing about the server, for example because the customer has left."""
        if ticket != self._age:
            return
        if self._looking:
            self._looking = False
            if ok is None:
                return  # the next request may look
            self._age += 1
            self._until = None if ok else now + self.pause
            self.opened += not ok
            self.in_a_row = 0
            return
        if ok is not None:
            self.in_a_row = 0 if ok else self.in_a_row + 1
        if self.in_a_row >= self.failures:
            self._age += 1
            self._until, self.in_a_row = now + self.pause, 0
            self.opened += 1
