"""The shop service: a line, workers, and a client that asks the price service again when it gets no answer.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
from collections import Counter
from collections.abc import Callable
from dataclasses import dataclass
from typing import Protocol

from metastable.breaker import CircuitBreaker, RetryBudget
from metastable.loop import Loop
from metastable.price_service import Answer, PriceCall, Reply
from metastable.settings import Settings
from metastable.station import NEVER, Job, Rules, Station

#: Discount in percent by group. It belongs to the customer and must never get into the shared price cache.
DISCOUNT = {"standard": 0, "member": 10}


@dataclass(slots=True)
class PageCall:
    """One page for one customer. ``left`` is the time until the gateway gives up."""

    id: str
    customer: str
    group: str
    kind: str  # "browse" or "checkout"
    product: str
    left: float


@dataclass(slots=True)
class Page:
    """What comes back. ``status`` is ``ok``, ``no_such_product``, or why there is no page."""

    status: str
    customer: str = ""
    product: str = ""
    price_cents: int = 0
    stock: int = 0
    old: bool = False
    attempts: int = 0
    id: str = ""  #: the request id; the gateway writes it


class PriceClient(Protocol):
    """How the shop reaches the price service: directly in a simulation, over HTTP in the running system."""

    def send(self, call: PriceCall, reply: Reply) -> Callable[[], None] | None:
        """Send one call. The result, if there is one, hangs up."""


class ShopService:
    """Answers :class:`PageCall`. Exactly one answer for each, at the latest when the page's time is over."""

    def __init__(self, loop: Loop, settings: Settings, prices: PriceClient, seed: int = 2) -> None:
        """``prices`` is the only way to a price."""
        self.loop, self.settings, self.prices = loop, settings, prices
        s = settings
        self.station = Station(loop, "shop", s.shop_workers, Rules(
            cap=s.queue_cap * s.shop_workers / s.shop_cost, newest_first=s.newest_first,
            drop_expired=s.drop_expired or s.pass_deadline))
        self.budget = self._new_budget()
        self.breaker = self._new_breaker()
        self.retries_on = True  #: a lever of the guard
        self.count: Counter[str] = Counter()
        self._random = random.Random(seed)
        self._open: dict[_Work, None] = {}

    def _new_budget(self) -> RetryBudget:
        return RetryBudget(self.settings.retry_budget, self.settings.retry_budget_most)

    def _new_breaker(self) -> CircuitBreaker | None:
        s = self.settings
        return CircuitBreaker(s.breaker_window, s.breaker_share, s.breaker_pause) if s.breaker else None

    def handle(self, call: PageCall, reply: Callable[[Page], None]) -> None:
        """Take one page; ``reply`` is called once, now or later."""
        self.count["pages"] += 1
        work = _Work(self, call, reply)
        self._open[work] = None
        job = Job(self.settings.shop_cost, work.begin, lambda job: work.finish("dropped"),
                  work.deadline if self.settings.drop_expired or self.settings.pass_deadline else NEVER)
        if not self.station.submit(job):
            work.finish("busy")

    def pause(self, attempt: int) -> float:
        """How long to wait before attempt number ``attempt`` (2 is the first retry): full jitter."""
        s = self.settings
        return self._random.random() * min(s.backoff_cap, s.backoff * 2 ** (attempt - 2)) if s.backoff else 0.0

    def restart(self) -> None:
        """The process dies and starts again. Its budget, its breaker and its lines are new."""
        self.station.kill()
        for work in list(self._open):
            work.finish("down")
        self.budget = self._new_budget()
        self.breaker = self._new_breaker()


class _Work:
    """One page on its way through the shop: at most one attempt is awaited at any time."""

    __slots__ = ("attempt", "call", "deadline", "_awaited", "_hang_up", "_reply", "_shop", "_ticket", "_timer")

    def __init__(self, shop: ShopService, call: PageCall, reply: Callable[[Page], None]) -> None:
        self._shop, self.call, self._reply = shop, call, reply
        self.deadline = shop.loop.now + call.left
        self.attempt = 0
        self._awaited = 0  # the number of the attempt whose answer still counts; 0 during a pause
        self._timer: list | None = None
        self._ticket = 0
        self._hang_up: Callable[[], None] | None = None

    def begin(self, job: Job) -> None:
        """A worker has done the shop's own part."""
        self._ask()

    def _ask(self) -> None:
        shop, now = self._shop, self._shop.loop.now
        self._timer = None
        left = self.deadline - now
        if left <= 0:
            self.finish("too_late")
            return
        if shop.breaker is not None:
            ticket = shop.breaker.allow(now)
            if ticket is None:
                self.finish("breaker_open")
                return
            self._ticket = ticket
        self.attempt += 1
        if self.attempt == 1:
            shop.budget.first()  # only what is really sent pays in: a page that the breaker refuses must not
        else:
            shop.count["retries"] += 1
        number = self._awaited = self.attempt
        timeout = min(shop.settings.attempt_timeout, left)
        self._timer = shop.loop.after(timeout, self._timed_out)
        shop.count["attempts"] += 1
        if shop.loop.trace is not None:
            shop.loop.trace(f"{self.call.id}.{number}", "sent", timeout)
        call = PriceCall(f"{self.call.id}.{number}", self.call.product, timeout if shop.settings.pass_deadline else None)
        hang_up = shop.prices.send(call, lambda answer: self._answer(number, answer))
        if self._awaited == number:  # it may have been answered at once
            self._hang_up = hang_up

    def _answer(self, number: int, answer: Answer) -> None:
        shop = self._shop
        if number != self._awaited:
            shop.count["late_answers"] += 1  # the price service has worked for nobody
            return
        shop.loop.cancel(self._timer)
        self._timer = self._hang_up = None
        self._awaited = 0
        good = answer.status in ("ok", "no_such_product")
        self._tell_breaker(good)
        if good:
            self.finish(answer.status, answer)
        else:
            shop.count["errors"] += 1
            self._again(answer.status)

    def _timed_out(self) -> None:
        self._timer = None
        self._awaited = 0
        self._shop.count["timeouts"] += 1
        if self._hang_up is not None:
            self._hang_up()
            self._hang_up = None
        self._tell_breaker(False)
        self._again("too_late")

    def _tell_breaker(self, good: bool) -> None:
        if self._shop.breaker is not None:
            self._shop.breaker.result(self._ticket, good, self._shop.loop.now)

    def _again(self, why: str) -> None:
        shop = self._shop
        if self.attempt < shop.settings.attempts and shop.retries_on:
            pause = shop.pause(self.attempt + 1)
            # Ask the budget last: a retry that cannot happen anyway must not cost one.
            if shop.loop.now + pause < self.deadline and shop.budget.take():
                self._timer = shop.loop.after(pause, self._ask)
                return
        self.finish(why)

    def finish(self, status: str, answer: Answer | None = None) -> None:
        """Answer the gateway. From here on nothing that comes back changes anything."""
        shop = self._shop
        if shop._open.pop(self, self) is self:
            return
        self._awaited = 0
        if self._timer is not None:
            shop.loop.cancel(self._timer)
            self._timer = None
        if self._hang_up is not None:
            self._hang_up()
            self._hang_up = None
        shop.count[status] += 1
        page = Page(status, self.call.customer, self.call.product, attempts=self.attempt)
        if answer is not None and answer.row is not None:
            row = answer.row
            page.price_cents = row.price_cents * (100 - DISCOUNT[self.call.group]) // 100
            page.stock, page.old = row.stock, answer.old
        self._reply(page)
