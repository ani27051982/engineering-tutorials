"""Examples 9 and 10: getting out of it by hand, in the right and in the wrong order, and the guard that does it alone.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

from metastable.guard import Guard, Plan
from metastable.levers import DirectFleet
from metastable.settings import USUAL, Settings
from metastable.shop import Shop
from metastable.sim.lab import WINDOW, Shock, Watch, spread, start, strike
from metastable.sim.loops import LATE, LOAD
from metastable.sim.people import People
from metastable.store import Notebook
from metastable.watching import GOOD_ENOUGH, Reading

RELOADS = 1
TRIGGER = Shock(1.0, 5.0, "both", 1.0)
#: The cause is gone at second 10. Somebody acts at second 40.
ACT = 40
END = 240


class Lab:
    """A shop in trouble, with a guard that only acts when it is told to."""

    def __init__(self, settings: Settings = USUAL, load: float = LOAD, plan: Plan = Plan(), reloads: int = RELOADS,
                 guard: type[Guard] = Guard) -> None:
        """Quiet until somebody calls :meth:`run`."""
        self.settings = settings
        self.shop, self.crowd, self.watch = start(settings, load, reloads=reloads)
        self.notebook = Notebook()
        self.plan, self._kind, self._reloads = plan, guard, reloads
        self.guards: list[Guard] = []
        self.states: list[str] = []
        self.shop.loop.at(1.0, self._round)

    def add_guard(self, name: str = "guard-1", on: bool = True) -> Guard:
        """One more guard on the same notebook."""
        guard = self._kind(name, self.settings, DirectFleet(self.shop), self.notebook, lambda: self.shop.loop.now,
                           self.plan, 1.0 + self._reloads)
        guard.on = on
        self.guards.append(guard)
        return guard

    def _round(self) -> None:
        seen = [guard.round() for guard in self.guards]
        self.states.append(seen[0] if seen else "")
        self.shop.loop.after(1.0, self._round)

    def run(self, end: float) -> Lab:
        """Go on until second ``end``."""
        self.shop.loop.run_until(end)
        return self


def back_at(watch: Watch, begin: int) -> int | None:
    """The first second from ``begin`` on after which the shop stays well: 90% served in every window until the end."""
    rows, back = watch.rows, None
    for i in range(begin, len(rows) - WINDOW + 1):
        part = rows[i:i + WINDOW]
        well = sum(r["answers"] for r in part) >= GOOD_ENOUGH * sum(r["visits"] for r in part)
        back = (i if back is None else back) if well else None
    return back


def _lost(crowd: People, begin: int, end: int) -> int:
    """Visits that began in these seconds and never got their page."""
    return sum(s.failed for n, s in crowd.seconds.items() if begin <= n < end)


# ---------------------------------------------------------------------------------------------------------
# 9. The drill
# ---------------------------------------------------------------------------------------------------------
def _nothing(lab: Lab) -> None:
    """Wait and hope."""


def _begin(lab: Lab) -> None:
    guard = lab.guards[0]
    guard.on = True
    guard.begin(lab.notebook.term, "the drill")


def _restart(lab: Lab) -> None:
    shop = lab.shop
    shop.gateway.set_limit(0.001)  # nobody comes in while everything starts
    shop.service.restart()
    shop.prices.restart()
    shop.database.station.kill()
    shop.loop.after(10.0, shop.gateway.set_limit, None)


def _more_servers(lab: Lab) -> None:
    station = lab.shop.prices.station
    station.workers *= 3
    station.fill()


def _flush(lab: Lab) -> None:
    lab.shop.prices.cache.flush()


def _empty(lab: Lab) -> None:
    lab.shop.empty_queues()


def _all_at_once(lab: Lab) -> None:
    lab.shop.gateway.set_limit(2.5)
    lab.shop.loop.after(1.0, lab.shop.empty_queues)
    lab.shop.loop.after(10.0, lab.shop.gateway.set_limit, None)


WAYS: dict[str, tuple[Callable[[Lab], None], Plan]] = {
    "the right order": (_begin, Plan()),
    "wait and hope": (_nothing, Plan()),
    "restart everything": (_restart, Plan()),
    "three times the price servers": (_more_servers, Plan()),
    "flush the cache": (_flush, Plan()),
    "empty the lines, and nothing else": (_empty, Plan()),
    "cut, empty, and everybody back at once": (_all_at_once, Plan()),
    "the right order, without warming": (_begin, Plan(warm_to=0.0, popular=0)),
    "the lines emptied before the retries stop": (_begin, Plan(empty_first=True)),
}


def _way(name: str) -> dict[str, Any]:
    act, plan = WAYS[name]
    lab = Lab(plan=plan)
    guard = lab.add_guard(on=False)
    lab.shop.loop.at(5.0, strike, lab.shop, TRIGGER)
    lab.shop.loop.at(ACT + 0.5, act, lab)
    lab.run(END)
    back = back_at(lab.watch, ACT)
    result: dict[str, Any] = {"way": name, "down_s": None if back is None else back - ACT, "lost": _lost(lab.crowd, ACT, END - 5),
                              "falls": sum("too much" in str(line["reason"]) for line in guard.log)}
    if name == "the right order":
        result["steps"] = _steps(lab, guard)
    return result


def _steps(lab: Lab, guard: Guard) -> list[dict[str, Any]]:
    """The state of the shop at the end of each step."""
    rows = lab.watch.rows
    before = rows[ACT - 1]
    steps = [{"at_s": 0, "step": "stuck", "limit": None, **_picture(before)}]
    ends = [round(float(str(line["at"]))) for line in list(guard.log)[1:]] + [END - 6]
    for line, end in zip(guard.log, ends):
        if line["step"] != "idle":
            steps.append({"at_s": round(float(str(line["at"])) - ACT, 1), "step": line["step"], "limit": line["limit"],
                          **_picture(rows[end - 1])})
    return steps


def _picture(row: dict[str, Any]) -> dict[str, Any]:
    return {k: row[k] for k in ("visits", "answers", "price_line", "database_line", "hit_pct")}


def _sweep(cut_to: float, raise_by: float, warm: bool) -> dict[str, Any]:
    lab = Lab(plan=Plan(cut_to=cut_to, raise_by=raise_by) if warm else Plan(cut_to=cut_to, raise_by=raise_by, warm_to=0.0, popular=0))
    guard = lab.add_guard(on=False)
    lab.shop.loop.at(5.0, strike, lab.shop, TRIGGER)
    lab.shop.loop.at(ACT + 0.5, _begin, lab)
    lab.run(END)
    back = back_at(lab.watch, ACT)
    first = guard.log[0]["limit"]
    return {"cut_to": first, "raise_by": raise_by, "pages_per_second_each_second": round(raise_by * 100 / Plan().raise_every, 1),
            "warm": warm, "down_s": None if back is None else back - ACT, "lost": _lost(lab.crowd, ACT, END - 5),
            "falls": sum("too much" in str(line["reason"]) for line in guard.log)}


def recovery_drill() -> dict[str, Any]:
    """Nine ways out, step by step for the right one, and how low and how fast."""
    cuts, raises = (0.6, 3.0, 6.0, 7.2, 9.0, 12.0, 24.0), (0.025, 0.05, 0.1, 0.2, 0.4, 1.0)
    results = spread([(_way, name) for name in WAYS] + [(_sweep, cut, 0.1, False) for cut in cuts]
                     + [(_sweep, 0.6, r, warm) for warm in (True, False) for r in raises])
    n = len(WAYS)
    return {"load": LOAD, "hidden": round(25 / 6, 1), "ways": results[:n], "how_low": results[n:n + len(cuts)],
            "how_fast": results[n + len(cuts):]}


# ---------------------------------------------------------------------------------------------------------
# 10. The guard alone
# ---------------------------------------------------------------------------------------------------------
class HastyGuard(Guard):
    """A guard that takes every bad second for a stuck shop. It is here to show what that costs."""

    def __init__(self, *args: Any) -> None:
        """The judge says "stuck" as soon as pages fail."""
        super().__init__(*args)
        careful = self.judge.look

        def look(r: Reading) -> str:
            careful(r)
            return "stuck" if r.useful is not None and r.useful < GOOD_ENOUGH else "healthy"

        self.judge.look = look  # type: ignore[method-assign]


def _peak(lab: Lab) -> None:
    lab.crowd.set_rate(130.0)
    lab.shop.loop.after(30.0, lab.crowd.set_rate, LOAD)


def _slow_database(lab: Lab) -> None:
    station = lab.shop.database.station
    station.slow = 6.0
    lab.shop.loop.after(30.0, setattr, station, "slow", 1.0)


def _stop(lab: Lab) -> None:
    strike(lab.shop, Shock(1.0, 8.0))


def _trigger(lab: Lab) -> None:
    strike(lab.shop, TRIGGER)


#: What happens at second 10, and in which shop. Only the first one needs a recovery.
SCENES: dict[str, tuple[Callable[[Lab], None], Settings, int]] = {
    "stuck": (_trigger, USUAL, 1),
    "a line that drains by itself": (_stop, LATE, 0),
    "more people than it can serve, 30 s": (_peak, USUAL.but(queue_cap=0.5), 0),
    "a slow database, 30 s": (_slow_database, USUAL.but(queue_cap=0.5, one_fetch=True, late_fill=True), 0),
}
GUARDS = {"no guard": None, "hasty": (HastyGuard, Plan(patience=1)), "careful": (Guard, Plan())}


def _scene(name: str, kind: str) -> dict[str, Any]:
    act, settings, reloads = SCENES[name]
    guard, plan = GUARDS[kind] or (Guard, Plan())
    lab = Lab(settings, plan=plan, reloads=reloads, guard=guard)
    one = lab.add_guard(on=GUARDS[kind] is not None)
    lab.shop.loop.at(10.0, act, lab)
    lab.run(200)
    states = [s for i, s in enumerate(lab.states) if i >= 9 and (i == 9 or s != lab.states[i - 1])]
    begins = [line["at"] for line in one.log if line["step"] == "cut" and "too much" not in str(line["reason"])]
    back = back_at(lab.watch, 10)
    return {"scene": name, "guard": kind, "recoveries": len(begins), "began_after_s": round(begins[0] - 10) if begins else None,
            "lost": _lost(lab.crowd, 0, 195), "down_s": None if back is None else back - 10, "states": states}


def _patience(rounds: int) -> dict[str, Any]:
    """How long to wait before believing it: the time lost when it is true, against false starts."""
    out: dict[str, Any] = {"rounds": rounds}
    for key, scene in (("true", "stuck"), ("false", "a line that drains by itself")):
        act, settings, reloads = SCENES[scene]
        lab = Lab(settings, plan=Plan(patience=rounds), reloads=reloads)
        guard = lab.add_guard()
        lab.shop.loop.at(10.0, act, lab)
        lab.run(200)
        out[key] = {"recoveries": sum("rounds" in str(line["reason"]) for line in guard.log), "lost": _lost(lab.crowd, 0, 195)}
    return out


def _guard_dies(step: str | None, successor: bool = True) -> dict[str, Any]:
    """Two guards. The first one dies right after it has begun ``step``. None: nobody dies."""
    lab = Lab()
    first = lab.add_guard("guard-1")
    if successor:
        lab.add_guard("guard-2")
    lab.shop.loop.at(10.0, _trigger, lab)

    def watch() -> None:
        if step is not None and first in lab.guards and lab.notebook.recovery.step == step:
            lab.guards.remove(first)
        lab.shop.loop.after(0.5, watch)

    lab.shop.loop.at(1.5, watch)
    lab.run(200)
    lines = sorted((line for guard in {first, *lab.guards} for line in guard.log), key=lambda line: (line["at"], str(line["guard"])))
    back = back_at(lab.watch, 10)
    return {"dies_in": step, "successor": successor, "finished_by": lines[-1]["guard"], "ends": lines[-1]["step"],
            "steps_by": {str(g): sum(line["guard"] == g for line in lines) for g in ("guard-1", "guard-2")},
            "term": lab.notebook.term, "down_s": None if back is None else back - 10, "lost": _lost(lab.crowd, 0, 195),
            "limit_at_the_end": lab.shop.gateway.limit,
            "served_at_the_end": round(sum(r["answers"] for r in lab.watch.rows[-30:]) / 30, 1)}


def guard_alone() -> dict[str, Any]:
    """Four scenes with three kinds of guard, patience, and guards that die."""
    deaths = (None, "cut", "no_retries", "empty", "warm", "raise", "watch", "lift")
    patience = (1, 3, 5, 10, 20)
    calls = ([(_scene, scene, kind) for scene in SCENES for kind in GUARDS] + [(_patience, n) for n in patience]
             + [(_guard_dies, step) for step in deaths] + [(_guard_dies, "raise", False)])
    results = spread(calls)
    n, m = len(SCENES) * len(GUARDS), len(patience)
    return {"scenes": results[:n], "patience": results[n:n + m], "deaths": results[n + m:]}
