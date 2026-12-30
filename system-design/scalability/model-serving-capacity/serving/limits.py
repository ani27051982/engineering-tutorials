"""How much one customer may ask for, counted in requests, in tokens, or in what is running now.

A request a minute says little: one may cost a hundred times as much as another. A token is a better unit, but the
number of tokens is known only at the end, when they have been spent. So the gateway takes the prompt and the largest
answer at the door, and gives back what was not used.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from dataclasses import dataclass

from serving.settings import MINUTE, Limits


class Bucket:
    """Fills with ``per_minute`` a minute and holds as much as one minute brings."""

    __slots__ = ("per_minute", "_at", "_level")

    def __init__(self, per_minute: float, now: float) -> None:
        """Full."""
        self.per_minute = per_minute
        self._level, self._at = float(per_minute), now

    def level(self, now: float) -> float:
        """What is in it. Below zero if somebody has used more than was taken at the door."""
        self._level = min(self.per_minute, self._level + (now - self._at) * self.per_minute / MINUTE)
        self._at = now
        return self._level

    def take(self, amount: float, now: float) -> None:
        """Take it, also below zero. The caller has looked before; a negative amount gives back."""
        self._level = min(self.per_minute, self.level(now) - amount)

    def wait(self, amount: float, now: float) -> float:
        """Seconds until so much is in it, if nobody takes or gives back anything. Infinite for a bucket that never fills."""
        missing = max(0.0, amount - self.level(now))
        return missing * MINUTE / self.per_minute if self.per_minute else math.inf if missing else 0.0


@dataclass
class Grant:
    """One request that was let in. It ends with :meth:`Limiter.settle`, whatever happens to the request."""

    customer: str
    taken: int  #: tokens taken at the door; 0 without a limit in tokens
    open: bool = True


@dataclass(frozen=True)
class Refusal:
    """Why not, and after how many seconds it is worth asking again. None: never, the request is too large."""

    reason: str
    wait: float | None


def _finite(wait: float) -> float | None:
    return None if math.isinf(wait) else wait


class _Account:
    def __init__(self, limits: Limits, now: float) -> None:
        self.limits = limits
        self.requests = Bucket(limits.requests, now) if limits.requests is not None else None
        self.tokens = Bucket(limits.tokens, now) if limits.tokens is not None else None
        self.running = 0

    def idle(self, now: float) -> bool:
        """As good as a new one."""
        buckets = [b for b in (self.requests, self.tokens) if b is not None]
        return not self.running and all(b.level(now) >= b.per_minute for b in buckets)


class Limiter:
    """The limits of all customers."""

    def __init__(self, limits: Limits) -> None:
        """``limits`` hold for everybody who has none of their own, see :meth:`set`."""
        self.limits = limits
        self.own: dict[str, Limits] = {}
        self._accounts: dict[str, _Account] = {}
        self._tidy_at = 1_000

    def set(self, customer: str, limits: Limits, now: float) -> None:
        """Other limits for one customer, from now on. What is running goes on and is counted, and nobody gets a full
        bucket by a change."""
        self.own[customer] = limits
        old = self._accounts.pop(customer, None)
        if old is not None:
            new = self._accounts[customer] = _Account(limits, now)
            new.running = old.running
            for bucket, before in ((new.tokens, old.tokens), (new.requests, old.requests)):
                if bucket is not None and before is not None:
                    bucket.take(bucket.per_minute - min(bucket.per_minute, before.level(now)), now)

    def _account(self, customer: str, now: float) -> _Account:
        account = self._accounts.get(customer)
        if account is None:
            if len(self._accounts) >= self._tidy_at:
                self._accounts = {name: a for name, a in self._accounts.items() if not a.idle(now)}
                self._tidy_at = max(1_000, 2 * len(self._accounts))
            account = self._accounts[customer] = _Account(self.own.get(customer, self.limits), now)
        return account

    @staticmethod
    def _charge(limits: Limits, prompt: int, largest: int) -> int:
        return {"largest": prompt + largest, "guess": prompt + min(limits.guess, largest), "after": 0}[limits.charge]

    def refusal(self, customer: str, prompt: int, largest: int, now: float) -> Refusal | None:
        """Why this request would not be let in now. None if it would be."""
        account = self._account(customer, now)
        limits, charge = account.limits, self._charge(account.limits, prompt, largest)
        if limits.running is not None and account.running >= limits.running:
            return Refusal("running_limit", 1.0 if limits.running else None)
        if account.tokens is not None:
            if charge > account.tokens.per_minute:
                return Refusal("larger_than_limit", None)
            # With "after" nothing is taken, but whoever is below zero has to wait.
            wait = account.tokens.wait(max(charge, 1), now)
            if wait > 1e-9:
                return Refusal("token_limit", _finite(wait))
        if account.requests is not None and (wait := account.requests.wait(1, now)) > 1e-9:
            return Refusal("request_limit", _finite(wait))
        return None

    def admit(self, customer: str, prompt: int, largest: int, now: float) -> Grant | Refusal:
        """Take what this request needs from every limit, or nothing at all."""
        refusal = self.refusal(customer, prompt, largest, now)
        if refusal is not None:
            return refusal
        account = self._account(customer, now)
        charge = self._charge(account.limits, prompt, largest) if account.tokens is not None else 0
        if account.requests is not None:
            account.requests.take(1, now)
        if account.tokens is not None:
            account.tokens.take(charge, now)
        account.running += 1
        return Grant(customer, charge)

    def settle(self, grant: Grant, used: int, now: float) -> None:
        """The request is over and has used so many tokens. What was taken and not used goes back; what was used on top is
        taken now."""
        if not grant.open:
            return
        grant.open = False
        account = self._account(grant.customer, now)
        account.running -= 1
        if account.tokens is not None:
            account.tokens.take(used - grant.taken, now)

    def look(self, customer: str, now: float) -> dict[str, float | None]:
        """What this customer has left, for the answer to them."""
        account = self._account(customer, now)
        return {"tokens_a_minute": account.limits.tokens,
                "tokens_left": None if account.tokens is None else math.floor(account.tokens.level(now) + 1e-6),
                "running": account.running}
