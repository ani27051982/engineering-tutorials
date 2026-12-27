"""Examples 6 and 7: the map of the danger, and which fix breaks which loop.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import random
from typing import Any

from metastable.formulas import pages_per_visit, predict
from metastable.price_service import Answer, PriceCall, PriceService, Reply
from metastable.settings import FIXED, FULL, USUAL, Settings
from metastable.sim.lab import Shock, at_the_end, experiment, spread, start
from metastable.sim.loops import COLD, LATE, RETRIES, hit_at

# ---------------------------------------------------------------------------------------------------------
# 6. The map
# ---------------------------------------------------------------------------------------------------------
LOADS = (90.0, 80.0, 70.0, 60.0, 50.0, 40.0, 30.0, 20.0, 10.0)
#: Depth and duration. The first one takes half of the workers away, the others all of them.
SHOCKS = ((0.5, 2.0), (1.0, 2.0), (1.0, 3.0), (1.0, 5.0), (1.0, 8.0), (1.0, 12.0), (1.0, 20.0), (1.0, 30.0))
MAPS: dict[str, tuple[Settings, str, int]] = {
    "retries": (RETRIES, "price", 0), "cold cache": (COLD, "database", 0),
    "late work": (LATE, "price", 0), "all three": (USUAL, "both", 1)}


def _square(name: str, load: float, depth: float, duration: float) -> dict[str, Any]:
    settings, where, reloads = MAPS[name]
    r = experiment(settings, load, Shock(depth, duration, where), reloads=reloads)
    said = predict(settings, hit_at(settings, load), load, depth, duration, where, pages_per_visit(reloads))
    return {"verdict": r.verdict, "seconds": r.seconds, "predicted": said}


def danger_map() -> dict[str, Any]:
    """Load against the size of the shock, for each loop and for all three, with the prediction beside it."""
    squares = spread((_square, name, load, *shock) for name in MAPS for load in LOADS for shock in SHOCKS)
    maps, n = [], 0
    for name in MAPS:
        rows = []
        for load in LOADS:
            rows.append({"load": load, "squares": squares[n:n + len(SHOCKS)]})
            n += len(SHOCKS)
        every = [sq for row in rows for sq in row["squares"]]
        maps.append({"loop": name, "rows": rows, "squares": len(every),
                     "wrong": sum(sq["verdict"] != sq["predicted"] for sq in every),
                     "wrong_about_stuck": sum((sq["verdict"] == "stuck") != (sq["predicted"] == "stuck") for sq in every)})
    return {"shocks": [{"depth": d, "seconds": s, "size": d * s} for d, s in SHOCKS], "maps": maps}


# ---------------------------------------------------------------------------------------------------------
# 7. Which fix breaks which loop?
# ---------------------------------------------------------------------------------------------------------
FIXES: dict[str, dict[str, Any]] = {
    "nothing": {},
    "retry budget, 10%": {"retry_budget": 0.1},
    "fewer attempts: 2 instead of 3": {"attempts": 2},
    "no retries at all": {"attempts": 1},
    "backoff with jitter": {"backoff": 0.1},
    "circuit breaker, half of 20 calls": {"breaker": True},
    "circuit breaker, all of 50 calls": {"breaker": True, "breaker_share": 1.0, "breaker_window": 50},
    "deadline passed on": {"pass_deadline": True},
    "drop expired work": {"drop_expired": True},
    "the same, 1 s at the database": {"drop_expired": True, "query_patience": 1.0},
    "newest first": {"newest_first": True},
    "short line, half a second": {"queue_cap": 0.5},
    "admission limit, 25 pages inside": {"in_flight": 25},
    "admission limit, 10 pages inside": {"in_flight": 10},
    "one fetch per product": {"one_fetch": True},
    "serving old prices": {"serve_old": 300.0},
    "late answers fill the cache": {"late_fill": True},
    "one fetch and late answers": {"one_fetch": True, "late_fill": True},
    "twice the price servers": {"price_workers": 8},
    "twice of everything": {"price_workers": 8, "db_limit": 10},
}
#: The usual three, and all fixes of this lesson.
BUNDLES = {"the usual fixes": FIXED, "every fix": FULL}

#: Loop, base settings, shock, reloads. The load is 80 pages a second, four fifths of the advertised capacity.
TARGETS: dict[str, tuple[Settings, Shock, int]] = {
    "retries": (RETRIES, Shock(1.0, 5.0), 0),
    "cold cache, all lost": (COLD, Shock(1.0, 5.0, "database", 1.0), 0),
    "cold cache, database stopped": (COLD, Shock(1.0, 10.0, "database"), 0),
    "late work and reloads": (LATE, Shock(1.0, 5.0), 1),
    "all three": (USUAL, Shock(1.0, 5.0, "both", 1.0), 1),
}
FIX_LOAD = 80.0
LONGEST = 180


def settings_for(fix: str, base: Settings) -> Settings:
    """``base`` with one fix or one bundle. A loop is still judged alone, so its cache and its attempts stay as they are."""
    if fix in BUNDLES:
        bundle = BUNDLES[fix]
        return bundle.but(ttl=base.ttl, attempts=min(bundle.attempts, base.attempts))
    changes = dict(FIXES[fix])
    return base.but(**{**changes, "attempts": min(changes.get("attempts", base.attempts), base.attempts)})


def _repair(fix: str, target: str) -> dict[str, Any]:
    base, shock, reloads = TARGETS[target]
    r = experiment(settings_for(fix, base), FIX_LOAD, shock, longest=LONGEST, reloads=reloads)
    return {"verdict": r.verdict, "seconds": r.seconds, "failed": r.failed(), **at_the_end(r.shop, r.rows)}


class _Bumpy:
    """A network on which two calls in a hundred are lost, as on any ordinary day."""

    def __init__(self, prices: PriceService, share: float, seed: int = 5) -> None:
        self._prices, self._share, self._random = prices, share, random.Random(seed)

    def send(self, call: PriceCall, reply: Reply) -> None:
        if self._random.random() < self._share:
            reply(Answer("down"))
        else:
            self._prices.handle(call, reply)


def percentile(values: list[float], share: float) -> float:
    """The smallest value that is at least as large as ``share`` of all values (nearest rank)."""
    ordered = sorted(values)
    return ordered[max(1, math.ceil(share * len(ordered) - 1e-9)) - 1]


def ordinary_day(fix: str) -> dict[str, Any]:
    """What a fix costs when nothing is wrong: five minutes at 80 pages a second, 2% of the calls lost, and once a
    minute two seconds with half as many people again."""
    s = settings_for(fix, USUAL)
    shop, crowd, _ = start(s, FIX_LOAD)
    shop.service.prices = _Bumpy(shop.prices, 0.02)
    for minute in range(5):
        shop.loop.at(minute * 60 + 30.0, crowd.set_rate, 1.5 * FIX_LOAD)
        shop.loop.at(minute * 60 + 32.0, crowd.set_rate, FIX_LOAD)
    shop.loop.run_until(300)
    crowd.set_rate(0)
    shop.loop.run_until(304)
    seconds = crowd.seconds.values()
    visits, waits = sum(x.visits for x in seconds), [w for x in seconds for w in x.waits]
    c = shop.service.count
    return {"visits": visits, "failed": sum(x.failed for x in seconds), "failed_pct": round(100 * sum(x.failed for x in seconds) / visits, 2),
            "old_pct": round(100 * sum(x.old for x in seconds) / visits, 2), "p50_ms": round(1000 * percentile(waits, 0.5)),
            "p99_ms": round(1000 * percentile(waits, 0.99)), "attempts_per_page": round(c["attempts"] / c["pages"], 3),
            "queries_per_second": round(shop.prices.count["queries"] / 300, 1),
            "price_servers": s.price_workers // USUAL.price_workers, "databases": s.db_limit // USUAL.db_limit}


def which_fix() -> dict[str, Any]:
    """Every fix against every loop, and its price on an ordinary day."""
    names = [*FIXES, *BUNDLES]
    results = spread([(_repair, fix, target) for fix in names for target in TARGETS] + [(ordinary_day, fix) for fix in names])
    width = len(TARGETS)
    rows = [{"fix": fix, "loops": dict(zip(TARGETS, results[i * width:(i + 1) * width])), "day": results[len(names) * width + i]}
            for i, fix in enumerate(names)]
    return {"load": FIX_LOAD, "rows": rows}

