"""Examples 9 and 10: a server dies in the middle of its answers, and one customer sends a flood of long prompts.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import replace
from typing import Any

from serving.loop import Loop
from serving.prompts import Text
from serving.settings import LARGE, SMALL, Batching, Limits, Routing, Scaling, Settings
from serving.sim.choosing import fleet
from serving.sim.lab import SEEDS, Asked, between, crowd, firsts, middles, pct, percentile, spread, useful
from serving.sim.traffic import CHAT, Kind, Length, steady
from serving.system import System
from serving.work import End, Work

#: Nobody adds a server by itself in these examples, unless the example says so.
_STILL = Settings(limits=Limits(tokens=None, running=None), scaling=Scaling(signal=None))

# -- example 9 -------------------------------------------------------------------------------------------------
DEATH = 200.0
BACK = DEATH + LARGE.start  # a new server is ordered at once
#: Chats a second. At the first rate three of the four servers are enough, at the second one they are not.
ENOUGH, TOO_MUCH = 4.0, 6.0

#: What the router and the servers do with the answers that broke off.
WAYS: dict[str, tuple[dict[str, Any], Batching]] = {
    "the answers end": ({"moves": 0}, Batching()),
    "go on elsewhere, each prompt read at once": ({}, Batching(step=None)),
    "go on elsewhere, read in steps of 100 ms": ({}, Batching()),
    "in steps of 100 ms, one of them at a time per server": ({"rereads": 1}, Batching()),
    "in steps of 100 ms, and the smaller model after 1 s": ({"smaller_after": 1.0}, Batching()),
}


def _death(rate: float, way: str, seed: int) -> dict[str, Any]:
    routing, batching = WAYS[way]
    system = System(replace(_STILL, routing=Routing(**routing), batching=batching, small_servers=1 if "smaller_after" in routing else 0))
    people = crowd(system, steady(CHAT, rate, BACK + 10, seed))
    system.loop.run_until(DEATH)
    victim = system.fleet.here(LARGE.name, "ready")[0]
    held = len(system.router.entries[victim.name].trips)
    before = sum(s.count.read for s in system.fleet.servers())
    system.fleet.kill(victim.name)
    system.fleet.order(LARGE)
    system.loop.run_until(DEATH + 30)
    again = sum(s.count.again for s in system.fleet.servers())
    read = sum(s.count.read for s in system.fleet.servers()) - before
    system.loop.run_until(BACK + 40)
    inside = [a for a in people.asked if a.came < DEATH and (a.last is None or a.last >= DEATH)]
    pauses = system.router.pauses
    ends = [a.end for a in between(people.asked, DEATH, BACK) if a.end]
    return {"held": held, "cut": sum(a.end is not None and a.end.finish == "interrupted" for a in inside),
            "pause_p50_s": percentile(pauses, 0.5) if pauses else 0.0, "pause_most_s": max(pauses, default=0.0),
            "others_pause_most_s": max((a.end.pause for a in inside if a.end and not a.end.moves), default=0.0),
            "again_tokens": again, "again_share_pct": pct(again, read) or 0.0,
            "minute_first_p95_s": firsts(between(people.asked, DEATH, DEATH + 60))["first_p95_s"],
            "minute_useful_pct": useful(between(people.asked, DEATH, DEATH + 60)),
            "until_back_useful_pct": useful(between(people.asked, DEATH, BACK)),
            "smaller_pct": pct(sum(e.model == SMALL.name for e in ends), len(ends)) or 0.0,
            "refused_pct": pct(sum(e.finish == "busy" for e in ends), len(ends)) or 0.0}


class Reader:
    """Keeps every word of one answer, and when it came."""

    def __init__(self, loop: Loop) -> None:
        self.loop = loop
        self.said: list[str] = []
        self.at: list[float] = []
        self.end: End | None = None

    def words(self, number: int, words: Sequence[str]) -> None:
        """One word more."""
        self.said.extend(words)
        self.at.append(self.loop.now)

    def ended(self, end: End) -> None:
        """The end."""
        self.end = end


def _word_by_word() -> dict[str, Any]:
    """One answer of 60 words. Its server dies after 25 of them."""
    question = "tell me about the sea and write 60 words".split()
    undisturbed = Text("mia", question)
    expected = [undisturbed.write() for _ in range(60)]
    loop, router, servers = fleet(Routing(), 2)
    reader = Reader(loop)
    router.send(Work("r-1", "mia", Text("mia", question), 100), reader)
    while len(reader.said) < 25:
        loop.run_until(loop.now + 0.001)
    next(s for s in servers if s.batch).crash()
    loop.run_until(60.0)
    assert reader.end is not None
    steps = [b - a for a, b in zip(reader.at, reader.at[1:])]
    return {"words": len(reader.said), "died_after": 25, "same_as_undisturbed": reader.said == expected, "moves": reader.end.moves,
            "read": reader.end.read, "read_again": reader.end.again, "usual_gap_ms": round(1_000 * steps[0], 1),
            "gap_at_the_move_ms": round(1_000 * steps[24], 1), "first_words": reader.said[:3],
            "around_the_move": reader.said[23:27]}


def _rows(found: Any, names: Sequence[tuple[Any, ...]], labels: Sequence[str], seeds: Sequence[int] = SEEDS) -> list[dict[str, Any]]:
    rows = []
    for name in names:
        runs = [next(found) for _ in seeds]
        rows.append({**dict(zip(labels, name)), **middles(runs, 2)})
        if "until_back_useful_pct" in runs[0]:
            shares = [r["until_back_useful_pct"] or 0.0 for r in runs]
            rows[-1] |= {"until_back_lowest_pct": min(shares), "until_back_highest_pct": max(shares)}
    return rows


def server_dies() -> dict[str, Any]:
    """Example 9: what happens to the answers, to the others, and until the next server is there."""
    cases = [(rate, name) for rate in (ENOUGH, TOO_MUCH) for name in WAYS]
    # One bad moment decides much here, and the crowds differ more than the ways do. So there are twice as many.
    seeds = range(1, 2 * len(SEEDS) + 1)
    found = iter(spread([(_death, rate, name, seed) for rate, name in cases for seed in seeds]))
    return {"servers": 4, "seeds": len(seeds), "back_after_s": BACK - DEATH, "one_answer": _word_by_word(),
            "rows": _rows(found, cases, ("rate", "way"), seeds)}


# -- example 10 ------------------------------------------------------------------------------------------------
#: One customer sends whole books, three a second: nine seconds of reading for each second.
FLOOD = Kind("flood", Length(15_000, 0.1), Length(200), customers=1)
_NO_LINE = {"fair": False, "chat_first": False}

SHIELDS: dict[str, tuple[Limits, dict[str, Any]]] = {
    "nothing": (_STILL.limits, _NO_LINE),
    "120 requests a minute": (replace(_STILL.limits, requests=120), _NO_LINE),
    "200,000 tokens a minute": (replace(_STILL.limits, tokens=200_000), _NO_LINE),
    "a line that is fair between customers": (_STILL.limits, {"chat_first": False}),
    "both": (replace(_STILL.limits, tokens=200_000), {"chat_first": False}),
}


def _flood(limits: Limits, routing: dict[str, Any], seed: int, kind: Kind = FLOOD) -> dict[str, Any]:
    system = System(replace(_STILL, servers=3, limits=limits, routing=Routing(**routing)))
    people = crowd(system, steady(CHAT, 2.5, 400.0, seed), steady(kind, 3.0, 360.0, seed, begin=120.0))
    system.loop.run_until(400.0)

    def side(begin: float, end: float, name: str) -> list[Asked]:
        return [a for a in between(people.asked, begin, end) if a.work.customer.startswith(name)]

    before, others, flood = side(30, 120, "chat"), side(120, 360, "chat"), side(120, 360, "flood")
    done = [a for a in flood if a.end and a.end.answered]
    return {"before_useful_pct": useful(before), "useful_pct": useful(others), "first_p50_s": firsts(others)["first_p50_s"],
            "first_p95_s": firsts(others)["first_p95_s"],
            "unanswered_pct": pct(sum(not (a.end and a.end.answered) for a in others), len(others)) or 0.0,
            "flood_answered_pct": pct(len(done), len(flood)) or 0.0,
            "flood_tokens_min": sum(a.work.asked + a.end.written for a in done if a.end) / 4}


def flood() -> dict[str, Any]:
    """Example 10: what do the others see of it?"""
    jobs = replace(FLOOD, kind="job")
    cases = [(name, FLOOD, limits, routing) for name, (limits, routing) in SHIELDS.items()]
    cases += [("the flood is batch work, first come, first served", jobs, _STILL.limits, _NO_LINE),
              ("the flood is batch work, chat first", jobs, _STILL.limits, {})]
    found = iter(spread([(_flood, limits, routing, seed, kind) for _, kind, limits, routing in cases for seed in SEEDS]))
    return {"servers": 3, "seeds": len(SEEDS), "chats_s": 2.5, "flood_s": 3.0, "rows": _rows(found, [(c[0],) for c in cases], ("shield",))}
