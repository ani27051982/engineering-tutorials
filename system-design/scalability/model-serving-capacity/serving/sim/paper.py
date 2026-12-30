"""Example 11: how many servers? By formula first, then the simulation says how wrong that was.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from dataclasses import replace
from statistics import median
from typing import Any

from serving import formulas
from serving.settings import HOUR, LARGE, Batching, Routing
from serving.sim.choosing import fleet
from serving.sim.lab import SEEDS, Lone, behind, between, spread, useful
from serving.sim.traffic import CHAT, Kind, Length, Source, steady

WORD = 0.100  #: seconds between two words that are promised
#: The same averages, 1,000 tokens and 250 words, but not the same requests. Nothing is longer than 20,000 tokens and
#: 2,000 words. That cuts a long tail, so it is drawn from a higher mean, and has the same average again.
MIXES = {"all alike": 0.0, "usual": 0.8, "long tail": 1.3}
SHARES = (0.6, 0.7, 0.8, 0.85, 0.9, 0.95)
SIZES = (1, 2, 4, 8)
#: So many of all servers may be broken at the same moment, but never fewer than one.
LOSSES = 0.01
#: Hours in a month, for the bill.
MONTH = 730


def _kind(tail: float) -> Kind:
    return replace(CHAT, question=Length.with_average(1_000, tail, 20_000), answer=Length.with_average(250, tail, 2_000))


def sample(kind: Kind, n: int = 50_000) -> list[tuple[int, int, int]]:
    """Requests as the formulas want them: prompt, cached tokens, words of the answer."""
    source = Source(kind, 99)
    return [(w.asked, 0, min(w.largest, w.prompt.length())) for w in (source.draw(0.0) for _ in range(n))]


def _measure(tail: float, rate: float, seed: int, seconds: float = 2_000.0) -> dict[str, float]:
    """One server at a steady rate: its averages over time."""
    lone = Lone(LARGE, Batching(most=10_000, full="put back", keep_free=0.0))
    behind(lone.loop, lone, steady(_kind(tail), rate, seconds, seed))
    running, writing, held = [], [], []

    def look() -> None:
        lone.loop.after(0.5, look)
        lone.server.report()
        writing.append(len(lone.server.writing))
        running.append(len(lone.server.batch))
        held.append(lone.server.memory.held)

    lone.loop.after(200.0, look)
    lone.loop.run_until(seconds)
    count = lone.server.count
    return {"step_ms": 1_000 * count.busy / count.steps, "batch": sum(running) / len(running),
            "writers": sum(writing) / len(writing), "held": sum(held) / sum(running)}


def _enough(servers: int, rate: float, seed: int, seconds: float = 400.0) -> float:
    loop, router, _ = fleet(Routing(), servers)
    people = behind(loop, router, steady(CHAT, rate, seconds, seed))
    loop.run_until(seconds)
    return useful(between(people.asked, 60, seconds - 60)) or 0.0


def capacity_on_paper() -> dict[str, Any]:
    """Example 11: the formulas against the simulation, and the plan for one, ten and a hundred times the load."""
    mixes = {name: sample(_kind(tail)) for name, tail in MIXES.items()}
    usual = formulas.Mix.of(mixes["usual"])
    paper = formulas.capacity(LARGE, usual, WORD, Batching().most, 1 - Batching().keep_free)
    found = iter(
        spread(
            [(_measure, tail, 1.2, seed) for tail in MIXES.values() for seed in SEEDS]
            + [(_enough, n, share * paper.rate * n, seed) for n in SIZES for share in SHARES for seed in SEEDS]
        )
    )
    averages = []
    for name in MIXES:
        runs = [next(found) for _ in SEEDS]
        mix, naive = formulas.Mix.of(mixes[name]), formulas.Mix.naive(mixes[name])
        at = formulas.at_rate(LARGE, mix, 1.2)
        limits = formulas.capacity(LARGE, mix, WORD, 10_000)
        averages.append(
            {
                "mix": name,
                "prompt": round(mix.read),
                "answer": round(mix.written),
                "step_ms_formula": None if at is None else round(1_000 * at.step, 1),
                "step_ms": round(median(r["step_ms"] for r in runs), 1),
                "writers_formula": None if at is None else round(at.batch, 1),
                "writers": round(median(r["writers"] for r in runs), 1),
                "batch": round(median(r["batch"] for r in runs), 1),
                "held_naive": round(naive.held),
                "held_formula": round(mix.held),
                "held": round(median(r["held"] for r in runs)),
                "by_words": round(limits.by_words, 2),
                "by_memory": round(limits.by_memory, 2),
                "by_memory_naive": round(formulas.capacity(LARGE, naive, WORD, 10_000).by_memory, 2),
            }
        )
    enough = []
    for n in SIZES:
        by_share = {share: [next(found) for _ in SEEDS] for share in SHARES}
        good = [share for share in SHARES if min(by_share[share]) >= 95]
        enough.append(
            {
                "servers": n,
                "holds_to_pct": round(100 * max(good, default=0.0)),
                "useful_pct": {f"{round(100 * share)}": round(median(found_), 1) for share, found_ in by_share.items()},
                "lowest_pct": {f"{round(100 * share)}": min(found_) for share, found_ in by_share.items()},
            }
        )
    target = (enough[-1]["holds_to_pct"] or 100) / 100
    plans = []
    for times in (1, 10, 100):
        peak = 10.0 * times
        need = formulas.servers(peak, paper.rate, target)
        # The day that brings more than the plan. Within the last hour the load has doubled, and at the peak it goes on
        # growing like that for as long as a new server needs. And of many servers more than one is broken at a time.
        losses = max(1, math.ceil(LOSSES * need))
        spare = formulas.spare(peak / HOUR, LARGE.start, paper.rate * target, losses)
        # Or a whole zone of three goes away: then the other two have to be enough.
        zones = 3 * math.ceil(need / 2)
        plans.append(
            {
                "times": times,
                "peak_s": peak,
                "tokens_s": round(peak * (usual.read + usual.written)),
                "servers": need,
                "spare": spare,
                "losses": losses,
                "zones": zones,
                "dollars_month": round((need + spare) * LARGE.price * MONTH),
                "spare_share_pct": round(100 * spare / (need + spare), 1),
            }
        )
    return {
        "promise_ms": 100,
        "seeds": len(SEEDS),
        "averages": averages,
        "by_words": round(paper.by_words, 2),
        "by_memory": round(paper.by_memory, 2),
        "by_batch": round(paper.by_batch, 2),
        "paper": round(paper.rate, 2),
        "enough": enough,
        "target_pct": round(100 * target),
        "target_servers": SIZES[-1],
        "beyond_pct": round(100 * LARGE.start / HOUR, 1),
        "dollars_an_hour": LARGE.price,
        "plans": plans,
    }
