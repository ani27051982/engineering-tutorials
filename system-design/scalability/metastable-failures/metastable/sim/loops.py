"""Examples 1 to 5: one request, the three loops one at a time, and the loops together.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

from metastable.formulas import Capacity, attempts_on_average, attempts_sent, capacity, line_after, pages_per_visit
from metastable.settings import ALWAYS, USUAL, Settings
from metastable.shop_service import Page
from metastable.sim.lab import QUIET, Shock, at_the_end, experiment, hidden_capacity, spread, start, strike
from metastable.sim.people import hit_ratio

#: The three loops, each alone: settings, what the shock hits, and how often people press reload.
RETRIES = USUAL.but(ttl=ALWAYS)
COLD = USUAL.but(attempts=1)
LATE = USUAL.but(ttl=ALWAYS, attempts=1)

#: What stops during the examples if nothing else is said.
LOAD = 60.0


def hit_at(s: Settings, load: float) -> float:
    """The hit ratio on a quiet day; 1 for a cache that never forgets."""
    return 1.0 if s.ttl == ALWAYS else round(hit_ratio(load, s.ttl, s.products), 4)


# ---------------------------------------------------------------------------------------------------------
# 1. One request
# ---------------------------------------------------------------------------------------------------------
def one_page(when: str) -> dict[str, Any]:
    """Follow one page for a product that few people ask for, in one of three states of the shop."""
    shop, crowd, _ = start(USUAL, LOAD, reloads=1)
    crowd.reload_share = 1.0
    shop.loop.run_until(QUIET)
    if when != "healthy":
        strike(shop, Shock(1.0, 5.0, "both"))
        shop.loop.run_until(QUIET + (1.0 if when == "during the trigger" else 15.0))
    product, seen, ended = "p-400", [], []
    shop.prices.cache.forget(product, 1)
    began = shop.loop.now

    def reply(page: Page) -> None:
        ended.append((page, shop.loop.now))

    shop.gateway.open("mia", "member", "browse", product, reply)
    number = f"r-{shop.gateway.count['offered']:06d}"
    shop.loop.trace = lambda call, what, value: (
        seen.append((call, what, value, shop.loop.now)) if call.startswith(number) else None)
    shop.loop.run_until(began + 3.5)
    # The page is over. Its attempts may not be.
    while len([1 for _, what, *_ in seen if what == "price"]) < len([1 for _, what, *_ in seen if what == "sent"]):
        shop.loop.run_until(shop.loop.now + 1)
    shop.loop.run_until(shop.loop.now + 5)
    page, end = ended[0]
    attempts = []
    for call, what, value, at in seen:
        if what == "sent":
            attempts.append({"sent": round(at - began, 3), "gave_up": round(at + value - began, 3)})
        else:
            attempts[int(call.rpartition(".")[2]) - 1][what] = {"waited": round(value, 3), "done": round(at - began, 3)}
    for a in attempts:
        a["in_time"] = "row" in a and a["row"]["done"] <= a["gave_up"]
    return {"when": when, "status": shop.gateway.STATUS[page.status], "seconds": round(end - began, 3),
            "attempts": attempts, "queries": sum("row" in a for a in attempts),
            "work_ms": round(1000 * sum(USUAL.price_cost + USUAL.query_cost * ("row" in a) for a in attempts)),
            "work_after_the_end_ms": round(1000 * sum(
                USUAL.price_cost * (a["price"]["done"] > end - began) + USUAL.query_cost * ("row" in a and a["row"]["done"] > end - began)
                for a in attempts))}


def one_request() -> dict[str, Any]:
    """The same page in a healthy shop, during the trigger, and in the stuck shop after it."""
    return {"load": LOAD, "pages": [one_page(w) for w in ("healthy", "during the trigger", "stuck")]}


# ---------------------------------------------------------------------------------------------------------
# 2. Loop one: retries
# ---------------------------------------------------------------------------------------------------------
def timeline(rows: list[dict[str, Any]], every: int, seconds: int) -> list[dict[str, Any]]:
    """Means over ``every`` seconds, relative to the beginning of the shock."""
    out = []
    for i in range(0, min(seconds, len(rows)), every):
        part = rows[i:i + every]
        hits = [r["hit_pct"] for r in part if r["hit_pct"] is not None]
        out.append({"from": i - QUIET, **{k: round(sum(r[k] for r in part) / len(part)) for k in (
            "visits", "attempts", "done", "queries", "answers")}, "price_line": part[-1]["price_line"],
            "database_line": part[-1]["database_line"], "hit_pct": round(sum(hits) / len(hits)) if hits else None})
    return out


def _retry_run(attempts: int, load: float, shock: Shock) -> dict[str, Any]:
    r = experiment(RETRIES.but(attempts=attempts), load, shock)
    c = r.shop.service.count
    return {"attempts": attempts, "verdict": r.verdict, "seconds": r.seconds, "timeline": timeline(r.rows, 5, 60),
            "failed": r.failed(), "useless_pct": round(100 * c["late_answers"] / max(1, r.shop.prices.station.stats.done))}


def smallest_shock(settings: Settings, load: float, longest: float = 6.0) -> float | None:
    """The shortest full stop, in seconds, that keeps the shop down. None if even ``longest`` does not."""
    if experiment(settings, load, Shock(1.0, longest)).verdict != "stuck":
        return None
    low, high = 0.0, longest
    while high - low > 0.1:
        middle = (low + high) / 2
        if experiment(settings, load, Shock(1.0, middle)).verdict == "stuck":
            high = middle
        else:
            low = middle
    return round(high, 1)


def predicted_shock(settings: Settings, load: float) -> float | None:
    """The same from the formula: the stop after which the line is longer than an attempt lasts."""
    s, rate = settings, settings.price_workers / settings.price_cost
    if load * attempts_sent(s) <= rate:
        return None
    seconds = 0.0
    while line_after(load, attempts_sent(s), s.attempt_timeout, rate, 1.0, seconds) <= rate * s.attempt_timeout:
        seconds += 0.01
    return round(seconds, 1)


def retries() -> dict[str, Any]:
    """Attempts from 1 to 5: what a five second stop does, where the danger begins, and whether backoff helps."""
    shock, big = Shock(1.0, 5.0), Shock(1.0, 10.0)
    counts = (1, 2, 3, 4, 5)
    waits = [("none", RETRIES), ("up to 0.1 s, doubling", RETRIES.but(backoff=0.1)),
             ("up to 1 s, doubling", RETRIES.but(backoff=1.0, backoff_cap=4.0)),
             ("up to 8 s, the page waits 30 s", RETRIES.but(page_deadline=30.0, backoff=8.0, backoff_cap=8.0))]
    each = [RETRIES.but(attempts=a) for a in counts] + [s for _, s in waits]
    results = spread([(hidden_capacity, s, big, capacity(s, 1.0).hidden) for s in each]
                     + [(smallest_shock, s, LOAD) for s in each] + [(_retry_run, a, LOAD, shock) for a in counts])
    hidden, smallest, runs = results[:len(each)], results[len(each):2 * len(each)], results[2 * len(each):]
    pauses, stops = hidden[len(counts):], smallest[len(counts):]
    return {
        "load": LOAD, "shock_s": shock.duration, "capacity": 100, "runs": runs,
        "danger": [{"attempts": a, "sent": attempts_sent(RETRIES.but(attempts=a)), "simple": round(100 / a, 1),
                    "formula": round(capacity(RETRIES.but(attempts=a), 1.0).hidden, 1), "measured": h,
                    "smallest_stop_s": stop, "smallest_stop_formula_s": predicted_shock(RETRIES.but(attempts=a), LOAD)}
                   for a, h, stop in zip(counts, hidden, smallest)],
        "pauses": [{"pause": name, "sent": attempts_sent(s), "page_deadline_s": s.page_deadline,
                    "formula": round(capacity(s, 1.0).hidden, 1), "measured": h, "smallest_stop_s": stop}
                   for (name, s), h, stop in zip(waits, pauses, stops)]}


# ---------------------------------------------------------------------------------------------------------
# 3. Loop two: a cold cache
# ---------------------------------------------------------------------------------------------------------
#: Enough workers that only the database can be the limit.
WIDE = COLD.but(price_workers=24)


def _quiet(settings: Settings, load: float, seconds: int = 60) -> tuple[bool, float]:
    """Is the shop still well after a quiet time without any shock, and what was its hit ratio?"""
    shop, crowd, watch = start(settings, load)
    shop.loop.run_until(seconds)
    last, c = watch.rows[-10:], shop.prices.count
    return (sum(r["answers"] for r in last) >= 0.9 * sum(r["visits"] for r in last), c["hits"] / (c["hits"] + c["misses"]))


def advertised_capacity(settings: Settings, low: float, high: float) -> tuple[float, float]:
    """The highest load, by bisection, that the shop serves on a quiet day, and the hit ratio that it has then."""
    hit = 0.0
    while high - low > 0.03 * high:
        middle = (low + high) / 2
        well, ratio = _quiet(settings, middle)
        low, high, hit = (middle, high, ratio) if well else (low, middle, hit)
    return round(low, 1), hit


def _ratio_row(ttl: float) -> dict[str, Any]:
    s = WIDE.but(ttl=ttl)
    advertised, hit = advertised_capacity(s, 10.0, 200.0)
    return {"ttl_s": round(ttl), "hit_pct": round(100 * hit), "advertised": advertised, "advertised_formula": round(25 / (1 - hit), 1),
            "hidden": hidden_capacity(s, Shock(1.0, 20.0, "database", 1.0), 25.0), "hidden_formula": 25.0}


def _cold_run(load: float, name: str, shock: Shock) -> dict[str, Any]:
    r = experiment(COLD, load, shock)
    return {"load": load, "shock": name, "verdict": r.verdict, "seconds": r.seconds, "timeline": timeline(r.rows, 5, 65),
            "late_rows": r.shop.prices.count["late_rows"], "queries": r.shop.prices.count["queries"]}


def cold_cache() -> dict[str, Any]:
    """A better hit ratio raises what the shop can serve and leaves the danger point where it was."""
    shocks = [("cache lost", Shock(0.0, 1.0, "database", 1.0)), ("half of the cache lost", Shock(0.0, 1.0, "database", 0.5)),
              ("database stops 10 s", Shock(1.0, 10.0, "database")),
              ("cache lost, database stops 10 s", Shock(1.0, 10.0, "database", 1.0))]
    ttls = (0.001, 5.0, 10.0, 15.0, 18.0)
    results = spread([(_ratio_row, t) for t in ttls]
                     + [(_cold_run, load, name, shock) for load in (20.0, 30.0, 60.0) for name, shock in shocks])
    return {"queries_per_second": 25, "ratios": results[:len(ttls)], "runs": results[len(ttls):]}


# ---------------------------------------------------------------------------------------------------------
# 4. Loop three: a line full of expired work
# ---------------------------------------------------------------------------------------------------------
LINES = {"first come, first served": {}, "drop expired work": {"drop_expired": True}, "newest first": {"newest_first": True},
         "short line": {"queue_cap": 0.5}}
#: A price takes twice as long when 200 wait, and never more than 1.6 times as long.
SLOWER = {"slow_from": 200.0, "slowest": 1.6}
CASES = {"alone": ({}, 0), "people press reload once": ({}, 1), "a long line makes work slower": (SLOWER, 0)}


def _line_run(line: str, case: str, load: float) -> dict[str, Any]:
    change, reloads = CASES[case]
    r = experiment(LATE.but(**LINES[line], **change), load, Shock(1.0, 10.0), reloads=reloads)
    return {"line": line, "case": case, "load": load, "verdict": r.verdict, "seconds": r.seconds, "failed": r.failed(),
            "longest_line": max(row["price_line"] for row in r.rows), **at_the_end(r.shop, r.rows)}


def late_work() -> dict[str, Any]:
    """The same ten second stop for four kinds of line, alone and with two things that close the loop."""
    jobs = [(_line_run, line, case, load) for case in CASES for load in (60.0, 80.0, 90.0) for line in LINES]
    formulas = {case: capacity(LATE.but(**change), 1.0, pages_per_visit(reloads)).hidden
                for case, (change, reloads) in CASES.items()}
    results = spread(jobs + [(hidden_capacity, LATE.but(**change), Shock(1.0, 10.0), formulas[case], reloads)
                             for case, (change, reloads) in CASES.items()])
    # Alone the line is gone after (line - capacity x patience) / (capacity - load) seconds.
    drains = [{"load": load, "formula_s": round((load * 10 - 100) / (100 - load), 1)} for load in (60.0, 80.0, 90.0)]
    timelines = {case: timeline(experiment(LATE, 60.0, Shock(1.0, 10.0), reloads=CASES[case][1]).rows, 5, 65)
                 for case in ("alone", "people press reload once")}
    return {"stop_s": 10, "runs": results[:len(jobs)], "drains": drains, "timelines": timelines,
            "danger": [{"case": case, "formula": round(formulas[case], 1), "measured": m}
                       for case, m in zip(CASES, results[len(jobs):])]}


# ---------------------------------------------------------------------------------------------------------
# 5. Together
# ---------------------------------------------------------------------------------------------------------
TOGETHER = {
    "retries (3 attempts)": (RETRIES, 0),
    "cold cache": (COLD, 0),
    "late work, with reloads": (LATE, 1),
    "retries and cold cache": (USUAL, 0),
    "retries and reloads": (RETRIES, 1),
    "cold cache and reloads": (COLD, 1),
    "all three": (USUAL, 1),
    "retries, with a budget of 10%": (RETRIES.but(retry_budget=0.1), 0),
    "all three, with a budget of 10%": (USUAL.but(retry_budget=0.1), 1),
}


def _hidden_with(name: str) -> float:
    settings, reloads = TOGETHER[name]
    shock = Shock(1.0, 10.0) if settings.ttl == ALWAYS else Shock(1.0, 10.0, "both", 1.0)
    return hidden_capacity(settings, shock, _limits(name).hidden, reloads)


def _limits(name: str) -> Capacity:
    settings, reloads = TOGETHER[name]
    return capacity(settings, hit_at(settings, LOAD), pages_per_visit(reloads))


def _dominoes() -> list[dict[str, Any]]:
    """The database stops for five seconds and nothing else happens. When does each part give way?"""
    shop, crowd, watch = start(USUAL, LOAD, reloads=1)
    shop.loop.run_until(QUIET)
    strike(shop, Shock(1.0, 5.0, "database"))
    shop.loop.run_until(QUIET + 60)
    marks = [("queries wait longer than the price service does", lambda r: r["database_line"] * 0.2 / 5 > 0.8),
             ("the shop sends more attempts than pages", lambda r: r["attempts"] > 1.5 * LOAD),
             ("prices that are in the cache come too late as well", lambda r: r["price_line"] * 0.04 / 4 > 1.0),
             ("people press reload: more pages than visits", None),
             ("the cache answers less than half", lambda r: r["hit_pct"] is not None and r["hit_pct"] < 50)]
    out = []
    for what, test in marks:
        if test is None:
            at = next(n for n, s in sorted(crowd.seconds.items()) if s.pages > 1.5 * max(1, s.visits) and n >= QUIET)
        else:
            at = next(r["second"] for r in watch.rows if r["second"] >= QUIET and test(r))
        out.append({"what": what, "at_s": at + 1 - QUIET})
    return sorted(out, key=lambda d: d["at_s"])


def together() -> dict[str, Any]:
    """The hidden capacity of each loop, each pair, and all three. The factors multiply."""
    measured = spread([(_hidden_with, name) for name in TOGETHER])
    rows = []
    for (name, (settings, reloads)), m in zip(TOGETHER.items(), measured):
        both = _limits(name)
        rows.append({"loops": name, "attempts": attempts_on_average(settings), "pages": pages_per_visit(reloads),
                     "limit": both.hidden_limit, "advertised": round(both.advertised, 1), "formula": round(both.hidden, 1),
                     "measured": m})
    return {"rows": rows, "dominoes": _dominoes()}
