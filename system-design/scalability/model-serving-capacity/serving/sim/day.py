"""One day with busy hours, batch work, a server that dies and a flood, for three ways to build the same thing.

The day is a time-lapse: each of its 24 hours lasts 15 minutes. So the load changes four times as fast as on a real day,
and a server still needs four minutes to start. That is harder for an autoscaler than reality. Server hours and costs are
those of the six hours that are simulated.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import replace
from statistics import median
from typing import Any

from serving.settings import LARGE, SMALL, Batching, Limits, Routing, Scaling, Settings
from serving.sim.lab import SEEDS, Asked, between, crowd, firsts, gaps, pct, spread, useful
from serving.sim.traffic import JOB, Kind, Length, Source, arrivals, steady
from serving.system import System

#: Seconds that one hour of the day lasts.
SHORT = 900.0
#: Chats a second at the beginning of each hour. In between it changes evenly.
CURVE = (0.6, 0.4, 0.3, 0.3, 0.4, 0.8, 1.6, 2.6, 3.6, 4.4, 4.8, 4.6, 4.2, 4.4, 4.8, 5.0, 4.6, 4.0, 3.4, 3.0, 2.6, 2.0, 1.4, 0.9)
CHATS = Kind("talk", Length(300), Length(250, most=2_000), customers=100, beginning=2_000, popular=1.0, again=0.5)
JOBS = 0.15
BOOKS = Kind("flood", Length(15_000, 0.1), Length(200), customers=1)
#: When the troubles come, in hours. The flood lasts a third of an hour.
DEATH, FLOOD = 10.5, 14.0

FIRST = Settings(
    limits=Limits(requests=600, tokens=None, running=None),
    scaling=Scaling(signal=None),
    servers=5,
    batching=Batching(full="wait", step=None, order="first", share=False, give_way=False),
    routing=Routing(rule="in turn", unread=None, longs=None, fair=False, chat_first=False, moves=0, patience=30.0),
)
OFTEN = replace(
    FIRST,
    batching=Batching(piece=500, step=None, order="first", give_way=False),
    servers=2,
    routing=Routing(rule="shortest", unread=None, longs=None, fair=False, moves=0, patience=30.0),
    scaling=Scaling(signal="queue", target=2.0, spare=0, least=2),
)
ALL = Settings(
    limits=Limits(tokens=250_000, running=100), servers=3, small_servers=1, routing=Routing(smaller_after=1.0), scaling=Scaling(spare=2, least=3)
)
VERSIONS = {"as first built": FIRST, "as often built": OFTEN, "all of this": ALL}
#: What is each part worth? One change after the other, each on top of those before it. Three of four crowds see these
#: days, and in their table also the days above are summed up over the same crowds.
FEWER = SEEDS[: max(1, 3 * len(SEEDS) // 4)]
_SIGNAL = replace(OFTEN, scaling=ALL.scaling, servers=ALL.servers)
_LIMIT = replace(_SIGNAL, limits=ALL.limits)
_SCORE = replace(_LIMIT, routing=replace(OFTEN.routing, rule="score"))
STEPS = {
    "as first built, and put back instead of wait, cached beginnings": replace(FIRST, batching=replace(FIRST.batching, full="put back", share=True)),
    "as often built, and requests inside as the signal, 2 in reserve": _SIGNAL,
    "that, and the limit in tokens": _LIMIT,
    "that, and the score": _SCORE,
    "that, and steps of 100 ms that short prompts share": replace(_SCORE, batching=ALL.batching),
}


def _rate(now: float) -> float:
    hour, part = divmod(now / SHORT, 1)
    a, b = CURVE[int(hour) % 24], CURVE[(int(hour) + 1) % 24]
    return a + (b - a) * part


def _live(name: str, seed: int = 1, hours: int = 24) -> dict[str, Any]:
    system, end = System({**VERSIONS, **STEPS}[name]), hours * SHORT
    people = crowd(
        system,
        arrivals(Source(CHATS, seed), _rate, max(CURVE), end),
        steady(JOB, JOBS, end, seed),
        steady(BOOKS, 2.0, min(end, (FLOOD + 1 / 3) * SHORT), seed, begin=FLOOD * SHORT),
    )
    system.loop.at(DEATH * SHORT, lambda: system.fleet.kill(system.fleet.here(LARGE.name, "ready")[0].name))
    if name.startswith("as first built"):  # somebody orders a new one by hand, after five minutes
        system.loop.at(DEATH * SHORT + 300, lambda: system.fleet.order(LARGE))
    curve: list[dict[str, Any]] = []

    def look() -> None:
        system.loop.after(SHORT / 2, look)
        curve.append(
            {
                "hour": round(system.loop.now / SHORT, 1),
                "servers": len(system.fleet.here(LARGE.name, "ready")),
                "inside": sum(system.router.load()[k] for k in ("chat", "job")),
            }
        )

    system.loop.after(SHORT / 2, look)
    system.loop.run_until(end)
    chats = [a for a in people.asked if a.work.kind == "chat" and not a.work.customer.startswith("flood")]
    jobs = [a for a in people.asked if a.work.kind == "job"]
    for row in curve:
        at = (row["hour"] - 0.5) * SHORT
        row.update(chats_s=round(_rate(at + SHORT / 2), 2), useful_pct=useful(between(chats, at, at + SHORT)))

    def words(asked: list[Asked]) -> int:
        return sum(a.end.written for a in asked if a.end is not None and a.good())

    ends = [a.end for a in chats if a.end]
    dollars = system.fleet.hours(LARGE.name) * LARGE.price + system.fleet.hours(SMALL.name) * SMALL.price
    good = words(chats) + words(jobs)
    count = [s.count for s in system.fleet.servers()]
    after = {"after_the_death": (DEATH, DEATH + 1), "in_the_flood": (FLOOD, FLOOD + 1 / 3)}
    return {
        "version": name,
        "chats": len(chats),
        "useful_pct": useful(chats),
        **firsts(chats),
        **gaps(system.fleet.servers()),
        **{f"{key}_useful_pct": useful(between(chats, a * SHORT, b * SHORT)) for key, (a, b) in after.items()},
        "unanswered_pct": pct(sum(not e.answered for e in ends), len(ends)),
        "smaller_pct": pct(sum(e.model == SMALL.name for e in ends), len(ends)),
        "jobs_in_time_pct": useful(between(jobs, 0, end - 600)),
        "words_s": round(sum(c.written for c in count) / end),
        "tokens_s": round(sum(c.written + c.read for c in count) / end),
        "cached_pct": pct(sum(c.cached for c in count), sum(c.cached + c.read for c in count)),
        "useful_words": good,
        "server_hours": round(system.fleet.hours(LARGE.name), 1),
        "small_hours": round(system.fleet.hours(SMALL.name), 1),
        "dollars": round(dollars, 2),
        "dollars_a_million_useful_words": round(dollars / good * 1e6, 2) if good else None,
        "curve": curve,
    }


def _sum_up(runs: list[dict[str, Any]]) -> dict[str, Any]:
    """The medians of all seeds, for the useful answers also the lowest and the highest, and the curve of the first seed."""
    found: dict[str, Any] = {"version": runs[0]["version"], "curve": runs[0]["curve"]}
    for key in runs[0].keys() - found.keys():
        values = [r[key] for r in runs if r[key] is not None]
        found[key] = round(median(values), 2) if values else None
        if key.endswith("useful_pct"):
            found[key.replace("useful_pct", "lowest_pct")] = min(values, default=None)
            found[key.replace("useful_pct", "highest_pct")] = max(values, default=None)
    return found


def day() -> dict[str, Any]:
    """The simulated day, with as many crowds as every other example."""
    crowds = dict.fromkeys(VERSIONS, SEEDS) | dict.fromkeys(STEPS, FEWER)
    found = iter(spread([(_live, name, seed) for name, seeds in crowds.items() for seed in seeds]))
    runs = {name: [next(found) for _ in seeds] for name, seeds in crowds.items()}
    first, often, everything = VERSIONS
    put_back, *others = STEPS
    steps = [_sum_up(runs[name][: len(FEWER)]) for name in (first, put_back, often, *others, everything)]
    return {
        "seeds": len(SEEDS),
        "seeds_steps": len(FEWER),
        "short_s": SHORT,
        "curve": CURVE,
        "jobs_s": JOBS,
        "death": DEATH,
        "flood": FLOOD,
        "tokens_min": {name: settings.limits.tokens for name, settings in VERSIONS.items()},
        "versions": [_sum_up(runs[name]) for name in VERSIONS],
        "steps": [{key: value for key, value in row.items() if key != "curve"} for row in steps],
    }
