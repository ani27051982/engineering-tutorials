"""Example 6: which server? In turn, the shortest queue, or a score with the cached beginning in it.

There is a router and four servers, and no gateway.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import replace
from typing import Any

from serving.engine import ModelServer
from serving.loop import Loop
from serving.router import Direct, Router
from serving.settings import LARGE, Batching, Routing
from serving.sim.lab import SEEDS, behind, between, firsts, gaps, middles, pct, spread, useful
from serving.sim.traffic import Kind, Length, settled, steady

SERVERS = 4
#: Assistants of 100 companies. Each begins with 2,000 tokens of instructions, and six of ten questions go on with a
#: conversation. The largest company sends 19% of all requests.
TALK = Kind("talk", Length(300), Length(250, most=2_000), customers=100, beginning=2_000, popular=1.0, again=0.6)
#: Only 15 companies and no conversations: every beginning fits into every server.
FEW = replace(TALK, name="few", customers=15, again=0.0)
#: Questions that have nothing in common.
SINGLE = Kind("single", Length(1_000), Length(250, most=2_000), customers=100)

RULES = {"in turn": Routing(rule="in turn"), "shortest queue": Routing(rule="shortest"), "score": Routing(),
         "only the beginning, no bound": Routing(queue_weight=0.0, memory_weight=0.0, unread=None),
         "only the beginning, with the bound": Routing(queue_weight=0.0, memory_weight=0.0)}


def fleet(routing: Routing, servers: int = SERVERS, batching: Batching = Batching()) -> tuple[Loop, Router, list[ModelServer]]:
    """A router with its servers, all empty."""
    loop = Loop()
    router = Router(loop, LARGE.name, routing)
    found = [ModelServer(loop, f"server-{n + 1}", LARGE, batching) for n in range(servers)]
    for server in found:
        router.add(server.name, Direct(server, old=routing.age > 0), LARGE)
    return loop, router, found


#: Seconds before anything is counted, and seconds that are counted. The crowd has the usual mix of new and old
#: conversations from the first second on (see :func:`~serving.sim.traffic.settled`), and the servers fill up in the first
#: part. A test compares the two halves of the second part.
WARM_UP, WINDOW = 300.0, 600.0


def _run(kind: Kind, rate: float, routing: Routing, seed: int, window: float = WINDOW) -> dict[str, Any]:
    loop, router, servers = fleet(routing)
    people = behind(loop, router, settled(kind, rate, WARM_UP + window + 100, seed))
    loop.run_until(WARM_UP)
    before = {name: [getattr(s.count, name) for s in servers] for name in ("read", "cached", "written")}
    refused = router.count["busy"]
    for server in servers:
        server.count.gaps.clear()
    loop.run_until(WARM_UP + window)
    read, cached, work = ([getattr(s.count, name) - b for s, b in zip(servers, before[name])] for name in before)
    refused, gap = router.count["busy"] - refused, gaps(servers)["gap_p50_ms"]
    loop.run_until(WARM_UP + window + 100)  # so that the last ones who are counted have an end
    asked = between(people.asked, WARM_UP, WARM_UP + window)
    return {"useful_pct": useful(asked) or 0.0, **firsts(asked), "gap_p50_ms": gap, "words_s": sum(work) / window,
            "prompt": sum(a.work.asked for a in asked) / len(asked), "cached_pct": pct(sum(cached), sum(read) + sum(cached)) or 0.0,
            "most_loaded": max(work) * len(work) / max(1, sum(work)), "refused": refused}


def _sum_up(runs: Sequence[dict[str, Any]]) -> dict[str, Any]:
    """The median of the seeds, and for the useful answers also the worst and the best one."""
    found = middles(runs, 2)
    return {**found, "lowest_pct": min(r["useful_pct"] for r in runs), "highest_pct": max(r["useful_pct"] for r in runs)}


#: What the router does under every rule, "in turn" and "shortest queue" included.
_BOUNDS = {"unread": Routing().unread, "longs": Routing().longs, "long": Routing().long, "warm_up_s": WARM_UP, "window_s": WINDOW}
#: Conversations a second in the second part. At 4.5 every rule breaks promises, and at 4 only the bad ones do.
OLD_RATE = 4.0


def choosing() -> dict[str, Any]:
    """Example 6: five rules, for conversations with long common beginnings and for single questions."""
    three = list(RULES)[:3]
    cases = [(kind, rate, rule) for kind, rate, rules in ((TALK, 4.0, RULES), (TALK, 4.5, three), (SINGLE, 6.0, three)) for rule in rules]
    found = iter(spread([(_run, kind, rate, RULES[rule], seed) for kind, rate, rule in cases for seed in SEEDS]))
    rows = [{"kind": kind.name, "rate": rate, "rule": rule, **_sum_up([next(found) for _ in SEEDS])} for kind, rate, rule in cases]
    return {"servers": SERVERS, "seeds": len(SEEDS), **_BOUNDS, "rows": rows}


def old_reports() -> dict[str, Any]:
    """Example 6, second part: the router knows only what the servers said a while ago."""
    ways = [(age, own) for age in (0.0, 1.0, 5.0) for own in ((True,) if not age else (False, True))]
    cases = [(bound, age, own) for bound in (None, 4) for age, own in ways]
    found = iter(spread([(_run, TALK, OLD_RATE, Routing(age=age, count_own=own, unread=bound), seed)
                         for bound, age, own in cases for seed in SEEDS]))
    rows = [{"bound": bound, "age_s": age, "count_own": own, **_sum_up([next(found) for _ in SEEDS])} for bound, age, own in cases]
    return {"servers": SERVERS, "seeds": len(SEEDS), "rate": OLD_RATE, "rows": rows}


def _newcomer(kind: Kind, rate: float, routing: Routing, seed: int) -> dict[str, Any]:
    loop, router, servers = fleet(routing, SERVERS - 1)
    people = behind(loop, router, steady(kind, rate, 560.0, seed))
    loop.run_until(200.0)
    late = ModelServer(loop, "server-4", LARGE, Batching())
    router.add(late.name, Direct(late, old=False), LARGE)
    router.count["before"] = sum(e.sent for e in router.entries.values())
    loop.run_until(560.0)
    asked = between(people.asked, 200, 500)
    sent = sum(e.sent for e in router.entries.values()) - router.count["before"]
    return {"useful_pct": useful(asked) or 0.0, **firsts(asked), "share_pct": pct(router.entries[late.name].sent, sent) or 0.0,
            "refused": router.count["busy"]}


def new_server() -> dict[str, Any]:
    """Example 6, third part: three servers know everybody's beginnings. A fourth one comes, and knows nothing."""
    rules, rates = [name for name in RULES if name != "in turn"], (4.5, 7.0)
    found = iter(spread([(_newcomer, FEW, rate, RULES[name], seed) for rate in rates for name in rules for seed in SEEDS]))
    return {"seeds": len(SEEDS), "fair_pct": 25.0,
            "rows": [{"rate": rate, "rule": name, **_sum_up([next(found) for _ in SEEDS])} for rate in rates for name in rules]}
