"""Examples 7 and 8: when to order a server that needs four minutes to start, and how many to have in reserve.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from collections.abc import Iterator, Sequence
from dataclasses import replace
from typing import Any

from serving import formulas
from serving.autoscaler import SIGNALS, Gauges
from serving.formulas import percentile
from serving.settings import HOUR, LARGE, Limits, Routing, Scaling, Settings
from serving.sim.lab import SEEDS, Asked, between, crowd, middles, spread, useful
from serving.sim.traffic import CHAT, JOB, Source, arrivals, steady
from serving.system import System
from serving.work import Work

#: The limits of single customers have no part in these examples.
OPEN = Settings(limits=Limits(tokens=None, running=None), scaling=Scaling(signal=None), servers=3)

# -- example 7 -------------------------------------------------------------------------------------------------
#: Signals and their limits, for one server. The rate is what one server does well with the usual requests, and 18 requests
#: inside is what it has then. Queue and memory have two limits each: one that is often written into such a rule, and one
#: that fits this load. The first word is looked at over one minute and over five.
ALARMS = {
    "busy, 90%": ("busy", 0.90),
    "rate, 1.4": ("rate", 1.40),
    "queue, 2": ("queue", 2.0),
    "queue, 0.5": ("queue", 0.5),
    "memory, 80%": ("memory", 0.80),
    "memory, 37%": ("memory", 0.37),
    "first word, 1 s over 1 minute": ("first over a minute", 1.0),
    "first word, 1 s over 5 minutes": ("first", 1.0),
    "inside, 18": ("inside", 18.0),
}
CURVES = (*SIGNALS, "first over a minute")
EVERY = 15.0
#: Requests a second at the beginning and at the end of the hour, and by how much answers get longer until its end.
HOURS = {"more people": (1.5, 6.0, 1.0), "longer answers": (3.0, 3.0, 3.0), "a quiet hour": (1.2, 1.2, 1.0)}


def _hour(name: str, seed: int) -> Iterator[tuple[float, Work]]:
    first, last, longer = HOURS[name]
    source = Source(CHAT, seed, lambda now: 0.5 * (1 + (2 * longer - 1) * now / HOUR) if longer > 1 else 1.0)
    return arrivals(source, lambda now: first + (last - first) * now / HOUR, max(first, last), HOUR)


def _breaks(asked: Sequence[Asked], end: float = HOUR) -> float | None:
    """When it is too late: the beginning of the first bad minute that is followed by four more bad ones. In a bad minute
    fewer than 95 of 100 people who come get a useful answer."""
    # The last minute has no answers yet.
    bad = [(share := useful(between(asked, 60.0 * n, 60.0 * n + 60))) is not None and share < 95 for n in range(int(end / 60) - 1)]
    return next((60.0 * n for n in range(len(bad) - 4) if all(bad[n : n + 5])), None)


def _signals(name: str, seed: int) -> dict[str, Any]:
    """Three servers and nobody who adds one. When does each signal reach its limit, and when is it too late?"""
    system = System(OPEN)
    people = crowd(system, _hour(name, seed))
    gauges, rows = Gauges(system.loop, system.gateway, system.router), []

    def look() -> None:
        system.loop.after(EVERY, look)
        minute = system.gateway.first_words(system.loop.now - 60.0)
        rows.append({"at": system.loop.now, **gauges.read(), "first over a minute": percentile(minute, 0.95) if minute else 0.0})

    system.loop.after(EVERY, look)
    system.loop.run_until(HOUR)
    # Twice in a row, so that one bad moment does not count.
    fires = {name: next((b["at"] for a, b in zip(rows, rows[1:]) if min(a[s], b[s]) >= limit), None) for name, (s, limit) in ALARMS.items()}
    curve = [
        {
            "minute": n * 4,
            **{s: round(sum(r[s] for r in rows[16 * n : 16 * n + 16]) / len(rows[16 * n : 16 * n + 16]), 2) for s in CURVES},
            "useful_pct": useful(between(people.asked, 240.0 * n, 240.0 * n + 240)),
        }
        for n in range(15)
    ]
    return {"fires": fires, "breaks": _breaks(people.asked), "curve": curve}


def _following(name: str, alarm: str, seed: int) -> dict[str, float]:
    """The same hour with an autoscaler that listens to one signal, wants its limit for each server, and keeps nothing in
    reserve."""
    signal, target = ALARMS[alarm]
    window = 60.0 if signal == "first over a minute" else Scaling.window
    scaling = Scaling(signal=signal.split()[0], target=target, window=window, spare=0, least=2, most=8, every=EVERY)
    system = System(replace(OPEN, scaling=scaling))
    people = crowd(system, _hour(name, seed))
    system.loop.run_until(HOUR)
    return {
        "useful_pct": useful(between(people.asked, 0, HOUR - 60)) or 0.0,
        "server_hours": system.fleet.hours(LARGE.name),
        "ordered": system.fleet.count["ordered"] - OPEN.servers,
    }


def _typical(values: Sequence[float | None], never: float) -> float | None:
    """The median, of an even number the lower one of the two in the middle. None stands for "never" and counts like
    ``never``. None if that is the median, or if there is nothing."""
    ordered = sorted(never if v is None else v for v in values)
    value = ordered[(len(ordered) - 1) // 2] if ordered else never
    return None if value == never else value


def _lead(runs: Sequence[dict[str, Any]], alarm: str) -> float | None:
    """How long before it was too late a signal came, in seconds: the median of the seeds in which it was too late once.
    None if it did not come at all."""
    late = [r for r in runs if r["breaks"] is not None]
    return _typical([None if r["fires"][alarm] is None else r["breaks"] - r["fires"][alarm] for r in late], -math.inf)


def signals() -> dict[str, Any]:
    """Example 7: six signals in three hours."""
    found = iter(
        spread(
            [(_signals, name, seed) for name in HOURS for seed in SEEDS]
            + [(_following, name, alarm, seed) for name in HOURS for alarm in ALARMS for seed in SEEDS[::2]]
        )
    )
    hours = []
    for name in HOURS:
        runs = [next(found) for _ in SEEDS]
        fires = {alarm: _typical([r["fires"][alarm] for r in runs], math.inf) for alarm in ALARMS}
        hours.append({"hour": name, "breaks_s": _typical([r["breaks"] for r in runs], math.inf), "fires_s": fires,
                      "lead_s": {alarm: _lead(runs, alarm) for alarm in ALARMS}, "curve": runs[0]["curve"]})
    follow = []
    for name in HOURS:
        for alarm in ALARMS:
            runs = [next(found) for _ in SEEDS[::2]]
            follow.append({"hour": name, "alarm": alarm, **middles(runs), "lowest_pct": min(r["useful_pct"] for r in runs)})
    return {
        "servers": OPEN.servers,
        "start_s": LARGE.start,
        "alarms": list(ALARMS),
        "seeds": len(SEEDS),
        "seeds_following": len(SEEDS[::2]),
        "hours": hours,
        "following": follow,
    }


# -- example 8 -------------------------------------------------------------------------------------------------
#: Ten minutes of growth from 2 to 8 requests a second, and then no more.
UP, FLAT, LOW, HIGH = 600.0, 200.0, 2.0, 8.0


def _reserve(spare: int, death: bool, seed: int) -> dict[str, float]:
    settings = replace(OPEN, scaling=Scaling(spare=spare, least=2, most=16), servers=2 + spare)
    system = System(settings)
    people = crowd(system, arrivals(Source(CHAT, seed), lambda now: min(HIGH, LOW + (HIGH - LOW) * now / UP), HIGH, UP + FLAT))
    if death:
        system.loop.at(UP / 2, lambda: system.fleet.kill(system.fleet.here(LARGE.name, "ready")[0].name))
    system.loop.run_until(UP + FLAT)
    return {"broken_pct": 100 - (useful(between(people.asked, 0, UP + FLAT - 30)) or 0.0), "server_hours": system.fleet.hours(LARGE.name)}


#: Six servers have time left over, and batch jobs use it. Then twice as many people come, for five minutes.
CALM, CROWD = 3.0, 6.5
FILL = {
    "no batch jobs": (0.0, Routing(), True),
    "batch jobs, first come, first served": (2.5, Routing(chat_first=False, fair=False), False),
    "batch jobs, a line that is fair between customers": (2.5, Routing(chat_first=False), False),
    "batch jobs, chat first in line": (2.5, Routing(), False),
    "batch jobs that give way": (2.5, Routing(), True),
}


def _lend(name: str, seed: int) -> dict[str, float]:
    jobs, routing, give_way = FILL[name]
    system = System(replace(OPEN, servers=6, routing=routing, batching=replace(OPEN.batching, give_way=give_way)))
    streams = [arrivals(Source(CHAT, seed), lambda now: CROWD if 300 <= now < 600 else CALM, CROWD, 700.0)]
    if jobs:
        streams.append(steady(JOB, jobs, 700.0, seed))
    people = crowd(system, *streams)
    system.loop.run_until(700.0)
    chats = [a for a in people.asked if a.work.kind == "chat"]
    done = [a.end.written + a.work.asked for a in people.asked if a.work.kind == "job" and a.end and a.end.answered]
    return {
        "calm_useful_pct": useful(between(chats, 60, 300)) or 0.0,
        "crowd_useful_pct": useful(between(chats, 300, 600)) or 0.0,
        "job_tokens_min": sum(done) / 700 * 60,
        "put_back": sum(s.count.put_back for s in system.fleet.servers()),
        "again_tokens": sum(s.count.again for s in system.fleet.servers()),
    }


RETIRE = {"cut the answers off": (False, 0), "send them on to other servers": (False, 2), "let them finish": (True, 2)}


def _shrink(drain: bool, moves: int, seed: int) -> dict[str, float]:
    """The people go home, within a quarter of an hour. How do servers leave?"""
    end = 900.0
    system = System(replace(OPEN, scaling=Scaling(spare=1, least=2, most=20, calm=60.0, drain=drain), servers=7, routing=Routing(moves=moves)))
    people = crowd(system, arrivals(Source(CHAT, seed), lambda now: HIGH - (HIGH - LOW) * now / end, HIGH, end))
    system.loop.run_until(end)
    ends = [a.end for a in people.asked if a.end]
    return {
        "retired": sum(line["what"] == "retire" for line in system.autoscaler.log),
        "cut": sum(e.finish == "interrupted" for e in ends),
        "moved": sum(e.moves > 0 and e.answered for e in ends),
        "stood_still_s": max((e.pause for e in ends if e.moves and e.answered), default=0.0),
        "useful_pct": useful(people.asked[:-100]) or 0.0,
        "server_hours": system.fleet.hours(LARGE.name),
    }


def _table(found: Iterator[Any], names: Sequence[dict[str, Any]], digits: int = 1) -> list[dict[str, Any]]:
    rows = []
    for name in names:
        runs = [next(found) for _ in SEEDS]
        rows.append({**name, **middles(runs, digits)})
    return rows


def spares() -> dict[str, Any]:
    """Example 8: how many servers in reserve, what batch jobs can do instead, and how a server leaves."""
    source = Source(CHAT, 9)
    mix = formulas.Mix.of([(w.asked, 0, min(w.largest, w.prompt.length())) for w in (source.draw(0.0) for _ in range(20_000))])
    one = 0.8 * formulas.capacity(LARGE, mix, 0.1, OPEN.batching.most).rate
    growth = (HIGH - LOW) / UP
    plain = [{"spare": n, "death": death} for death in (False, True) for n in range(4)]
    calls: list[tuple[Any, ...]] = [(_reserve, c["spare"], c["death"], seed) for c in plain for seed in SEEDS]
    calls += [(_lend, name, seed) for name in FILL for seed in SEEDS]
    calls += [(_shrink, *RETIRE[name], seed) for name in RETIRE for seed in SEEDS]
    found = iter(spread(calls))
    return {
        "growth_a_minute": round(60 * growth, 2),
        "start_s": LARGE.start,
        "dollars_an_hour": LARGE.price,
        "one_server": round(one, 2),
        "seeds": len(SEEDS),
        "formula": formulas.spare(growth, LARGE.start, one, 0),
        "formula_with_a_death": formulas.spare(growth, LARGE.start, one, 1),
        "rows": _table(found, plain),
        "jobs": _table(found, [{"way": name} for name in FILL]),
        "leaving": _table(found, [{"way": name} for name in RETIRE]),
    }
