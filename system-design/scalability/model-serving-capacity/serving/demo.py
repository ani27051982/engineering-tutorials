"""``make examples``: compute every worked example, print its tables, and check what the README says about it.

``SEEDS=8 make examples`` does it with twice as many different crowds. The claims have to hold for them as well. They are
about the numbers that ``settings.py`` comes with. With numbers of your own the tables are still right, and some of the
claims may not hold. That is a result and no mistake.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import sys
from collections.abc import Callable, Iterable
from typing import Any

from serving.scenarios import LOAD_TEST, SCENARIOS
from serving.tables import TABLES

Data = dict[str, Any]


def _near(measured: float, formula: float, share: float) -> bool:
    return abs(measured - formula) <= share * abs(formula) + 1e-9


def _row(rows: list[Data], **wanted: Any) -> Data:
    """The one row in which all these fields have these values."""
    [found] = [r for r in rows if all(r[k] == v for k, v in wanted.items())]
    return found


def _limit(d: Data, name: str) -> Data:
    return _row(d["limits"], limit=name)


def _size(d: Data, most: int) -> float:
    return _row(d["sizes"], most=most)["useful_words_s"]


def _rule(d: Data, name: str, rate: float, what: str = "useful_pct") -> float:
    return _row(d["rows"], rule=name, rate=rate)[what]


def _choice(d: Data, kind: str, rate: float, rule: str) -> Data:
    return _row(d["rows"], kind=kind, rate=rate, rule=rule)


def _hour(d: Data, name: str) -> Data:
    return _row(d["hours"], hour=name)


def _follow(d: Data, hour: str, alarm: str) -> Data:
    return _row(d["following"], hour=hour, alarm=alarm)


def _way(d: Data, rate: float, way: str) -> Data:
    return _row(d["rows"], rate=rate, way=way)


def _shield(d: Data, name: str) -> float:
    return _row(d["rows"], shield=name)["useful_pct"]


_LARGE_RESERVES = ("the largest answer: 8,000 words", "the largest answer: 16,000 words")
_GROWING = ("more people", "longer answers")
_FITTING = ("memory, 37%", "first word, 1 s over 5 minutes", "inside, 18")

#: What the page claims, as code. ``make examples`` and a regression test ask each of them.
CLAIMS: dict[str, list[tuple[str, Callable[[Data], bool]]]] = {
    "one_request": [
        (
            "the limit gets back what was not used",
            lambda d: (
                [row["tokens_left"] for row in d["limit"][:2]] == [20_000, 20_000 - d["log"]["taken"]]
                and d["log"]["used"] == d["log"]["prompt"] + d["log"]["written"] == 962
                and abs(d["limit"][2]["tokens_left"] - d["brought_by_time"] - (20_000 - 962)) <= 1
            ),
        ),
        ("no step takes longer than 100 ms", lambda d: all(s["step_ms"] <= 100 for s in d["steps"])),
        ("the next question reads only what is new", lambda d: d["again"]["cached_tokens"] == 900),
    ],
    "front_door": [
        (
            "nobody without a good login gets an answer",
            lambda d: [r["status"] for r in d["rows"][:3]] == [401] * 3 and d["rows"][-1]["status"] == 401,
        ),
        ("headers change neither the customer nor the priority", lambda d: d["rows"][3]["logged_as"] == "mia, job"),
        (
            "the same prompt of somebody else is not cached, and is as slow as a new one",
            lambda d: [r["cached"] for r in d["rows"][8:11]] == [0, 600, 0] and d["rows"][8]["first_ms"] == d["rows"][10]["first_ms"],
        ),
    ],
    "limits": [
        ("a limit in requests does not help the others", lambda d: _limit(d, "20 requests a minute")["bot_useful_pct"] < 5),
        (
            "tokens that are reserved do",
            lambda d: (
                _limit(d, "40,000 tokens a minute, reserved")["bot_useful_pct"]
                > 90
                < _limit(d, "40,000 tokens a minute, reserved")["person_useful_pct"]
            ),
        ),
        ("tokens counted afterwards come too late", lambda d: _limit(d, "40,000 tokens a minute, counted afterwards")["bot_useful_pct"] < 50),
        ("two at a time hits a person who asks normal questions", lambda d: _limit(d, "2 at a time")["person_answered_pct"] < 65),
        (
            "a reserve of a tenth of the limit, or none, lets nearly all of the limit be used",
            lambda d: all(g["used_pct"] > 98 for g in d["guesses"] if g["taken"] not in _LARGE_RESERVES),
        ),
        (
            "a reserve that is large against the limit does not",
            lambda d: _row(d["guesses"], taken=_LARGE_RESERVES[0])["used_pct"] < 92 and _row(d["guesses"], taken=_LARGE_RESERVES[1])["used_pct"] < 60,
        ),
        (
            "without a reserve more than half a minute's worth is overdrawn",
            lambda d: d["guesses"][-1]["overdrawn"] > 0.5 * d["limit_tokens_min"] and d["guesses"][0]["overdrawn"] == 0,
        ),
    ],
    "running_batch": [
        (
            "a running batch of 32 writes ten times as much as one at a time",
            lambda d: d["ways"][4]["backlog"]["words_s"] > 10 * d["ways"][0]["backlog"]["words_s"],
        ),
        ("and more than fixed batches of the same size", lambda d: d["ways"][4]["backlog"]["words_s"] > 1.7 * d["ways"][2]["backlog"]["words_s"]),
        ("useful answers peak at a batch of 56", lambda d: max(d["sizes"], key=lambda s: s["useful_words_s"])["most"] == 56),
        ("while the words go on growing", lambda d: [s["words_s"] for s in d["sizes"]] == sorted(s["words_s"] for s in d["sizes"])),
        ("at 80 hardly anything is useful", lambda d: _size(d, 80) < 0.1 * _size(d, 56)),
        (
            "with a promise of 120 ms the peak is at a larger batch",
            lambda d: max(d["sizes"], key=lambda s: s["useful_words_s_120"])["most"] > 56,
        ),
    ],
    "long_prompts": [
        ("the pause of the others follows the formula", lambda d: all(_near(r["longest_gap_ms"], r["gap_formula_ms"], 0.02) for r in d["one"])),
        ("and so does the first word", lambda d: all(_near(r["first_word_s"], r["first_word_formula_s"], 0.02) for r in d["one"])),
        (
            "pieces alone do not help those who come after the document",
            lambda d: all(r["first_p95_s"] > 2.5 for r in d["traffic"] if r["order"] == "first"),
        ),
        ("sharing each step does", lambda d: _row(d["traffic"], order="shared", piece=500)["first_p95_s"] < 1),
        (
            "in a rush a step of 100 ms nearly doubles the answers that keep a promise of 100 ms",
            lambda d: d["budget"][5]["useful_pct"] > 1.6 * max(b["useful_pct"] for b in d["budget"][3:5]),
        ),
        (
            "and with a promise of 120 ms it changes little",
            lambda d: max(b["useful_pct_120"] for b in d["budget"][3:]) - min(b["useful_pct_120"] for b in d["budget"][3:]) < 12,
        ),
    ],
    "memory_full": [
        (
            "room for the largest answer leaves most of the memory empty",
            lambda d: _row(d["rows"], rule="wait until the largest answer fits", rate=1.2)["held_pct"] < 40,
        ),
        (
            "with nothing kept free the server puts back all the time, and answers are too slow between their words",
            lambda d: (
                _rule(d, "put back, keep 0% free", 1.2, "put_back") > 10 * _rule(d, "put back, keep 10% free", 1.2, "put_back")
                and _rule(d, "put back, keep 0% free", 1.2, "too_slow_pct") > 20 > 10 > _rule(d, "put back, keep 10% free", 1.2, "too_slow_pct")
            ),
        ),
        (
            "so fewer than half as many are useful as with 10% kept free",
            lambda d: _rule(d, "put back, keep 0% free", 1.2) < 0.5 * _rule(d, "put back, keep 10% free", 1.2),
        ),
        (
            "putting back beats waiting while there is no rush",
            lambda d: _rule(d, "put back, keep 10% free", 0.6) > 15 + _rule(d, "wait until the largest answer fits", 0.6),
        ),
    ],
    "choosing": [
        (
            "for conversations the score wins",
            lambda d: _choice(d, "talk", 4.0, "score")["lowest_pct"] > 93 > 80 > _choice(d, "talk", 4.0, "shortest queue")["highest_pct"],
        ),
        (
            "because it reads less",
            lambda d: _choice(d, "talk", 4.0, "score")["cached_pct"] > 45 > 35 > _choice(d, "talk", 4.0, "in turn")["cached_pct"],
        ),
        (
            "at 4.5 a second the others break most promises, and the score some",
            lambda d: (
                max(_choice(d, "talk", 4.5, r)["useful_pct"] for r in ("in turn", "shortest queue")) < 40 < 80
                < _choice(d, "talk", 4.5, "score")["useful_pct"] < 95
            ),
        ),
        (
            "for single questions the rules are within five points",
            lambda d: (
                max(r["useful_pct"] for r in d["rows"] if r["kind"] == "single") - min(r["useful_pct"] for r in d["rows"] if r["kind"] == "single")
                < 5
            ),
        ),
    ],
    "old_reports": [
        (
            "reports of 5 s ago cost less than five points if the router counts what it has sent",
            lambda d: _row(d["rows"], bound=4, age_s=5.0, count_own=True)["useful_pct"]
            > _row(d["rows"], bound=4, age_s=0.0, count_own=True)["useful_pct"] - 5,
        ),
        (
            "and more than ten if it does not",
            lambda d: _row(d["rows"], bound=4, age_s=5.0, count_own=False)["useful_pct"]
            < _row(d["rows"], bound=4, age_s=0.0, count_own=True)["useful_pct"] - 10,
        ),
    ],
    "new_server": [
        (
            "whoever follows only the beginning never finds the new server",
            lambda d: _row(d["rows"], rate=7.0, rule="only the beginning, no bound")["share_pct"] < 10,
        ),
        ("and loses many answers", lambda d: _row(d["rows"], rate=7.0, rule="only the beginning, no bound")["useful_pct"] < 80),
        ("the bound repairs that", lambda d: _row(d["rows"], rate=7.0, rule="only the beginning, with the bound")["useful_pct"] > 98),
    ],
    "signals": [
        ("a busy GPU says the same in a quiet hour", lambda d: all(h["fires_s"]["busy, 90%"] < 120 for h in d["hours"])),
        (
            "so an autoscaler that listens to it runs as many servers in the quiet hour",
            lambda d: _follow(d, "a quiet hour", "busy, 90%")["server_hours"] > 0.95 * _follow(d, "more people", "busy, 90%")["server_hours"],
        ),
        ("the rate never notices longer answers", lambda d: _hour(d, "longer answers")["fires_s"]["rate, 1.4"] is None),
        (
            "the limit decides: the same signal comes ten minutes sooner or later",
            lambda d: all(
                (_hour(d, h)["lead_s"][low] or 0) > 600 + (_hour(d, h)["lead_s"][high] or 0)
                for h in _GROWING
                for low, high in (("memory, 37%", "memory, 80%"), ("queue, 0.5", "queue, 2"))
            ),
        ),
        (
            "with limits that fit the load, memory, first word and requests inside leave time to start a server",
            lambda d: all(_hour(d, h)["lead_s"][s] > d["start_s"] for h in _GROWING for s in _FITTING),
        ),
        (
            "all three are silent in the quiet hour",
            lambda d: all(_hour(d, "a quiet hour")["fires_s"][s] is None for s in _FITTING),
        ),
        (
            "and an autoscaler on any of them keeps more than 98% in both hours, one with a high limit less than 93%",
            lambda d: (
                min(_follow(d, h, s)["useful_pct"] for h in _GROWING for s in _FITTING) > 98
                and max(_follow(d, h, s)["useful_pct"] for h in _GROWING for s in ("memory, 80%", "queue, 2")) < 93
            ),
        ),
        (
            "over one minute the first word gives a false alarm in the quiet hour, and that costs servers",
            lambda d: (
                _hour(d, "a quiet hour")["fires_s"]["first word, 1 s over 1 minute"] is not None
                and _follow(d, "a quiet hour", "first word, 1 s over 1 minute")["server_hours"]
                > _follow(d, "a quiet hour", "inside, 18")["server_hours"] + 0.5
            ),
        ),
    ],
    "spares": [
        (
            "with as many spare servers as the formula says, under 1% is broken",
            lambda d: all(
                _row(d["rows"], spare=d[key], death=death)["broken_pct"] < 1 for key, death in (("formula", False), ("formula_with_a_death", True))
            ),
        ),
        (
            "with one less it is more",
            lambda d: all(
                _row(d["rows"], spare=d[key] - 1, death=death)["broken_pct"] > 1
                for key, death in (("formula", False), ("formula_with_a_death", True))
            ),
        ),
        (
            "batch jobs, first come, first served, leave next to nothing to a crowd of chats",
            lambda d: _row(d["jobs"], way="batch jobs, first come, first served")["crowd_useful_pct"] < 15,
        ),
        (
            "batch jobs that give way save most of the crowd",
            lambda d: _row(d["jobs"], way="batch jobs that give way")["crowd_useful_pct"] > 85,
        ),
        (
            "a server that finishes its answers cuts none and moves none",
            lambda d: d["leaving"][2]["cut"] == d["leaving"][2]["moved"] == 0 < d["leaving"][0]["cut"],
        ),
    ],
    "server_dies": [
        (
            "the answer that moved is word for word the one that would have been",
            lambda d: d["one_answer"]["same_as_undisturbed"] and d["one_answer"]["moves"] == 1,
        ),
        ("nothing is cut any more", lambda d: all(r["cut"] == 0 for r in d["rows"] if r["way"] != "the answers end")),
        (
            "reading in short steps keeps the others writing",
            lambda d: all(r["others_pause_most_s"] <= 0.15 for r in d["rows"] if r["way"] != "go on elsewhere, each prompt read at once"),
        ),
        (
            "one at a time makes the pauses longer, and changes what later customers get by less than three points",
            lambda d: all(
                one["pause_p50_s"] > all_["pause_p50_s"] and abs(one["until_back_useful_pct"] - all_["until_back_useful_pct"]) < 3
                for one, all_ in (
                    (_way(d, rate, "in steps of 100 ms, one of them at a time per server"), _way(d, rate, "go on elsewhere, read in steps of 100 ms"))
                    for rate in (4.0, 6.0)
                )
            ),
        ),
        (
            "where three servers are enough, nearly every later answer is useful in every crowd, whatever happens to the lost ones",
            lambda d: min(r["until_back_lowest_pct"] for r in d["rows"] if r["rate"] == 4.0) > 95,
        ),
        (
            "when three servers are not enough, the smaller model saves promises",
            lambda d: (
                _way(d, 6.0, "in steps of 100 ms, and the smaller model after 1 s")["until_back_useful_pct"]
                > 10 + _way(d, 6.0, "go on elsewhere, read in steps of 100 ms")["until_back_useful_pct"]
            ),
        ),
    ],
    "flood": [
        (
            "without protection, or with a limit in requests, nobody gets anything useful",
            lambda d: _shield(d, "nothing") < 5 > _shield(d, "120 requests a minute"),
        ),
        (
            "a limit in tokens and a fair line together keep nine of ten promises",
            lambda d: _shield(d, "both") > 89 > max(_shield(d, "200,000 tokens a minute"), _shield(d, "a line that is fair between customers")),
        ),
        ("chat first helps against batch work", lambda d: _shield(d, "the flood is batch work, chat first") > 80),
    ],
    "capacity_on_paper": [
        (
            "the step is within 5% of the formula and the number of answers that are written within 10%",
            lambda d: all(_near(r["step_ms"], r["step_ms_formula"], 0.05) and _near(r["writers"], r["writers_formula"], 0.10) for r in d["averages"]),
        ),
        (
            "averages hide the tail: a place holds a third more than they say",
            lambda d: d["averages"][2]["held"] > 1.3 * d["averages"][2]["held_naive"],
        ),
        (
            "one server keeps its promises up to 70% of the formula, eight servers further",
            lambda d: d["enough"][0]["holds_to_pct"] <= 70 < 80 < d["enough"][-1]["holds_to_pct"],
        ),
    ],
    "day": [
        ("as first built: fewer than a third of the answers are useful", lambda d: d["versions"][0]["highest_pct"] < 33),
        ("all of this: more than 98% in every crowd", lambda d: d["versions"][2]["lowest_pct"] > 98),
        (
            "in the flood more than nine of ten in the usual crowd, and more than six in the worst",
            lambda d: d["versions"][2]["in_the_flood_useful_pct"] > 90 and d["versions"][2]["in_the_flood_lowest_pct"] > 60,
        ),
        (
            "the signal and two servers in reserve bring back most of what is lost as often built, and make it cheaper",
            lambda d: (
                d["steps"][3]["useful_pct"] - d["steps"][2]["useful_pct"] > 0.6 * (d["steps"][7]["useful_pct"] - d["steps"][2]["useful_pct"])
                and d["steps"][3]["dollars"] < d["steps"][2]["dollars"]
            ),
        ),
        (
            "the limit in tokens is what helps in the flood",
            lambda d: d["steps"][4]["in_the_flood_useful_pct"] > 20 + d["steps"][3]["in_the_flood_useful_pct"],
        ),
        (
            "and a useful word costs less than two thirds of what it costs as often built",
            lambda d: d["versions"][2]["dollars_a_million_useful_words"] < 0.67 * d["versions"][1]["dollars_a_million_useful_words"],
        ),
    ],
}


def _holds(claim: Callable[[Data], bool], data: Data) -> bool:
    try:
        return bool(claim(data))
    except (TypeError, ValueError):  # with other settings there may be no number to compare, or no such row
        return False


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
            good = _holds(holds, data)
            well = well and good
            write(f"[{'ok' if good else 'FAIL'}] {claim}")
        write("")
    if not well:
        write("The claims are about the numbers that settings.py comes with. With others some of them may not hold.")
    return well


def main() -> int:
    """Everything except the load test. Exit status 1 if a claim does not hold."""
    return 0 if show((n for n in SCENARIOS if n not in LOAD_TEST), lambda name: SCENARIOS[name]()) else 1


if __name__ == "__main__":
    sys.exit(main())
