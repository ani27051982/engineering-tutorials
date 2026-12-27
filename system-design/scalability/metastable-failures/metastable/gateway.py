"""The front door: who is it, how much may they ask, is there room, and how long will we try.

Login and signatures are in :mod:`metastable.keys` and are checked at the HTTP door. This module decides
about a customer who is already known. It holds the lever that ends most outages in this lesson: how many
pages a second may come in, checkouts first.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from collections import Counter
from collections.abc import Callable
from typing import Protocol

from metastable.loop import Loop
from metastable.settings import Settings
from metastable.shop_service import Page, PageCall


class ShopClient(Protocol):
    """How the gateway reaches the shop."""

    def send(self, call: PageCall, reply: Callable[[Page], None]) -> Callable[[], None] | None:
        """Send one call. The result, if there is one, hangs up."""


class TokenBucket:
    """``rate`` tokens a second, at most ``burst`` saved."""

    __slots__ = ("burst", "rate", "_at", "_tokens")

    def __init__(self, rate: float, burst: float, now: float) -> None:
        """Starts full."""
        self.rate, self.burst = rate, burst
        self._tokens, self._at = burst, now

    def take(self, now: float, keep: float = 0.0) -> bool:
        """Take one token, if more than ``keep`` would be left for others."""
        self._tokens = min(self.burst, self._tokens + (now - self._at) * self.rate)
        self._at = now
        if self._tokens < 1 + keep - 1e-9:
            return False
        self._tokens -= 1
        return True

    def charge(self, tokens: float) -> None:
        """Take tokens afterwards, for something that turned out to be expensive. May go below zero."""
        self._tokens -= tokens

    def wait(self) -> float:
        """Seconds until the next token."""
        return max(0.0, 1 - self._tokens) / self.rate

    def full(self, now: float) -> bool:
        """Whether it is as good as a new one."""
        return self._tokens + (now - self._at) * self.rate >= self.burst


class Gateway:
    """Every page request ends here in exactly one result."""

    #: What each result means over HTTP.
    STATUS = {"ok": 200, "no_such_product": 404, "rate_limit": 429, "limited": 503, "full": 503, "busy": 503,
              "breaker_open": 503, "down": 503, "database": 503, "dropped": 503, "too_late": 504}

    def __init__(self, loop: Loop, settings: Settings, shop: ShopClient) -> None:
        """No limit from the guard, and nobody inside."""
        self.loop, self.settings, self.shop = loop, settings, shop
        self.count: Counter[str] = Counter()
        self.inside = 0
        self.limit: float | None = None  #: pages a second; the lever of the guard
        self._door: TokenBucket | None = None
        self._customers: dict[str, TokenBucket] = {}
        self._tidy_at = 1_000  # when so many customers have a bucket, the full ones go
        self._failed: dict[tuple[str, str], float] = {}  # who has just gone away without a page, and when
        self._number = 0

    def set_limit(self, pages_per_second: float | None) -> None:
        """Let in at most this many pages a second; None lifts the limit. The same limit again changes nothing."""
        if pages_per_second == self.limit:
            return  # a new bucket would be a full one: a guard that repeats its order would let more people in
        self.limit = pages_per_second
        self._door = None if pages_per_second is None else TokenBucket(
            pages_per_second, max(2.0, pages_per_second / 4), self.loop.now)

    def _bucket(self, customer: str) -> TokenBucket:
        now, s = self.loop.now, self.settings
        bucket = self._customers.get(customer)
        if bucket is None:
            if len(self._customers) >= self._tidy_at:
                # A full bucket is the same as none. Without this, everybody who ever came would stay in the memory.
                self._customers = {name: b for name, b in self._customers.items() if not b.full(now)}
                self._tidy_at = max(1_000, 2 * len(self._customers))
            bucket = self._customers[customer] = TokenBucket(s.rate_per_customer, s.burst_per_customer, now)
        return bucket

    def _refusal(self, customer: str, kind: str) -> str | None:
        now, s = self.loop.now, self.settings
        if not self._bucket(customer).take(now):
            return "rate_limit"
        # Whoever only looks around leaves the last part of each limit to those who are buying.
        keep = 0.0 if kind == "checkout" else s.checkout_share
        if self.inside >= s.in_flight * (1 - keep):
            return "full"
        if self._door is not None and not self._door.take(now, keep * self._door.burst):
            return "limited"
        return None

    def _is_again(self, customer: str, product: str) -> bool:
        """The same page for the same customer, seconds after it failed: somebody has pressed reload."""
        return self.loop.now - self._failed.pop((customer, product), float("-inf")) < 5

    def _note(self, page: Page) -> None:
        self.count[page.status] += 1
        if page.status == "no_such_product":
            # Each made-up number is one sure query. Whoever sends many of them soon has to wait.
            self._bucket(page.customer).charge(self.settings.missing_costs)
        if page.status not in ("ok", "no_such_product"):
            self._failed[page.customer, page.product] = self.loop.now
            if len(self._failed) > 10_000:
                del self._failed[next(iter(self._failed))]  # the oldest one

    def open(self, customer: str, group: str, kind: str, product: str, reply: Callable[[Page], None]) -> None:
        """One page for a customer who has logged in. ``reply`` is called once, now or later."""
        self._number += 1
        number = f"r-{self._number:06d}"
        self.count["offered"] += 1
        again, refusal = self._is_again(customer, product), self._refusal(customer, kind)
        self.count["again"] += again and refusal != "rate_limit"  # see levers.gateway_stats
        if refusal is not None:
            page = Page(refusal, customer, product, id=number)
            self._note(page)
            reply(page)
            return
        self.inside += 1
        _Visit(self, PageCall(number, customer, group, kind, product, self.settings.page_deadline), reply)

    def retry_after(self, customer: str, status: str) -> int:
        """Whole seconds after which it is worth asking again."""
        if status != "rate_limit":
            return 2
        # Rounded up. Whoever comes back a moment too early is refused again.
        return max(1, math.ceil(self._bucket(customer).wait() - 1e-9))


class _Visit:
    """One page that was let in. It leaves when the shop answers or when its time is over, whichever is first."""

    __slots__ = ("_call", "_gateway", "_hang_up", "_reply", "_timer")

    def __init__(self, gateway: Gateway, call: PageCall, reply: Callable[[Page], None]) -> None:
        self._gateway, self._call, self._reply = gateway, call, reply
        self._timer = gateway.loop.after(call.left, self._time_is_over)
        self._hang_up = gateway.shop.send(call, self._end)

    def _time_is_over(self) -> None:
        if self._hang_up is not None:
            self._hang_up()
        self._end(Page("too_late", self._call.customer, self._call.product))

    def _end(self, page: Page) -> None:
        if self._timer is None:
            return  # too late, somebody has already been told
        self._gateway.loop.cancel(self._timer)
        self._timer = None
        page.id = self._call.id
        self._gateway.inside -= 1
        self._gateway._note(page)
        self._reply(page)
