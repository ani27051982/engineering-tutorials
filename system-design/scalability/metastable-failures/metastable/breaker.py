"""Two brakes for the shop's calls: a budget for retries and a circuit breaker.

The lessons `patterns/retry-backoff` and `patterns/circuit-breaker` build both in full depth. These are the
smallest correct ones, because here the question is only which loop they break.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import deque


class RetryBudget:
    """Each first attempt pays in ``ratio`` of a retry, up to ``most``. A retry takes a whole one."""

    def __init__(self, ratio: float | None, most: float) -> None:
        """``ratio`` None means no limit."""
        self.ratio = ratio
        self.most = most
        # Starts empty: a full purse in each of a thousand processes is a storm of its own.
        self.saved = 0.0
        self.firsts = self.retries = 0

    def first(self) -> None:
        """A request has sent its first attempt."""
        self.firsts += 1
        self.saved = min(self.most, self.saved + (self.ratio or 0.0))

    def take(self) -> bool:
        """May somebody retry now?"""
        if self.ratio is not None:
            if self.saved < 1 - 1e-9:  # ten times 0.1 is a little less than 1
                return False
            self.saved -= 1
        self.retries += 1
        return True


class CircuitBreaker:
    """Opens when ``share`` of the last ``window`` calls have failed. After ``pause`` seconds it lets one call look."""

    def __init__(self, window: int, share: float, pause: float) -> None:
        """Closed, with nothing remembered."""
        self.share = share
        self.pause = pause
        self._last: deque[bool] = deque(maxlen=window)
        self._open_until: float | None = None
        self._probe = False
        self._age = 0  # goes up with every change of state, so that old calls can be told from new ones
        self.opened = 0  #: how often; also after a look that failed

    def state(self, now: float) -> str:
        """``closed``, ``open`` or ``half_open``."""
        if self._open_until is None:
            return "closed"
        return "open" if now < self._open_until else "half_open"

    def allow(self, now: float) -> int | None:
        """A ticket for one call, to be handed to :meth:`result`. None if the call may not go out."""
        if self._open_until is not None:
            if now < self._open_until or self._probe:
                return None
            self._probe = True
        return self._age

    def result(self, ticket: int, ok: bool, now: float) -> None:
        """How the call with this ticket has ended."""
        if ticket != self._age:
            return  # it began before the last change of state and says nothing about now
        if self._probe:
            self._probe = False
            self._age += 1
            self._last.clear()
            self._open_until = None if ok else now + self.pause
            self.opened += not ok
            return
        self._last.append(ok)
        if len(self._last) == self._last.maxlen and self._last.count(False) >= self.share * len(self._last):
            self._age += 1
            self._open_until = now + self.pause
            self.opened += 1
