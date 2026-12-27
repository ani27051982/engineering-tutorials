"""One experiment: a quiet shop, one shock, and what happens after the shock is over.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import gc
import multiprocessing
import os
from collections.abc import Callable, Iterable
from concurrent.futures import ProcessPoolExecutor
from dataclasses import dataclass
from typing import Any

from metastable.settings import Settings
from metastable.shop import Shop
from metastable.sim.people import People, Second

#: Seconds of quiet before the shock.
QUIET = 5
#: "Recovered" means: for this many seconds in a row at least 90% of the visits get their page.
WINDOW = 5
#: And it has to stay so for this long, or it does not count.
WATCH = 10
#: Up to this many seconds after the shock, a recovery is "at once".
AT_ONCE = 5


@dataclass(frozen=True)
class Shock:
    """``depth`` is the share of the workers that stop, ``duration`` how long, ``flush`` the share of the cache that is lost."""

    depth: float
    duration: float
    where: str = "price"  # "price", "database" or "both"
    flush: float = 0.0

    @property
    def size(self) -> float:
        """Seconds of capacity that are lost."""
        return self.depth * self.duration


def strike(shop: Shop, shock: Shock) -> None:
    """Begin the shock now. It ends by itself."""
    if shock.flush:
        shop.prices.cache.flush(shock.flush)
    stations = [station for name, station in (("price", shop.prices.station), ("database", shop.database.station))
                if shock.where in (name, "both")]
    for station in stations:
        station.take_workers(shock.depth)
        shop.loop.after(shock.duration, station.take_workers, 0.0)


class Watch:
    """Writes one line a second: how much came, how much was done, how much was any use."""

    def __init__(self, shop: Shop, people: People) -> None:
        """Begins to look at the current second."""
        self.shop, self.people = shop, people
        self.rows: list[dict[str, Any]] = []
        self._last = self._totals()
        shop.loop.after(1.0, self._look)

    def _totals(self) -> dict[str, float]:
        shop = self.shop
        return {"attempts": shop.service.count["attempts"], "done": shop.prices.station.stats.done,
                "queries": shop.prices.count["queries"], "queries_done": shop.database.station.stats.done,
                "hits": shop.prices.count["hits"], "misses": shop.prices.count["misses"]}

    def _look(self) -> None:
        # The same instant may still have visits to come. They belong to the next second, and so do their attempts.
        now, shop = self._totals(), self.shop
        row: dict[str, Any] = {k: now[k] - self._last[k] for k in now}
        second = self.people.seconds.get(len(self.rows), Second())
        lookups = row.pop("hits") + row.pop("misses")
        row.update(second=len(self.rows), visits=second.visits, answers=second.answers, refused=second.refused,
                   hit_pct=round(100 * (lookups - (now["misses"] - self._last["misses"])) / lookups) if lookups else None,
                   price_line=len(shop.prices.station.waiting), database_line=len(shop.database.station.waiting))
        self.rows.append(row)
        self._last = now
        shop.loop.after(1.0, self._look)


@dataclass
class Result:
    """How an experiment ended."""

    verdict: str  #: "at once", "slowly" or "stuck"
    seconds: float | None  #: from the end of the shock to the recovery; None if there was none
    rows: list[dict[str, Any]]
    shop: Shop
    people: People

    def failed(self) -> int:
        """Visits that never got their page."""
        return sum(s.failed for s in self.people.seconds.values())


def _well(shop: Shop, rows: list[dict[str, Any]]) -> bool:
    """Most of the people of the last seconds got a page, and nothing long is waiting behind them.

    With "newest first" old work stays at the bottom of the line and is in nobody's way.
    """
    good = sum(r["answers"] for r in rows) >= 0.9 * sum(r["visits"] for r in rows)
    return good and (shop.settings.newest_first or _line(shop, rows[-1:]) < 1)


def follow(shop: Shop, watch: Watch, end: float, longest: int = 300, patience: int = 20) -> tuple[str, int | None]:
    """Run until the shop is well again, or until it is clear that it never will be.

    It is stuck when hardly anybody gets a page *and* the waiting lines do not get shorter. A long line that gets
    shorter is an outage with an end, and that is a different thing. Close to the danger point a line shrinks
    slowly, so "not shorter" is judged over twice the ``patience``, unless the line is plainly growing.
    An empty line cannot get shorter either. So there has to be a line, of at least a second of work: where a breaker
    refuses everybody, nothing waits, and the shop may still come back.
    """
    begin, well = int(-(-end // 1)), 0
    lines: list[float] = []
    for second in range(begin, begin + longest):
        shop.loop.run_until(second + 1)
        well = well + 1 if second + 1 >= begin + WINDOW and _well(shop, watch.rows[-WINDOW:]) else 0
        if well > WATCH:
            back = second - WATCH - WINDOW + 1 - begin
            return ("at once" if back <= AT_ONCE else "slowly"), back
        if (second + 1 - begin) % patience == 0:
            last = watch.rows[-patience:]
            lines.append(_line(shop, last[-10:]))
            grows = len(lines) > 1 and lines[-1] > 1.15 * lines[-2]
            stays = len(lines) > 2 and lines[-1] >= 0.95 * lines[-3]
            if (grows or stays) and lines[-1] >= 1 and sum(r["answers"] for r in last) < 0.5 * sum(r["visits"] for r in last):
                return "stuck", None
    return "stuck", None


def _line(shop: Shop, rows: list[dict[str, Any]]) -> float:
    """The mean length of the waiting lines, in seconds of work."""
    s = shop.settings
    return sum(r["price_line"] * s.price_cost / s.price_workers + r["database_line"] * s.query_cost / s.db_limit
               for r in rows) / len(rows)


def at_the_end(shop: Shop, rows: list[dict[str, Any]]) -> dict[str, Any]:
    """How the shop does in the last half minute: the share of the visits that got a page, how many pages the gateway
    sent away for each hundred visits (reloads count, so it can be above 100), and how much waits, in seconds of work."""
    last = rows[-30:]
    visits = sum(r["visits"] for r in last)
    return {"served_at_the_end_pct": round(100 * sum(r["answers"] for r in last) / visits),
            "refused_at_the_end_pct": round(100 * sum(r["refused"] for r in last) / visits),
            "line_at_the_end_s": round(_line(shop, rows[-10:]), 1)}


def start(settings: Settings, load: float, seed: int = 1, **people: Any) -> tuple[Shop, People, Watch]:
    """A shop on a quiet day, its cache as warm as this load keeps it."""
    shop = Shop(settings, seed=seed)
    crowd = People(shop, load, seed=seed + 10, **people)
    crowd.fill_cache()
    return shop, crowd, Watch(shop, crowd)


def experiment(settings: Settings, load: float, shock: Shock, seed: int = 1, longest: int = 300, **people: Any) -> Result:
    """Quiet, shock, and then see."""
    shop, crowd, watch = start(settings, load, seed, **people)
    shop.loop.run_until(QUIET)
    strike(shop, shock)
    verdict, seconds = follow(shop, watch, QUIET + shock.duration, longest)
    return Result(verdict, seconds, watch.rows, shop, crowd)


def hidden_capacity(settings: Settings, shock: Shock, guess: float, reloads: int = 0, seed: int = 1) -> float:
    """The highest load at which the shop comes back by itself, by bisection around ``guess``, to about 1.5%."""
    low, high = 0.6 * guess, 1.3 * guess
    while high - low > 0.025 * guess:
        middle = (low + high) / 2
        stuck = experiment(settings, middle, shock, seed, reloads=reloads).verdict == "stuck"
        low, high = (low, middle) if stuck else (middle, high)
    return round((low + high) / 2, 1)


def _quicker() -> None:
    # A simulation makes millions of small objects and hardly any rubbish. Looking for it costs a fifth of the time.
    gc.set_threshold(200_000, 50, 50)


def _call(function: Callable[..., Any], arguments: tuple) -> Any:
    return function(*arguments)


def spread(calls: Iterable[tuple]) -> list[Any]:
    """Each call is ``(function, argument, ...)``. All of them, on all processors, results in the order of the calls."""
    calls = list(calls)
    processes = min(len(calls), len(os.sched_getaffinity(0)))
    if processes < 2:
        return [function(*arguments) for function, *arguments in calls]
    # "spawn", because a copy of a process that has threads (a test run with servers) may never wake up.
    with ProcessPoolExecutor(processes, multiprocessing.get_context("spawn"), _quicker) as pool:
        return list(pool.map(_call, [c[0] for c in calls], [c[1:] for c in calls]))
