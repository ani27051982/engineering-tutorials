"""Example 2: what should be limited? Requests, tokens, or what is running now?

One server, four customers, and each sends 20 requests a minute. One request of the last one costs a hundred times as
much as one of the first. The router is as simple as it can be (first come, first served), so that only the limit helps.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable, Iterator
from dataclasses import replace
from typing import Any

from serving.gateway import Gateway
from serving.prompts import Drawn
from serving.settings import MINUTE, Batching, Limits, Routing, Scaling, Settings
from serving.sim.lab import SEEDS, between, crowd, firsts, middles, pct, spread, useful
from serving.sim.traffic import CHAT, Kind, Length, steady
from serving.system import System
from serving.work import Work

BOT = Kind("bot", Length(100, 0), Length(50, 0), customers=2)
PERSON = Kind("person", Length(1_000, 0), Length(250, 0), customers=1)
#: 13,500 tokens of prompt and 1,500 words: 15,000 tokens. The bot needs 150.
REPORT = (13_500, 1_500)

NONE = Limits(tokens=None, running=None)
LIMITS = {"none": NONE, "20 requests a minute": replace(NONE, requests=20),
          "40,000 tokens a minute, counted afterwards": replace(NONE, tokens=40_000, charge="after"),
          "40,000 tokens a minute, reserved": replace(NONE, tokens=40_000), "4 at a time": replace(NONE, running=4),
          "2 at a time": replace(NONE, running=2)}

#: As simple as it can be: first come, first served at every place, and no other protection.
_PLAIN = Settings(servers=1, limits=NONE, scaling=Scaling(signal=None), batching=Batching(piece=500, step=None, order="first"),
                  routing=Routing(rule="in turn", fair=False, unread=None, longs=None, patience=30.0))


def _reports(seconds: float) -> Iterator[tuple[float, Work]]:
    """Forty reports in the first second of every second minute: 20 requests a minute, like everybody else."""
    for n in range(int(seconds / 120)):
        for k in range(40):
            yield 120.0 * n + k / 40, Work("", "reports", Drawn(REPORT[0], REPORT[1], (n, k)), 2_000)


def _four(limits: Limits, seed: int, seconds: float = 1_200.0) -> dict[str, Any]:
    system = System(replace(_PLAIN, limits=limits))
    people = crowd(system, steady(BOT, 40 / MINUTE, seconds, seed), steady(PERSON, 20 / MINUTE, seconds, seed), _reports(seconds))
    system.loop.run_until(seconds)
    asked = between(people.asked, 120, seconds)
    found: dict[str, Any] = {}
    for name in ("bot", "person", "reports"):
        mine = [a for a in asked if a.work.customer.startswith(name)]
        done = [a for a in mine if a.end and a.end.answered]
        found[f"{name}_useful_pct"] = useful(mine) or 0.0
        found[f"{name}_answered_pct"] = pct(len(done), len(mine)) or 0.0
        found[f"{name}_first_p95_s"] = firsts(mine)["first_p95_s"]
        found[f"{name}_tokens_min"] = sum(a.work.asked + a.end.written for a in done if a.end) / (seconds - 120) * MINUTE
    return found


#: What is taken at the door for the answer. The average answer has 250 words, and none has more than 2,000.
_TAKEN = Limits(tokens=20_000, running=None)
GUESSES = {"the largest answer: 2,000 words": (_TAKEN, 2_000),
           "the largest answer: 8,000 words": (_TAKEN, 8_000),
           "the largest answer: 16,000 words": (_TAKEN, 16_000),
           **{f"a guess of {n:,} words": (replace(_TAKEN, charge="guess", guess=n), 2_000) for n in (1_000, 500, 250)},
           "nothing, counted afterwards": (replace(_TAKEN, charge="after"), 2_000)}


def _one_customer(limits: Limits, largest: int, seed: int, seconds: float = 1_800.0) -> dict[str, float]:
    """One customer who always wants three times as much as the limit gives, on a server that has time for it. ``largest``
    is what this customer writes into every request; the answers are equally long whatever it is."""
    system = System(replace(_PLAIN, servers=2, limits=limits, batching=Batching(most=256)))
    one = replace(CHAT, customers=1, largest=largest)
    crowd(system, steady(one, 0.8, seconds, seed))
    gateway, most, lowest = system.gateway, 0.0, 0.0

    def look(gateway: Gateway = gateway) -> None:
        nonlocal most, lowest
        system.loop.after(1.0, look)
        now = gateway.limiter.look("chat-0", system.loop.now)
        most, lowest = max(most, now["running"] or 0), min(lowest, now["tokens_left"] or 0.0)

    look()
    system.loop.run_until(seconds)
    used = gateway.tokens["prompt"] + gateway.tokens["written"]
    # A full bucket at the beginning counts as one minute more.
    return {"used_pct": 100 * used / (20_000 * (seconds / MINUTE + 1)), "running_most": most, "overdrawn": abs(lowest),
            "refused_pct": pct(gateway.count["token_limit"], gateway.count["asked"]) or 0.0}


def limits() -> dict[str, Any]:
    """Example 2: five limits, and what a wrong guess of the answer length costs."""
    found = iter(spread([(_four, limit, seed) for limit in LIMITS.values() for seed in SEEDS]
                        + [(_one_customer, *guess, seed) for guess in GUESSES.values() for seed in SEEDS]))

    def rows(names: Iterable[str], label: str) -> list[dict[str, Any]]:
        result = []
        for name in names:
            runs = [next(found) for _ in SEEDS]
            result.append({label: name, **middles(runs)})
        return result

    return {"tokens": {"bot": 150, "person": 1_250, "reports": sum(REPORT)}, "requests_min": 20, "seeds": len(SEEDS),
            "limits": rows(LIMITS, "limit"), "guesses": rows(GUESSES, "taken"), "limit_tokens_min": 20_000}


