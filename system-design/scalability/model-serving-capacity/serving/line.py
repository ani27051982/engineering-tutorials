"""The line in front of the servers: whose turn is it?

First come, first served is fair to requests and not to customers: whoever sends a thousand has a thousand places. So
the line keeps an account for every customer who waits or runs: how many tokens the servers have worked for them. The
next one is of the customer with the lowest account. Whoever was away begins at the lowest account of those who are
here, because time away is not a savings book. And it is no way to lose a debt either: whoever leaves with a higher
account finds it again, or people who ask one question after another would always go before those who ask two at once.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import OrderedDict, deque
from collections.abc import Callable
from dataclasses import dataclass
from typing import Generic, Protocol, TypeVar

#: An answer token keeps a server busy for longer than a prompt token: alone in a batch of 25 it is 1.8 ms to 0.2 ms.
WORD_WEIGHT = 9
#: So many accounts of customers who have left are kept at most. Those who left first are forgotten first.
AWAY = 10_000


class Waiting(Protocol):
    """What can wait in the line."""

    customer: str
    kind: str


T = TypeVar("T", bound=Waiting)


@dataclass
class _Account:
    spent: float
    here: int = 0  # requests that wait or run


class FairLine(Generic[T]):
    """Chats first, but every ``job_turn``-th place goes to a job if one waits."""

    def __init__(self, fair: bool, chat_first: bool, job_turn: int) -> None:
        """Nobody waits."""
        self.fair, self.chat_first, self.job_turn = fair, chat_first, job_turn
        self._lines: dict[str, OrderedDict[str, deque[T]]] = {"chat": OrderedDict(), "job": OrderedDict()}
        self._accounts: dict[str, _Account] = {}  # of those who are here
        self._away: OrderedDict[str, float] = OrderedDict()  # what the servers have worked for those who are not
        self._tidy_at = 1_000
        self._chats_in_a_row = 0
        self.waiting = {"chat": 0, "job": 0}

    def __len__(self) -> int:
        return self.waiting["chat"] + self.waiting["job"]

    # -- accounts ------------------------------------------------------------------------------------------
    def come(self, customer: str) -> None:
        """A request of this customer has come in, and stays until :meth:`go`."""
        account = self._accounts.get(customer)
        if account is None:
            account = self._accounts[customer] = _Account(max(self._away.pop(customer, 0.0), self._lowest()))
        account.here += 1

    def go(self, customer: str) -> None:
        """It has ended. After the last one the account is kept for as long as it says anything: it is forgotten when
        somebody who is here has as much, and all are when nobody is here."""
        account = self._accounts[customer]
        account.here -= 1
        if account.here:
            return
        del self._accounts[customer]
        if not self._accounts:
            self._away.clear()
            return
        if account.spent > self._lowest():
            self._away[customer] = account.spent
        if len(self._away) >= self._tidy_at:
            lowest = self._lowest()
            self._away = OrderedDict((name, spent) for name, spent in self._away.items() if spent > lowest)
            while len(self._away) > AWAY // 2:
                self._away.popitem(last=False)
            self._tidy_at = max(1_000, 2 * len(self._away))

    def _lowest(self) -> float:
        return min((a.spent for a in self._accounts.values()), default=0.0)

    def charge(self, customer: str, tokens: float) -> None:
        """The servers have worked for this customer."""
        if customer in self._accounts:
            self._accounts[customer].spent += tokens

    # -- the line --------------------------------------------------------------------------------------------
    def _place(self, item: T) -> tuple[OrderedDict[str, deque[T]], str]:
        return self._lines[item.kind if self.chat_first else "chat"], item.customer if self.fair else ""

    def put(self, item: T) -> None:
        """Join the line."""
        lines, name = self._place(item)
        lines.setdefault(name, deque()).append(item)
        self.waiting[item.kind] += 1

    def take(self, can: Callable[[T], bool] = lambda item: True) -> T | None:
        """The next one for whom there is a place, and out of the line. ``can`` says whether there is one."""
        turn = self._chats_in_a_row >= self.job_turn - 1
        for kind in ("job", "chat") if turn else ("chat", "job"):
            item = self._first(self._lines[kind], can)
            if item is not None:
                self.remove(item)
                self._chats_in_a_row = self._chats_in_a_row + 1 if kind == "chat" and self._lines["job"] else 0
                return item
        return None

    def _first(self, lines: OrderedDict[str, deque[T]], can: Callable[[T], bool]) -> T | None:
        if not lines or not self.fair:
            return next((line[0] for line in lines.values() if can(line[0])), None)
        # min() takes the first of equals: that is the one whose line has been here for the longest time.
        item = lines[min(lines, key=lambda c: self._accounts[c].spent)][0]
        if can(item):
            return item
        others = sorted(lines, key=lambda c: self._accounts[c].spent)[1:]
        return next((lines[c][0] for c in others if can(lines[c][0])), None)

    def remove(self, item: T) -> None:
        """Somebody in the line gives up, or it is their turn."""
        lines, name = self._place(item)
        lines[name].remove(item)
        if not lines[name]:
            del lines[name]
        self.waiting[item.kind] -= 1
