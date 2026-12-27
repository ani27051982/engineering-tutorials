"""``make examples``: compute every worked example, print its tables, and check what the README says about it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import sys
from collections.abc import Callable, Iterable
from typing import Any

from metastable.scenarios import LOAD_TEST, SCENARIOS
from metastable.tables import TABLES

Data = dict[str, Any]


def _near(measured: float, formula: float, share: float = 0.13) -> bool:
    return abs(measured - formula) <= share * formula + 1e-9


def _fix(d: Data, name: str) -> Data:
    return next(r for r in d["rows"] if r["fix"] == name)


def _broken(d: Data, name: str) -> list[bool]:
    """For each loop: does this fix alone bring the shop back?"""
    return [run["verdict"] != "stuck" for run in _fix(d, name)["loops"].values()]


def _way(d: Data, name: str) -> Data:
    return next(w for w in d["ways"] if w["way"] == name)


def _fast(d: Data, warm: bool) -> Data:
    """The fastest return of the sweep, with or without a warm cache."""
    return [r for r in d["how_fast"] if r["warm"] == warm][-1]


def _scene(d: Data, scene: str, guard: str) -> Data:
    return next(s for s in d["scenes"] if (s["scene"], s["guard"]) == (scene, guard))


#: What this page claims, as code. ``make examples`` and a regression test ask each of them.
CLAIMS: dict[str, list[tuple[str, Callable[[Data], bool]]]] = {
    "one_request": [
        ("healthy: one attempt, in time", lambda d: d["pages"][0]["status"] == 200 and len(d["pages"][0]["attempts"]) == 1),
        ("stuck: all work is done after the customer has left", lambda d: d["pages"][2]["status"] == 504
         and d["pages"][2]["work_after_the_end_ms"] == d["pages"][2]["work_ms"] > 0)],
    "front_door": [
        ("a client cannot give itself more attempts", lambda d: next(r["attempts"] for r in d["rows"] if "attempts" in r) == 3),
        ("nothing unsigned gets through", lambda d: all(r["status"] == 401 for r in d["rows"] if r["who"] == "inside the network"))],
    "retries": [
        ("two attempts are enough to stay down", lambda d: [r["verdict"] for r in d["runs"]] == ["at once"] + ["stuck"] * 4),
        ("the danger point is near capacity / attempts really sent", lambda d: all(_near(r["measured"], r["formula"]) for r in d["danger"])),
        ("with a pause it is within 15%", lambda d: all(_near(r["measured"], r["formula"], 0.15) for r in d["pauses"])),
        ("small pauses do not move the danger point", lambda d: d["pauses"][1]["measured"] == d["pauses"][0]["measured"])],
    "cold_cache": [
        ("a better hit ratio raises the advertised capacity", lambda d: [r["advertised"] for r in d["ratios"]] == sorted(r["advertised"] for r in d["ratios"])),
        ("and leaves the hidden one where it is", lambda d: all(_near(r["hidden"], 25.0) for r in d["ratios"]))],
    "late_work": [
        ("alone, a late line drains", lambda d: all(r["verdict"] != "stuck" for r in d["runs"] if r["case"] == "alone")),
        ("with reloads it is stuck", lambda d: all(r["verdict"] == "stuck" for r in d["runs"]
                                                   if r["case"] == "people press reload once" and r["line"].startswith("first"))),
        ("the danger points are near the formulas", lambda d: all(_near(r["measured"], r["formula"]) for r in d["danger"]))],
    "together": [("the factors multiply", lambda d: all(_near(r["measured"], r["formula"]) for r in d["rows"]))],
    "danger_map": [("at most one square in eight is predicted wrongly", lambda d: all(m["wrong"] * 8 <= m["squares"] for m in d["maps"]))],
    "which_fix": [
        ("a short line breaks every loop", lambda d: all(_broken(d, "short line, half a second"))),
        ("backoff with jitter breaks none", lambda d: not any(_broken(d, "backoff with jitter"))),
        ("one fetch alone breaks none", lambda d: not any(_broken(d, "one fetch per product"))),
        ("the wrong age limit at the database leaves the cold cache stuck",
         lambda d: _broken(d, "drop expired work")[1:3] == [True, True] and _broken(d, "the same, 1 s at the database")[1:3] == [False, False]),
        ("every fix together breaks every loop", lambda d: all(_broken(d, "every fix")))],
    "early_warning": [
        ("only the hidden capacity warns in every dangerous hour", lambda d: [a["missed"] for a in d["alarms"]][-1] == 0
         and all(a["missed"] > 0 for a in d["alarms"][:-1])),
        ("the errors never warn", lambda d: d["alarms"][1]["first"] is None),
        ("reloads that nobody told the guard about make its estimate twice too high", lambda d: d["surprises"][4]["live"] > 1.8 * d["surprises"][4]["measured"])],
    "recovery_drill": [
        ("the right order brings it back", lambda d: _way(d, "the right order")["down_s"] is not None),
        ("waiting, restarting, more servers, flushing, emptying and everybody at once do not", lambda d: all(
            w["down_s"] is None for w in d["ways"][1:7])),
        ("warming makes a fast return possible, and a slow one no faster", lambda d: _fast(d, True)["down_s"] is not None
         and _fast(d, False)["down_s"] is None and _way(d, "the right order, without warming")["down_s"] is not None),
        ("emptying the lines before the retries stop costs more", lambda d: _way(d, "the lines emptied before the retries stop")["lost"]
         > _way(d, "the right order")["lost"])],
    "guard_alone": [
        ("the careful guard acts only when it is stuck", lambda d: [s["recoveries"] for s in d["scenes"] if s["guard"] == "careful"] == [1, 0, 0, 0]),
        ("the hasty one acts every time", lambda d: all(s["recoveries"] for s in d["scenes"] if s["guard"] == "hasty")),
        ("and loses more pages in a peak", lambda d: _scene(d, "more people than it can serve, 30 s", "hasty")["lost"]
         > _scene(d, "more people than it can serve, 30 s", "careful")["lost"]),
        ("whenever the first guard dies, the second one finishes", lambda d: all(x["ends"] == "idle" for x in d["deaths"] if x["successor"]))],
    "day": [
        ("as usually built, the first trouble ends the day", lambda d: d["runs"][0]["down_min"] > 800),
        ("with every fix: less than two minutes", lambda d: d["runs"][3]["down_min"] < 2),
        ("and then the guard changes hardly anything", lambda d: abs(d["runs"][4]["useful_pct"] - d["runs"][3]["useful_pct"]) < 0.1)],
    "capacity_plan": [("the hidden capacity stays the same share", lambda d: all(_near(p["hidden"] / p["peak"], 25 / 6 / 80, 0.01) for p in d["plans"]))],
}


def show(names: Iterable[str], results: Callable[[str], Data], write: Callable[[str], Any] = print) -> bool:
    """Print the tables of these scenarios and the outcome of their claims. True if all claims hold."""
    well = True
    for name in names:
        data = results(name)
        write(f"## {name}")
        for table in TABLES[name](data):
            write("")
            for line in table:
                write(line)
        write("")
        for claim, holds in CLAIMS[name]:
            good = holds(data)
            well = well and good
            write(f"[{'ok' if good else 'FAIL'}] {claim}")
        write("")
    return well


def main() -> int:
    """Everything except the load test. Exit status 1 if a claim does not hold."""
    return 0 if show((n for n in SCENARIOS if n not in LOAD_TEST), lambda name: SCENARIOS[name]()) else 1


if __name__ == "__main__":
    sys.exit(main())
