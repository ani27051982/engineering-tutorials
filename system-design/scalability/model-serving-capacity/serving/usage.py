"""The usage log: what every request really cost. It has its own store and never holds a word of anybody.

Bills, limits and capacity plans come from here. If the store is away, answers go on: the lines wait in the memory of
the gateway, and when there are too many of them the oldest are lost and counted.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import OrderedDict, deque
from dataclasses import asdict, dataclass
from typing import Any

_SUMS = ("requests", "used", "cached", "written")


@dataclass(frozen=True)
class Line:
    """One request."""

    id: str
    at: float  #: when it came
    customer: str
    kind: str
    model: str  #: empty if no server had it, or if nobody can say
    finish: str
    prompt: int  #: tokens of the prompt
    written: int  #: words of the answer
    cached: int  #: prompt tokens that need not be read
    read: int  #: tokens that were read, some of them perhaps twice; if a customer leaves, as far as the router knows
    again: int  #: tokens that were read again after a move or because a memory was full
    taken: int  #: tokens that the limit took at the door
    used: int  #: tokens that it counted in the end: prompt and answer, or 0 if the customer got nothing and has not left
    moves: int
    first: float | None  #: seconds until the first word
    seconds: float  #: until the end


class UsageStore:
    """The last lines, and sums for each customer. Bounded: a real one is a stream and a table."""

    def __init__(self, lines: int = 10_000, customers: int = 10_000) -> None:
        """``lines`` and ``customers`` are the most it keeps."""
        self.up = True
        self.lines: deque[Line] = deque(maxlen=lines)
        self._customers = customers
        self._sums: OrderedDict[str, dict[str, int]] = OrderedDict()

    def write(self, line: Line) -> None:
        """Keep one line. ConnectionError if the store is away."""
        self._reach()
        self.lines.append(line)
        sums = self._sums.setdefault(line.customer, dict.fromkeys(_SUMS, 0))
        self._sums.move_to_end(line.customer)
        sums["requests"] += 1
        for name in _SUMS[1:]:
            sums[name] += getattr(line, name)
        if len(self._sums) > self._customers:
            self._sums.popitem(last=False)

    def _reach(self) -> None:
        if not self.up:
            raise ConnectionError("the usage store is away")

    def sums(self, customer: str) -> dict[str, int]:
        """What one customer has used. ConnectionError if the store is away, because a zero would be a wrong answer."""
        self._reach()
        return dict(self._sums.get(customer, dict.fromkeys(_SUMS, 0)))

    def last(self, n: int) -> list[dict[str, Any]]:
        """The last ``n`` lines, the newest first. ConnectionError if the store is away."""
        self._reach()
        return [asdict(line) for line, _ in zip(reversed(self.lines), range(n))]


class UsageLog:
    """The gateway's side: writes, or keeps for later."""

    def __init__(self, store: UsageStore, most: int = 10_000) -> None:
        """At most ``most`` lines wait."""
        self.store = store
        self.waiting: deque[Line] = deque()
        self.lost = 0
        self._most = most

    def write(self, line: Line) -> None:
        """Never fails and never waits."""
        self.waiting.append(line)
        if len(self.waiting) > self._most:
            self.waiting.popleft()
            self.lost += 1
        self.flush()

    def flush(self) -> None:
        """Send what waits, the oldest first."""
        while self.waiting:
            try:
                self.store.write(self.waiting[0])
            except ConnectionError:
                return
            self.waiting.popleft()
