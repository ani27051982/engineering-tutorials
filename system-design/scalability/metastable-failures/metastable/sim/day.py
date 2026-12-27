"""One day with busy hours and four small troubles, for five versions of the shop; and the capacity plan.

Simulating each request of a whole day would take an hour. So each hour is simulated for its first minute,
and longer if the shop is not well by then. What the last half minute looked like is taken for the rest of
the hour. Nobody helps: no version has an engineer on call.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

from metastable.formulas import capacity, pages_inside, pages_per_visit, prices_per_second, queries_per_second
from metastable.settings import FIXED, FULL, USUAL, Settings
from metastable.shop import Shop
from metastable.sim.drill import Lab
from metastable.sim.fixes import percentile
from metastable.sim.lab import spread, start

#: Visits a second for each hour.
CURVE = (12, 8, 5, 3, 3, 6, 15, 28, 42, 55, 62, 66, 70, 68, 64, 62, 66, 72, 78, 80, 74, 58, 36, 20)
HOUR = 3600
MINUTE = 60
LONGEST = 300


def _restart(lab: Lab) -> None:
    """A new version: the four price servers restart one after the other, each with an empty part of the cache."""
    shop = lab.shop

    def next_one(left: int) -> None:
        shop.prices.station.take_workers(0.25 if left else 0.0)
        if left:
            shop.prices.cache.flush(1 / left)  # a quarter of the first cache, a third of what is left, ...
            shop.loop.after(5.0, next_one, left - 1)

    next_one(4)


def _flush(lab: Lab) -> None:
    lab.shop.prices.cache.flush()


def _slow(lab: Lab) -> None:
    station = lab.shop.database.station
    station.slow = 6.0
    lab.shop.loop.after(30.0, setattr, station, "slow", 1.0)


def _double(lab: Lab) -> None:
    usual = lab.crowd.rate
    lab.crowd.set_rate(2 * usual)
    lab.shop.loop.after(20.0, lab.crowd.set_rate, usual)


#: Hour to what happens in its tenth second.
TROUBLE = {10: ("a rolling restart", _restart), 13: ("somebody flushes the cache", _flush),
           16: ("the database is slow for 30 s", _slow), 19: ("twice the people for 20 s", _double)}

VERSIONS: dict[str, tuple[Settings, bool]] = {
    "as usually built": (USUAL, False), "with the usual fixes": (FIXED, False),
    "as usually built, with the guard": (USUAL, True), "with every fix": (FULL, False),
    "with every fix and the guard": (FULL, True)}


def _share(lab: Lab) -> float:
    """The share of the visits that got their page, over the last half minute."""
    last = lab.watch.rows[-30:]
    return min(1.0, sum(r["answers"] for r in last) / max(1, sum(r["visits"] for r in last)))


def _one_day(name: str) -> dict[str, Any]:
    settings, guarded = VERSIONS[name]
    # Half of the people press reload once.
    lab = Lab(settings, load=float(CURVE[0]), reloads=1)
    lab.crowd.reload_share = 0.5
    lab.guards.clear()
    guard = lab.add_guard(on=guarded)
    shop, rows = lab.shop, lab.watch.rows
    now, hours, visits, useful, waits, down = 0, [], 0.0, 0.0, [], 0.0
    share = 1.0
    for hour, load in enumerate(CURVE):
        begin = now
        lab.crowd.set_rate(float(load))
        if hour in TROUBLE:
            shop.loop.at(begin + 10.0, TROUBLE[hour][1], lab)
        now += MINUTE
        lab.run(now)
        dead = share < 0.1  # it was stuck an hour ago; one minute is enough to see that it still is
        while now - begin < LONGEST and (_share(lab) < 0.9 or lab.notebook.recovery.step != "idle") and not (
                dead and _share(lab) < 0.1):
            now += 10
            lab.run(now)
        # A second is bad when the five seconds around it are. Then the rest of the hour, as the last half minute was.
        bad = sum(sum(r["answers"] for r in rows[max(begin, i - 2):i + 3]) < 0.9 * sum(r["visits"] for r in rows[max(begin, i - 2):i + 3])
                  for i in range(begin, now))
        share = _share(lab)
        rest = HOUR - (now - begin)
        seen = [crowd for n, crowd in lab.crowd.seconds.items() if begin <= n < now]
        came, got = sum(s.visits for s in seen), sum(r["answers"] for r in rows[begin:now])
        hour_down = (bad + (rest if share < 0.9 else 0)) / 60
        hours.append({"hour": hour, "load": load, "trouble": TROUBLE[hour][0] if hour in TROUBLE else None,
                      "simulated_s": now - begin, "down_min": round(hour_down, 1),
                      "useful_pct": round(100 * (got + rest * load * share) / (came + rest * load), 1)})
        down += hour_down
        visits += came + rest * load
        useful += got + rest * load * share
        waits += [w for s in seen for w in s.waits]
        if share < 0.5:
            _forget(shop, settings)
    c = shop.service.count
    return {"version": name, "visits": round(visits), "useful": round(useful), "useful_pct": round(100 * useful / visits, 2),
            "down_min": round(down, 1), "p50_ms": round(1000 * percentile(waits, 0.5)), "p95_ms": round(1000 * percentile(waits, 0.95)),
            "p99_ms": round(1000 * percentile(waits, 0.99)), "attempts_per_page": round(c["attempts"] / c["pages"], 2),
            "queries": shop.prices.count["queries"], "queries_per_answer": round(shop.prices.count["queries"] / shop.gateway.count["ok"], 2),
            "recoveries": sum("rounds" in str(line["reason"]) for line in guard.log), "hours": hours}


def _forget(shop: Shop, settings: Settings) -> None:
    """The unseen part of an hour in which the shop was stuck: a line of an hour's length would only cost memory."""
    for station, rate in ((shop.prices.station, prices_per_second(settings)), (shop.database.station, queries_per_second(settings))):
        while len(station.waiting) > 100 * rate:
            station.waiting.pop()


def day() -> dict[str, Any]:
    """All versions, hour by hour."""
    return {"trouble": {str(h): what for h, (what, _) in TROUBLE.items()}, "runs": spread((_one_day, name) for name in VERSIONS)}


def _by_itself(size: float, seed: int) -> bool:
    """Ten minutes at 60% of what the shop can do (72% at 0.6x: only whole workers), and nothing happens. Does it get stuck all the same?"""
    s = USUAL.but(price_workers=round(4 * size) or 1, price_cost=0.04 if size >= 0.5 else 0.05, db_limit=round(5 * size), products=round(500 * size))
    shop, _, watch = start(s, 60.0 * size, seed, reloads=1)
    for end in range(20, 600, 20):
        shop.loop.run_until(end)
        last = watch.rows[-20:]
        if sum(r["answers"] for r in last) < 0.5 * sum(r["visits"] for r in last):
            return True
    return False


def capacity_plan() -> dict[str, Any]:
    """The same shop for ten and a hundred times as many people. Everything grows in step, except the time to warm."""
    plans = []
    for times in (1, 10, 100):
        s = USUAL.but(price_workers=4 * times, db_limit=5 * times, products=500 * times)
        fixed = FULL.but(price_workers=4 * times, db_limit=5 * times)
        hidden = capacity(s, 0.86, pages_per_visit(1)).hidden
        plans.append({"times": times, "peak": 80 * times, "price_workers": s.price_workers, "queries_at_a_time": s.db_limit,
                      "queries_healthy": round(80 * times * 0.14, 1), "queries_cold": 80 * times * 3 * 2,
                      "advertised": round(capacity(s, 0.86).advertised), "hidden": round(hidden, 1),
                      "hidden_with_every_fix": round(capacity(fixed, 0.86, pages_per_visit(1)).hidden),
                      "pages_inside_healthy": round(80 * times * 0.09), "pages_inside_safe": pages_inside(s, capacity(s, 0.86).hidden),
                      "products": s.products, "warm_s": round(0.6 * s.products / (0.6 * queries_per_second(s))),
                      "warm_s_one_database": round(0.6 * s.products / (0.6 * 25))})
    sizes, seeds = (0.2, 0.6, 1.0), range(1, 7)
    fell = spread((_by_itself, size, seed) for size in sizes for seed in seeds)
    return {"plans": plans, "by_itself": [{"size": size, "load": round(60 * size), "days": len(seeds), "fell": sum(fell[i * 6:i * 6 + 6])}
                                          for i, size in enumerate(sizes)]}
