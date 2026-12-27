"""Example 8: seeing it before it happens.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

from metastable.formulas import capacity, pages_per_visit
from metastable.levers import DirectFleet
from metastable.settings import USUAL, Settings
from metastable.sim.fixes import percentile
from metastable.sim.lab import QUIET, Shock, follow, hidden_capacity, spread, start, strike
from metastable.watching import Judge, reading

#: Pages a second for each hour of the day.
CURVE = (18, 14, 12, 12, 13, 16, 22, 30, 38, 44, 48, 54, 58, 60, 58, 60, 64, 72, 82, 90, 84, 66, 44, 28)
#: In these hours a backup makes every query three times slower.
BACKUP = (2, 3)
#: A shop that has repaired its cache (one fetch, late answers) and still tries twice. Its danger is at 50.
SHOP = USUAL.but(attempts=2, one_fetch=True, late_fill=True)
ALARMS = {"CPU above 80%": lambda h: h["cpu_pct"] > 80, "errors above 1%": lambda h: h["error_pct"] > 1,
          "p99 above 500 ms": lambda h: h["p99_ms"] > 500, "load above the hidden capacity": lambda h: h["load"] > h["hidden"]}


def _hour(hour: int) -> dict[str, Any]:
    """Forty quiet seconds of one hour, as a dashboard sees them, and then the truth: one shock."""
    load, slow = float(CURVE[hour]), 3.0 if hour in BACKUP else 1.0
    shop, crowd, _ = start(SHOP, load, seed=hour + 1)
    shop.database.station.slow = slow
    fleet, judge = DirectFleet(shop), Judge(SHOP)
    before = fleet.read()
    for second in range(1, 41):
        shop.loop.run_until(second)
        after = fleet.read()
        judge.look(reading(before, after, second, 1.0))
        before = after
    waits = [w for s in crowd.seconds.values() for w in s.waits]
    ended = sum(s.served + s.failed for s in crowd.seconds.values())
    # The truth: the price servers stop for three seconds. A backup would go on, so the shock meets it as well.
    shocked, _, watch = start(SHOP, load, seed=hour + 1)
    shocked.database.station.slow = slow
    shocked.loop.run_until(QUIET)
    strike(shocked, Shock(1.0, 3.0))
    verdict, seconds = follow(shocked, watch, QUIET + 3, longest=120)
    return {"hour": hour, "load": round(judge.load(40)), "cpu_pct": round(100 * shop.prices.station.stats.busy / 40 / SHOP.price_workers),
            "error_pct": round(100 * sum(s.failed for s in crowd.seconds.values()) / ended, 1),
            "p99_ms": round(1000 * percentile(waits, 0.99)), "hidden": round(judge.capacity().hidden, 1),
            "after_a_shock": verdict, "after_a_shock_s": seconds}


def _alarm(name: str, hours: list[dict[str, Any]]) -> dict[str, Any]:
    fires = [h["hour"] for h in hours if ALARMS[name](h)]
    danger = [h["hour"] for h in hours if h["after_a_shock"] == "stuck"]
    return {"alarm": name, "first": fires[0] if fires else None, "right": len(set(fires) & set(danger)),
            "missed": len(set(danger) - set(fires)), "false": len(set(fires) - set(danger))}


#: What the guard believes against what is true: name, the shop as it really is, and reloads.
SURPRISES: dict[str, tuple[Settings, int]] = {
    "nothing is different": (SHOP, 0),
    "the hit ratio falls (time to live 10 s, not 30)": (SHOP.but(ttl=10.0), 0),
    "a release makes each price 40% slower": (SHOP.but(price_cost=0.056), 0),
    "one of the four price servers is gone": (SHOP.but(price_workers=3), 0),
    "people press reload, and nobody told the guard": (SHOP, 1),
    "somebody has set three attempts": (SHOP.but(attempts=3), 0),
}


def _surprise(name: str) -> dict[str, Any]:
    """Three estimates of the same number: from the settings on paper, from live numbers, and by experiment."""
    real, reloads = SURPRISES[name]
    shop, _, _ = start(real, 40.0, reloads=reloads)
    fleet = DirectFleet(shop)
    # The guard knows the settings on paper. Costs and workers it reads from the counters.
    judge = Judge(SHOP)
    before = fleet.read()
    for second in range(1, 41):
        shop.loop.run_until(second)
        after = fleet.read()
        judge.look(reading(before, after, second, 1.0))
        before = after
    truth = capacity(real, 0.8, pages_per_visit(reloads)).hidden
    return {"what": name, "on_paper": round(capacity(SHOP, 0.8).hidden, 1), "live": round(judge.capacity().hidden, 1),
            "measured": hidden_capacity(real, Shock(1.0, 5.0), truth, reloads)}


def small_test(instances: int = 10, load: float = 60.0, seed: int = 1) -> dict[str, Any]:
    """Measure the danger point on one instance of many: give it more and more work, stop it for two seconds each
    time, and look whether it comes back. When it does not, take its customers away until it is well."""
    shop, crowd, watch = start(SHOP, 30.0, seed)
    levels, second = [], 0
    for level in range(30, 100, 5):
        crowd.set_rate(float(level))
        shop.loop.run_until(second + 10)
        strike(shop, Shock(1.0, 2.0))
        shop.loop.run_until(second + 32)
        last = watch.rows[-5:]
        back = sum(r["answers"] for r in last) >= 0.9 * sum(r["visits"] for r in last)
        levels.append({"load": level, "back": back})
        second += 32
        if not back:
            crowd.set_rate(0.0)
            while shop.prices.station.waiting:
                second += 1
                shop.loop.run_until(second)
            break
    lost = sum(s.failed for s in crowd.seconds.values())
    everybody = round(instances * load * second)
    return {"instances": instances, "levels": levels, "seconds": second, "lost": lost, "visits_of_the_fleet": everybody,
            "lost_pct_of_the_fleet": round(100 * lost / everybody, 2),
            "safe": max(x["load"] for x in levels if x["back"]), "not_safe": levels[-1]["load"]}


def early_warning() -> dict[str, Any]:
    """A day of traffic, four alarms, the errors of the estimate, and a small test."""
    results = spread([(_hour, h) for h in range(24)] + [(_surprise, n) for n in SURPRISES] + [(small_test,)])
    hours, surprises, test = results[:24], results[24:-1], results[-1]
    return {"hours": hours, "alarms": [_alarm(name, hours) for name in ALARMS], "surprises": surprises, "small_test": test}


