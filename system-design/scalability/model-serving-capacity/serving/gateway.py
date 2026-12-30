"""The front door: how much may this customer ask for, is it possible at all, and how long will we try?

Logins and signatures are checked at the HTTP door (:mod:`serving.doors`). This module decides about a customer who is
known. It takes tokens for the prompt and the largest answer, sends the work to the router, and settles at the end:
the limit gets back what was not used, and the usage log gets one line.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import math
from collections import Counter, deque
from collections.abc import Callable, Sequence
from typing import Any

from serving.limits import Grant, Limiter, Refusal
from serving.loop import Loop
from serving.settings import Settings
from serving.usage import Line, UsageLog
from serving.work import Client, End, Hangup, Listener, Work

#: Upper edges of the histogram of first words, in seconds.
EDGES = (0.1, 0.25, 0.5, 1.0, 2.0, 5.0, 10.0, 30.0)


class Gateway:
    """Every request ends here in exactly one result, and every reserved token is given back."""

    #: What each end means over HTTP, if no word of the answer is out yet.
    STATUS = {"stop": 200, "length": 200, "too_long": 413, "larger_than_limit": 413, "token_limit": 429, "request_limit": 429,
              "running_limit": 429, "busy": 503, "full": 503, "lost": 503, "interrupted": 503, "too_late": 504, "closed": 499}

    def __init__(self, loop: Loop, settings: Settings, router: Client, log: UsageLog, ids: Callable[[], str] | None = None) -> None:
        """Nobody inside. ``ids`` makes the names of the requests; without it they are numbered, for simulations."""
        self.loop, self.settings, self.router, self.log = loop, settings, router, log
        self.limiter = Limiter(settings.limits)
        self.count: Counter[str] = Counter()
        self.tokens: Counter[str] = Counter()  #: prompt, cached and written tokens of all that ended
        self.first = [0] * (len(EDGES) + 1)  #: the histogram; the last place is for everything above
        self.first_sum = 0.0
        self.recent: deque[tuple[float, float]] = deque(maxlen=10_000)  #: when a first word came, and after how long
        self.kept = 0  #: chats that kept both promises
        self.missed = 0  #: chats that did not, or that got no answer
        self.inside = 0
        self._ids = ids or map("r-{:06d}".format, itertools.count(1)).__next__

    def open(self, customer: str, work: Work, listener: Listener) -> Hangup:
        """One request of a customer who has logged in. ``work.id`` is set here."""
        work.id = self._ids()
        self.count["asked"] += 1
        grant: Grant | Refusal
        if work.room > self.settings.model.memory:
            grant = Refusal("too_long", None)
        else:
            grant = self.limiter.admit(customer, work.asked, work.largest, self.loop.now)
        visit = _Visit(self, customer, work, listener, grant)
        return visit.hang_up

    def status(self, finish: str) -> int:
        """What this end means over HTTP. While a new version is rolled out, the router may say one that is not known here."""
        return self.STATUS.get(finish, 503)

    def wait(self, customer: str, work: Work, finish: str) -> int | None:
        """Whole seconds after which it is worth asking again, for the header ``Retry-After``. None: never as it is."""
        if self.status(finish) not in (429, 503):
            return None
        refusal = self.limiter.refusal(customer, work.asked, work.largest, self.loop.now)
        if refusal is None:
            return 2
        # Rounded up. Whoever comes back a moment too early is refused again.
        return None if refusal.wait is None else max(1, math.ceil(refusal.wait - 1e-9))

    def usage(self, customer: str) -> dict[str, int]:
        """What this customer has used, from the log's store. ConnectionError if that is away."""
        return self.log.store.sums(customer)

    def first_words(self, since: float) -> list[float]:
        """How long the first words took that came after ``since``, in order of length."""
        # From the newest backwards: a few of many thousand are wanted.
        return sorted(took for _, took in itertools.takewhile(lambda one: one[0] >= since, reversed(self.recent)))


class _Visit:
    """One request inside. It leaves with the end of the answer, at the deadline, or when the customer hangs up."""

    def __init__(self, gateway: Gateway, customer: str, work: Work, listener: Listener, grant: Grant | Refusal) -> None:
        self.gateway, self.customer, self.work, self.listener, self.grant = gateway, customer, work, listener, grant
        self.came = gateway.loop.now
        self.first: float | None = None
        self.last = self.came
        self.written = 0
        self.over = False
        self._timer: list[Any] | None = None
        self._router: Hangup | None = None
        gateway.inside += 1
        if isinstance(grant, Refusal):
            self.ended(End(grant.reason))
            return
        if work.kind == "chat":
            self._timer = gateway.loop.after(gateway.settings.deadline, self._too_late)
        try:
            self._router = gateway.router.send(work, self)
        except Exception:  # then nobody else will end it
            self._end(End("lost"), tell=False)
            raise

    # -- the listener of the router --------------------------------------------------------------------------
    def words(self, number: int, words: Sequence[str]) -> None:
        if self.over:
            return
        now = self.gateway.loop.now
        if self.first is None:
            self.first = now
            if self.work.kind == "chat":
                self._note(now - self.came)
        self.last, self.written = now, number
        self.listener.words(number, words)

    def ended(self, end: End) -> None:
        self._end(end, tell=True)

    # -- other ways to end ---------------------------------------------------------------------------------------
    def hang_up(self) -> None:
        """The customer has closed the connection. They pay for the prompt and for what was written until then, also if no
        word has come yet: a server may have been reading for them, and otherwise leaving would be free."""
        self._stop("closed", tell=False)

    def _too_late(self) -> None:
        self._stop("too_late", tell=True)

    def _stop(self, finish: str, tell: bool) -> None:
        if self.over:
            return
        known: End | None = None
        try:
            if self._router is not None:
                known = self._router()
        finally:
            end = known or End("")
            end.finish = finish
            self._end(end, tell)

    def _end(self, end: End, tell: bool) -> None:
        if self.over:
            return
        self.over = True
        end.written = max(end.written, self.written)  # if the router is gone, nobody else knows how much was said
        gateway, work, now = self.gateway, self.work, self.gateway.loop.now
        gateway.loop.cancel(self._timer)
        gateway.inside -= 1
        gateway.count[end.finish] += 1
        taken = used = 0
        if isinstance(self.grant, Grant):
            taken = self.grant.taken
            # Whoever got no word from us pays nothing: no server had time, or it died before that. Everybody else, and
            # whoever has left, has used the prompt and what was written.
            nothing = not end.written and not end.answered and end.finish != "closed"
            prompt = 0 if nothing else work.asked
            used = prompt + end.written
            gateway.limiter.settle(self.grant, used, now)
            for name, n in (("prompt", prompt), ("cached", end.cached), ("written", end.written)):
                gateway.tokens[name] += n
            if end.written and self.last < now and not work.prompt.speaks:
                self.last = now
            self._judge(end)
        # Written before the customer hears the end: whoever has the answer finds the line in the log.
        gateway.log.write(Line(work.id, round(self.came, 3), self.customer, work.kind, end.model, end.finish, work.asked,
                               end.written, end.cached, end.read, end.again, taken, used, end.moves,
                               None if self.first is None else round(self.first - self.came, 3), round(now - self.came, 3)))
        if tell:
            self.listener.ended(end)

    def _note(self, took: float) -> None:
        gateway = self.gateway
        gateway.recent.append((gateway.loop.now, took))
        gateway.first_sum += took
        gateway.first[next((n for n, edge in enumerate(EDGES) if took <= edge), len(EDGES))] += 1

    def _judge(self, end: End) -> None:
        if self.work.kind != "chat" or end.finish == "closed":
            return  # a customer who leaves has broken no promise of ours
        promise = self.gateway.settings.promise
        good = (end.answered and self.first is not None and self.first - self.came <= promise.first
                and self.last - self.first <= promise.word * max(0, end.written - 1) + 1e-9)
        self.gateway.kept += good
        self.gateway.missed += not good
