"""The price and stock service: a line, workers, a cache, and queries to its own database.

Two decisions in here look like details and carry the second loop. What happens to a row that arrives when
nobody waits for it any more, and how many queries may run for the same product.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import Counter, deque
from collections.abc import Callable
from dataclasses import dataclass, field

from metastable.cache import PriceCache
from metastable.database import Database, Row
from metastable.loop import Loop
from metastable.settings import Settings
from metastable.station import NEVER, Job, Rules, Station


@dataclass(slots=True)
class PriceCall:
    """One question of the shop. ``left`` is the time that the asker still has; None if it was not told."""

    id: str
    product: str
    left: float | None = None


@dataclass(slots=True)
class Answer:
    """``status`` is ``ok``, ``no_such_product``, or the reason why there is no price."""

    status: str
    row: Row | None = None
    old: bool = False


Reply = Callable[[Answer], None]


@dataclass(slots=True, eq=False)
class _Fetch:
    """One query that is on its way, and everybody who waits for it."""

    product: str
    waiting: list[Reply] = field(default_factory=list)
    timers: list[list] = field(default_factory=list)
    warming: bool = False  # nobody waits, and the row is wanted all the same
    began: float = 0.0
    asker: str = ""  # the call that began it, if somebody traces


class PriceService:
    """Answers :class:`PriceCall`. Every call gets exactly one answer, unless the process is killed."""

    def __init__(self, loop: Loop, settings: Settings, database: Database, seed: int = 1) -> None:
        """An empty cache in front of ``database``."""
        self.loop, self.settings, self.database = loop, settings, database
        s = settings
        self.cache = PriceCache(s.ttl, s.serve_old, seed)
        self.station = Station(loop, "price", s.price_workers, Rules(
            cap=s.queue_cap * s.price_workers / s.price_cost, newest_first=s.newest_first,
            drop_expired=s.drop_expired or s.pass_deadline, slow_from=s.slow_from, slowest=s.slowest))
        self._shared: dict[str, _Fetch] = {}
        self._open: dict[_Fetch, None] = {}
        self._wanted: deque[str] = deque()  # products to load for warming
        self._lanes = self._warming = 0
        self.count: Counter[str] = Counter()

    def _deadline(self, left: float | None) -> float:
        """Until when the work of this call is any use, as far as this service knows."""
        if self.settings.pass_deadline and left is not None:
            return self.loop.now + left
        # Without being told, it can still guess that nobody waits longer than an attempt lasts.
        return self.loop.now + self.settings.attempt_timeout if self.settings.drop_expired else NEVER

    def handle(self, call: PriceCall, reply: Reply) -> None:
        """Take one call; ``reply`` is called once, now or later."""
        self.count["calls"] += 1
        deadline = self._deadline(call.left)
        job = Job(self.settings.price_cost, lambda job: self._look(call, job, deadline, reply),
                  lambda job: reply(Answer("dropped")), deadline)
        if not self.station.submit(job):
            reply(Answer("busy"))

    # -- cache and database ------------------------------------------------------------------------------------
    def _look(self, call: PriceCall, job: Job, deadline: float, reply: Reply) -> None:
        product = call.product
        if self.loop.trace is not None:
            self.loop.trace(call.id, "price", job.began - job.came)
        entry = self.cache.fresh(product, self.loop.now)
        if entry is not None:
            self.count["hits"] += 1
            reply(_answer(entry.row))
            return
        self.count["misses"] += 1
        fetch = self._shared.get(product)
        if fetch is None:
            fetch = self._start(product, deadline)
            if fetch is not None and self.loop.trace is not None:
                fetch.asker = call.id
            if fetch is None:
                self._no_row(product, reply)
                return
        fetch.waiting.append(reply)
        if self.settings.serve_old:
            fetch.timers.append(self.loop.after(self.settings.old_after, self._try_old, fetch, reply))
        fetch.timers.append(self.loop.after(self.settings.fetch_timeout, self._give_up, fetch, reply))

    def _start(self, product: str, deadline: float, warming: bool = False) -> _Fetch | None:
        fetch = _Fetch(product, warming=warming, began=self.loop.now)
        if self.settings.late_fill:
            deadline = NEVER  # a row is worth having however late it comes
        elif deadline != NEVER:
            # This service itself waits only so long. A shared query belongs to everybody who joins later, so the
            # time of the first one must not end it.
            own = self.loop.now + self.settings.query_patience
            deadline = own if self.settings.one_fetch else min(deadline, own)
        if not self.database.query(product, lambda row: self._row(fetch, row), lambda: self._lost(fetch), deadline):
            return None
        self.count["queries"] += 1
        self._open[fetch] = None
        if self.settings.one_fetch:
            self._shared[product] = fetch
        return fetch

    def _row(self, fetch: _Fetch, row: Row | None) -> None:
        if fetch not in self._open:
            return  # the process that asked has died; the one that runs now has never heard of this query
        self._close(fetch)
        if self.loop.trace is not None:
            # How long it waited for its turn: all the time except the query itself.
            self.loop.trace(fetch.asker, "row", self.loop.now - fetch.began - self.settings.query_cost)
        if not fetch.waiting and not fetch.warming:
            self.count["late_rows"] += 1
        if fetch.waiting or fetch.warming or self.settings.late_fill:
            self.cache.fill(fetch.product, row, self.loop.now)
        for reply in fetch.waiting:
            reply(_answer(row))
        if fetch.warming:
            self._warm_more()

    def _lost(self, fetch: _Fetch) -> None:
        if fetch not in self._open:
            return
        self._close(fetch)
        for reply in fetch.waiting:
            self._no_row(fetch.product, reply)

    def _close(self, fetch: _Fetch) -> None:
        for timer in fetch.timers:
            self.loop.cancel(timer)
        del self._open[fetch]
        self._warming -= fetch.warming
        if self._shared.get(fetch.product) is fetch:
            del self._shared[fetch.product]

    def _give_up(self, fetch: _Fetch, reply: Reply) -> None:
        """This caller has waited long enough. The query goes on: the database does not know that they left."""
        if reply not in fetch.waiting:
            return
        fetch.waiting.remove(reply)
        if not fetch.waiting and not self.settings.late_fill and self._shared.get(fetch.product) is fetch:
            # Nobody is left, and the row will be thrown away, so the next caller must ask again.
            del self._shared[fetch.product]
        self._no_row(fetch.product, reply)

    def _try_old(self, fetch: _Fetch, reply: Reply) -> None:
        entry = self.cache.old(fetch.product, self.loop.now)
        if entry is not None and reply in fetch.waiting:
            fetch.waiting.remove(reply)
            self.count["old"] += 1
            reply(_answer(entry.row, old=True))

    def _no_row(self, product: str, reply: Reply) -> None:
        entry = self.cache.old(product, self.loop.now) if self.settings.serve_old else None
        if entry is None:
            reply(Answer("database"))
        else:
            self.count["old"] += 1
            reply(_answer(entry.row, old=True))

    # -- writes, and what the guard and the faults can do ---------------------------------------------------------
    def set_price(self, product: str, price_cents: int) -> Row:
        """Write a price and make sure that nobody who asks from now on gets the one before it."""
        row = self.database.write(product, price_cents)
        self.cache.forget(product, row.version)
        # A query that began before the write brings the old price. Those who wait already may have it.
        # Whoever comes after the write must not join them.
        self._shared.pop(product, None)
        return row

    def warm(self, popular: int, lanes: int) -> int:
        """Load the ``popular`` most asked products that are missing, ``lanes`` at a time.

        Returns how many of them no query has been sent for yet. Those that are on their way are not counted, and
        not asked for a second time: whoever calls this once a second would pay twice for them.

        Never all at once: fifteen queries in one moment make every customer behind them wait too long, and then
        the warming itself is the next shock.
        """
        now, coming = self.loop.now, self._coming()
        self._wanted = deque(p for p in self.cache.most_asked(popular) if p not in coming and not self.cache.has(p, now))
        self._lanes = lanes
        self._warm_more()
        return len(self._wanted)

    def _coming(self) -> set[str]:
        """Products whose row is on its way and will be kept. A query that everybody has left is not one of them."""
        return {f.product for f in self._open if f.waiting or f.warming or self.settings.late_fill}

    def _warm_more(self) -> None:
        coming = self._coming()
        while self._wanted and self._warming < self._lanes:
            product = self._wanted.popleft()
            if product in coming or self.cache.has(product, self.loop.now):
                continue  # a customer has asked for it in the meantime
            if self._start(product, NEVER, warming=True) is None:
                self._wanted.appendleft(product)
                return  # the line of the database is full; the next round asks again
            self._warming += 1

    def restart(self) -> None:
        """The process dies and starts again with an empty line and an empty cache. Whoever waits is told."""
        self.station.kill()
        self._wanted.clear()
        self.cache.flush()  # first: a process that dies answers nobody with an old price
        for fetch in list(self._open):
            self._lost(fetch)


def _answer(row: Row | None, old: bool = False) -> Answer:
    return Answer("no_such_product") if row is None else Answer("ok", row, old)
