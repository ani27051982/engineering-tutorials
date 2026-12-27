"""The results as Markdown tables. The demo prints them, and a test compares them with the README.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable, Iterable
from typing import Any

Data = dict[str, Any]


def _table(head: list[str], rows: Iterable[Iterable[Any]]) -> list[str]:
    lines = ["| " + " | ".join(head) + " |", "|" + "---|" * len(head)]
    return lines + ["| " + " | ".join(str(cell) for cell in row) + " |" for row in rows]


def _n(value: float | None, none: str = "none") -> str:
    if value is None:
        return none
    return f"{value:,.0f}" if value == round(value) else f"{value:,}"


def _end(run: Data) -> str:
    """How an experiment ended, in a few words."""
    if run["verdict"] == "stuck":
        served = run.get("served_at_the_end_pct", 0)
        if run.get("line_at_the_end_s", 1) < 1 and served + run["refused_at_the_end_pct"] >= 99:
            return f"{served}% served, the door refuses the rest"  # nothing waits: no loop is left
        if served >= 90:
            return f"{served}% served, but the lines stay full"
        return "**stuck**" if served < 5 else f"**down**, {served}% served"
    return f"{run['seconds']} s"


def one_request(d: Data) -> list[list[str]]:
    """Example 1: where the time goes."""
    rows, attempts = [], []
    for p in d["pages"]:
        rows.append([p["when"], p["status"], f"{p['seconds']:.2f} s", len(p["attempts"]), p["queries"], f"{p['work_ms']} ms", f"{p['work_after_the_end_ms']} ms"])
        for n, a in enumerate(p["attempts"], 1):
            row = a.get("row")
            attempts.append([p["when"], n, f"{a['sent']:.2f} s", f"{a['price']['waited']:.2f} s", f"{a['price']['done']:.2f} s",
                             f"{row['done']:.2f} s" if row else "not needed", "yes" if a["in_time"] else f"no, the shop gave up at {a['gave_up']:.2f} s"])
    return [_table(["The shop is", "Status", "The page took", "Attempts", "Queries", "Work done for it", "Of that, after the customer had left"], rows),
            _table(["The shop is", "Attempt", "Sent at", "Waited for a price worker", "Looked up at", "Row came at", "In time?"], attempts)]


def front_door(d: Data) -> list[list[str]]:
    """Example 1: requests that should not get through."""
    rows = []
    for r in d["rows"]:
        answer = r["answer"]
        text = f"`{answer}`" if isinstance(answer, str) else f"{answer['customer']}, {answer['price_cents']} cents"
        if "attempts" in r:
            text += f"; the shop made {r['attempts']} attempts"
        if "retry_after" in r:
            text += f"; {r['served']} served, {r['refused']} refused, retry after {r['retry_after']} s"
        if "reached_the_database" in r:
            text += f"; {r['reached_the_database']} reached the database, {r['refused']} refused"
        rows.append([r["who"], r["what"], r["status"], text])
    return [_table(["Who", "Sends", "Status", "Answer"], rows)]


def retries(d: Data) -> list[list[str]]:
    """Example 2."""
    three = d["runs"][2]["timeline"]
    return [
        _table(["Seconds since the stop began", "Visits/s", "Attempts/s", "Prices looked up/s", "Useful pages/s", "Prices waiting"],
               [[f"{t['from']} to {t['from'] + 5}", t["visits"], t["attempts"], t["done"], t["answers"], f"{t['price_line']:,}"] for t in three[:8]]),
        _table(["Attempts allowed", "Sent, by the formula", "After a stop of 5 s", "Capacity / allowed", "Capacity / sent", "Hidden capacity, measured", "Shortest stop that is enough: formula, measured"],
               [[r["attempts"], r["sent"], _end(run), r["simple"], r["formula"], r["measured"],
                 "none" if r["smallest_stop_s"] is None else f"{r['smallest_stop_formula_s']} s, {r['smallest_stop_s']} s"] for r, run in zip(d["danger"], d["runs"])]),
        _table(["Pause before a retry, with jitter", "Sent, by the formula", "Formula", "Hidden capacity, measured", "Shortest stop that is enough"],
               [[r["pause"], r["sent"], r["formula"], r["measured"], f"{r['smallest_stop_s']} s"] for r in d["pauses"]])]


def cold_cache(d: Data) -> list[list[str]]:
    """Example 3."""
    runs = {(r["load"], r["shock"]): r for r in d["runs"]}
    shocks = list(dict.fromkeys(r["shock"] for r in d["runs"]))
    loads = list(dict.fromkeys(r["load"] for r in d["runs"]))
    slow = runs[30.0, "database stops 10 s"]["timeline"]
    return [
        _table(["Prices are kept for", "Hit ratio at that load", "Advertised: 25 / (1 - hit ratio)", "Advertised, measured", "Hidden: formula", "Hidden, measured"],
               [[f"{r['ttl_s']} s", f"{r['hit_pct']}%", r["advertised_formula"], r["advertised"], r["hidden_formula"], r["hidden"]] for r in d["ratios"]]),
        _table(["What happens", *(f"{_n(load)} pages/s" for load in loads)], [[s, *(_end(runs[load, s]) for load in loads)] for s in shocks]),
        _table(["Seconds since the stop began", "Visits/s", "Hit ratio", "Queries/s", "Queries waiting", "Useful pages/s"],
               [[f"{t['from']} to {t['from'] + 5}", t["visits"], f"{t['hit_pct']}%", t["queries"], t["database_line"], t["answers"]] for t in slow[:9]])]


def late_work(d: Data) -> list[list[str]]:
    """Example 4."""
    runs = {(r["case"], r["line"], r["load"]): r for r in d["runs"]}
    lines = list(dict.fromkeys(r["line"] for r in d["runs"]))
    loads = [r["load"] for r in d["drains"]]
    rows = [[case["case"], line, *(_end(runs[case["case"], line, load]) for load in loads)] for case in d["danger"] for line in lines]
    return [_table(["Case", "Line", *(f"{_n(load)} pages/s" for load in loads)], rows),
            _table(["Load", "Formula: (line - 100) / (100 - load)", "Measured"],
                   [[f"{_n(r['load'])} pages/s", f"{r['formula_s']} s", _end(runs["alone", "first come, first served", r["load"]])] for r in d["drains"]]),
            _table(["Case", "Hidden: formula", "Hidden, measured"], [[r["case"], r["formula"], r["measured"]] for r in d["danger"]])]


def together(d: Data) -> list[list[str]]:
    """Example 5."""
    return [_table(["Loops", "Attempts x pages for one visit", "The limit is the", "Advertised", "Hidden: formula", "Hidden, measured"],
                   [[r["loops"], f"{r['attempts']} x {_n(r['pages'])}", r["limit"], _n(r["advertised"]), r["formula"], r["measured"]] for r in d["rows"]]),
            _table(["Second", "What gives way"], [[r["at_s"], r["what"]] for r in d["dominoes"]])]


def danger_map(d: Data) -> list[list[str]]:
    """Example 6. ``!`` marks a square for which the prediction was wrong."""
    out = []
    head = ["Load", *(f"{_n(s['size'])} s" for s in d["shocks"])]
    for m in d["maps"]:
        rows = []
        for row in m["rows"]:
            cells = []
            for sq in row["squares"]:
                text = {"at once": "ok", "stuck": "**stuck**"}.get(sq["verdict"], f"{sq['seconds']} s")
                cells.append(text + (" !" if sq["verdict"] != sq["predicted"] else ""))
            rows.append([_n(row["load"]), *cells])
        out.append(_table([f"{m['loop']}: load", *head[1:]], rows))
    out.append(_table(["Loop", "Squares", "Prediction wrong", "Of these, wrong about stuck"],
                      [[m["loop"], m["squares"], m["wrong"], m["wrong_about_stuck"]] for m in d["maps"]]))
    return out


#: One order for the columns, because a golden file sorts its keys.
LOOPS = ("retries", "cold cache, all lost", "cold cache, database stopped", "late work and reloads", "all three")


def which_fix(d: Data) -> list[list[str]]:
    """Example 7."""
    loops = LOOPS
    first = _table(["Fix", *loops], [[r["fix"], *(_end(r["loops"][loop]) for loop in loops)] for r in d["rows"]])
    second = _table(["Fix", "Pages that failed", "p50", "p99", "Attempts per page", "Old prices", "Servers"],
                    [[r["fix"], f"{r['day']['failed_pct']}%", f"{r['day']['p50_ms']} ms", f"{r['day']['p99_ms']:,} ms", r["day"]["attempts_per_page"], f"{r['day']['old_pct']}%",
                      "as before" if r["day"]["price_servers"] * r["day"]["databases"] == 1 else f"price x{r['day']['price_servers']}, database x{r['day']['databases']}"]
                     for r in d["rows"]])
    return [first, second]


def early_warning(d: Data) -> list[list[str]]:
    """Example 8."""
    shown = [h for h in d["hours"] if h["hour"] in (2, 6, 9, 10, 11, 12, 15, 18, 19, 22)]
    t = d["small_test"]
    return [
        _table(["Hour", "Pages/s", "CPU", "Errors", "p99", "Hidden capacity, estimated", "After a stop of 3 s"],
               [[f"{h['hour']}:00", h["load"], f"{h['cpu_pct']}%", f"{h['error_pct']}%", f"{h['p99_ms']} ms", h["hidden"],
                 "**stuck**" if h["after_a_shock"] == "stuck" else h["after_a_shock"]] for h in shown]),
        _table(["Alarm", "First fires at", "Right (hours)", "Missed (hours)", "False (hours)"],
               [[a["alarm"], "never" if a["first"] is None else f"{a['first']}:00", a["right"], a["missed"], a["false"]] for a in d["alarms"]]),
        _table(["What is different from the settings on paper", "Estimate from the paper", "Estimate from live numbers", "Measured"],
               [[s["what"], s["on_paper"], s["live"], s["measured"]] for s in d["surprises"]]),
        _table(["Pages/s on one of ten instances", "Stopped for 2 s, it"],
               [[x["load"], "came back" if x["back"] else "**did not come back**"] for x in t["levels"]])]


def recovery_drill(d: Data) -> list[list[str]]:
    """Example 9."""
    right = d["ways"][0]
    down = lambda r: "**still down**" if r["down_s"] is None else f"{r['down_s']} s"  # noqa: E731 - used three times below
    return [
        _table(["What is done", "Down for", "Visits lost", "Times it fell back"], [[w["way"], down(w), f"{w['lost']:,}", w["falls"]] for w in d["ways"]]),
        _table(["Second", "Step", "Let in/s", "Prices waiting", "Queries waiting", "Hit ratio", "Useful pages/s"],
               [[_n(s["at_s"]), s["step"], _n(s["limit"], "no limit"), f"{s['price_line']:,}", f"{s['database_line']:,}",
                 f"{s['hit_pct']}%", s["answers"]] for s in right["steps"]]),
        _table(["Begin with (pages/s)", "Down for", "Visits lost", "Times it fell back"],
               [[_n(r["cut_to"]), down(r), f"{r['lost']:,}", r["falls"]] for r in d["how_low"]]),
        _table(["More every second (pages/s)", "Warmed first: down, lost, falls", "Not warmed: down, lost, falls"],
               [[a["pages_per_second_each_second"], f"{down(a)}, {a['lost']:,}, {a['falls']}", f"{down(b)}, {b['lost']:,}, {b['falls']}"]
                for a, b in zip([r for r in d["how_fast"] if r["warm"]], [r for r in d["how_fast"] if not r["warm"]])])]


def guard_alone(d: Data) -> list[list[str]]:
    """Example 10."""
    alive = [x for x in d["deaths"] if x["successor"]]
    alone = [x for x in d["deaths"] if not x["successor"]]
    return [
        _table(["What happens", "Guard", "Recoveries begun", "After", "Visits lost", "Down for"],
               [[s["scene"], s["guard"], s["recoveries"], "never" if s["began_after_s"] is None else f"{s['began_after_s']} s", f"{s['lost']:,}",
                 "**until the end**" if s["down_s"] is None else f"{s['down_s']} s"] for s in d["scenes"]]),
        _table(["Rounds it must see it", "Visits lost when it is stuck", "False starts on a line that drains", "Visits lost then"],
               [[p["rounds"], f"{p['true']['lost']:,}", p["false"]["recoveries"], f"{p['false']['lost']:,}"] for p in d["patience"]]),
        _table(["The first guard dies in", "Steps by guard 1, guard 2", "Term", "Finished by", "Down for", "Visits lost"],
               [["nobody dies" if x["dies_in"] is None else x["dies_in"], f"{x['steps_by']['guard-1']}, {x['steps_by']['guard-2']}", x["term"], x["finished_by"],
                 f"{x['down_s']} s", f"{x['lost']:,}"] for x in alive]
               + [[f"{x['dies_in']}, and there is no second guard", f"{x['steps_by']['guard-1']}, 0", x["term"], "nobody", "**until the end**", f"{x['lost']:,}"] for x in alone])]


def day(d: Data) -> list[list[str]]:
    """The load simulation."""
    hours = [int(h) for h in d["trouble"]]
    return [
        _table(["Version", "Useful pages", "Minutes down", "p50, p95, p99", "Attempts per page", "Queries per useful page", "Recoveries by the guard"],
               [[r["version"], f"{r['useful']:,} of {r['visits']:,}, {r['useful_pct']}%", r["down_min"], f"{r['p50_ms']}, {r['p95_ms']}, {r['p99_ms']:,} ms", r["attempts_per_page"],
                 r["queries_per_answer"], r["recoveries"]] for r in d["runs"]]),
        _table(["Version", *(f"{h}:00, {what}" for h, what in d["trouble"].items())],
               [[r["version"], *(f"{r['hours'][h]['down_min']} min" for h in hours)] for r in d["runs"]])]


def capacity_plan(d: Data) -> list[list[str]]:
    """The plan for 1x, 10x and 100x."""
    p = d["plans"]
    names = {"peak": "Pages/s at the peak", "price_workers": "Price workers", "queries_at_a_time": "Queries at a time", "queries_healthy": "Queries/s, healthy",
             "queries_cold": "Queries/s asked for when it is stuck", "advertised": "Advertised capacity", "hidden": "Hidden capacity, as usually built",
             "hidden_with_every_fix": "Hidden capacity, with every fix", "pages_inside_healthy": "Pages inside, healthy",
             "pages_inside_safe": "Pages inside, most that is safe", "products": "Products", "warm_s": "Seconds to warm 60%, databases grow in step",
             "warm_s_one_database": "Seconds to warm 60%, still one database"}
    return [_table(["", *(f"{x['times']}x" for x in p)], [[label, *(_n(x[key]) for x in p)] for key, label in names.items()]),
            _table(["Size of the shop", "Pages/s", "Fell over by itself within ten minutes"],
                   [[f"{x['size']}x", x["load"], f"{x['fell']} of {x['days']} times"] for x in d["by_itself"]])]


TABLES: dict[str, Callable[[Data], list[list[str]]]] = {
    f.__name__: f for f in (one_request, front_door, retries, cold_cache, late_work, together, danger_map, which_fix, early_warning,
                            recovery_drill, guard_alone, day, capacity_plan)}
