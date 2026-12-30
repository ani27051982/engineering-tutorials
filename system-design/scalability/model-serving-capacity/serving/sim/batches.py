"""Examples 3, 4 and 5: what happens inside one server. The batch, long prompts, and a full memory.

There is no gateway and no router here, only one server and people who ask it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import replace
from statistics import median
from typing import Any

from serving import formulas
from serving.prompts import Drawn
from serving.settings import LARGE, Batching, Promise
from serving.sim.lab import PROMISE, SEEDS, Asked, Crowd, Lone, behind, between, firsts, gaps, middles, pct, spread, useful
from serving.sim.traffic import CHAT, Kind, Length, Source, steady
from serving.work import Work

#: Short questions: 300 tokens of prompt and 250 words of answer on average, so that the memory is no part of the story.
ASK = Kind("ask", Length(300), Length(250, most=2_000), customers=50)
#: Long answers to short prompts. They come in small and grow.
STORY = Kind("story", Length(200), Length(1_200, 0.4, most=2_000), customers=50)
#: A whole document in every prompt.
DOCUMENT = Kind("document", Length(15_000, 0.2), Length(250, most=2_000), customers=5)

#: A person looks at an empty screen for so many seconds and goes away.
PATIENCE = 2.0
#: The promise of the page is 100 ms between two words. Some results hang on that, so they are judged by this one as well.
SLOWER = Promise(word=0.120)
#: The first and the last seconds of a run are not judged: the server fills up, and the last answers have no end yet.
EDGE = 100.0


def impatient(lone: Lone, *streams: Any) -> Crowd:
    """People who leave if there is no first word after :data:`PATIENCE` seconds."""

    def send(work: Work, one: Asked) -> None:
        hang_up = lone.send(work, one)
        lone.loop.after(PATIENCE, lambda: hang_up() if one.first is None else None)

    return Crowd(lone.loop, send, *streams)


# -- example 3 -------------------------------------------------------------------------------------------------
#: Every prompt is read at once here. Example 4 looks at that alone.
_WHOLE = Batching(step=None)
WAYS = {
    "one at a time": replace(_WHOLE, mode="one"),
    "fixed batches of 16": replace(_WHOLE, mode="fixed", most=16),
    "fixed batches of 32": replace(_WHOLE, mode="fixed", most=32),
    "running batch, up to 16": replace(_WHOLE, most=16),
    "running batch, up to 32": replace(_WHOLE, most=32),
}
SIZES = (4, 8, 16, 32, 48, 56, 64, 80, 128)
RUSH = 3.0


def _backlog(batching: Batching, requests: int = 200) -> dict[str, Any]:
    """Everybody is there at the beginning. How long until all have their answer?"""
    lone, source = Lone(LARGE, batching), Source(ASK, 1)
    everybody = Crowd(lone.loop, lone.send, iter([(0.0, source.draw(0.0)) for _ in range(requests)]))
    lone.loop.run_until(100_000)
    end, count = max(a.last or 0.0 for a in everybody.asked), lone.server.count
    return {"seconds": round(end), "words_s": round(count.written / end), "tokens_s": round((count.written + count.read) / end)}


def _day_by_day(batching: Batching, rate: float, seconds: float = 1_200.0) -> dict[str, Any]:
    lone = Lone(LARGE, batching)
    people = behind(lone.loop, lone, steady(ASK, rate, seconds, 1))
    lone.loop.run_until(seconds)
    asked = between(people.asked, EDGE, seconds - EDGE)
    return {"rate": rate, "useful_pct": useful(asked), **firsts(asked), **gaps([lone.server])}


def _rush(most: int, step: float | None, seed: int, seconds: float = 800.0) -> dict[str, float]:
    """More people than one server can serve, and they are impatient. What is any use?"""
    lone = Lone(LARGE, Batching(most=most, step=step))
    people = impatient(lone, steady(ASK, RUSH, seconds, seed))
    lone.loop.run_until(seconds)
    asked, count = between(people.asked, EDGE, seconds - EDGE), lone.server.count
    return {
        "useful_words_s": sum(a.end.written for a in asked if a.end and a.good()) / (seconds - 2 * EDGE),
        "useful_words_s_120": sum(a.end.written for a in asked if a.end and a.good(SLOWER)) / (seconds - 2 * EDGE),
        "words_s": sum(a.end.written for a in asked if a.end) / (seconds - 2 * EDGE),
        "step_ms": 1_000 * count.busy / count.steps,
    }


def running_batch() -> dict[str, Any]:
    """Example 3: one at a time, fixed batches, a running batch; and how large it should be."""
    rates = (0.1, 0.6, 1.5)
    found = spread(
        [(_backlog, b) for b in WAYS.values()]
        + [(_day_by_day, b, r) for b in WAYS.values() for r in rates]
        + [(_rush, most, step, seed) for step in (None, 0.1) for most in SIZES for seed in SEEDS]
    )
    backlog, days, rush = found[: len(WAYS)], found[len(WAYS) : len(WAYS) * 4], iter(found[len(WAYS) * 4 :])
    sizes: list[dict[str, Any]] = []
    limited: list[dict[str, Any]] = []
    for step, rows in ((None, sizes), (0.1, limited)):
        for most in SIZES:
            runs = [next(rush) for _ in SEEDS]
            good = [r["useful_words_s"] for r in runs]
            rows.append(
                {
                    "most": most,
                    "useful_words_s": round(median(good)),
                    "useful_words_s_120": round(median(r["useful_words_s_120"] for r in runs)),
                    "lowest": round(min(good)),
                    "highest": round(max(good)),
                    "words_s": round(median(r["words_s"] for r in runs)),
                    "step_ms": round(median(r["step_ms"] for r in runs)),
                    "alone_words_s": round(formulas.words_per_second(LARGE, most)),
                    "alone_step_ms": round(1_000 * formulas.step(LARGE, 0, most)),
                }
            )
    source = Source(ASK, 99)
    mix = formulas.Mix.of([(w.asked, 0, min(w.largest, w.prompt.length())) for w in (source.draw(0.0) for _ in range(20_000))])
    limit = formulas.capacity(LARGE, mix, 0.1, 10_000)
    return {
        "requests": 200,
        "rush": RUSH,
        "patience_s": PATIENCE,
        "seeds": len(SEEDS),
        "can_do": round(limit.by_words, 2),
        "ways": [{"way": name, "backlog": b, "steady": days[3 * n : 3 * n + 3]} for n, (name, b) in enumerate(zip(WAYS, backlog))],
        "sizes": sizes,
        "sizes_step_100ms": limited,
    }


# -- example 4 -------------------------------------------------------------------------------------------------
PIECES = (None, 2_000, 1_000, 500, 200, 100)
WRITERS, BOOK = 20, 20_000


def _one_long(piece: int | None) -> dict[str, Any]:
    """Twenty people are being answered. Then somebody sends a book."""
    lone = Lone(LARGE, Batching(piece=piece, step=None))
    behind(lone.loop, lone, iter([(0.0, Work("", "a", Drawn(100, 2_000, n), 2_000)) for n in range(WRITERS)]))
    lone.loop.run_until(5.0)
    lone.server.count.gaps.clear()
    book = Asked(lone.loop, Work("", "b", Drawn(BOOK, 200, "book"), 2_000))
    lone.send(book.work, book)
    lone.loop.run_until(60.0)
    # Every step reads a piece and writes one word for the twenty; the last one, the longest, one for the book as well.
    steps = -(-BOOK // piece) if piece else 1
    size = min(piece or BOOK, BOOK)
    return {
        "piece": piece,
        "longest_gap_ms": round(1_000 * max(lone.server.count.gaps)),
        "gap_formula_ms": round(1_000 * formulas.step(LARGE, size, WRITERS + 1)),
        "first_word_s": round(book.waited or 0.0, 2),
        "gaps": steps,
        "first_word_formula_s": round(steps * formulas.step(LARGE, 0, WRITERS) + LARGE.per_read * BOOK + LARGE.per_word, 2),
    }


def _some_long(piece: int | None, order: str, seed: int, seconds: float = 1_200.0) -> dict[str, Any]:
    lone = Lone(LARGE, Batching(piece=piece, order=order, step=None))
    chats = behind(lone.loop, lone, steady(ASK, 0.8, seconds, seed))
    books = behind(lone.loop, lone, steady(DOCUMENT, 0.05, seconds, seed))
    lone.loop.run_until(seconds)
    chat, book = (between(c.asked, EDGE, seconds - EDGE) for c in (chats, books))
    ended = [a.end for a in chat if a.end]
    first = firsts(chat)
    return {
        "useful_pct": useful(chat) or 0.0,
        "stood_still_pct": pct(sum(e.pause >= 0.5 for e in ended), len(ended)) or 0.0,
        "first_p50_s": first["first_p50_s"],
        "first_p95_s": first["first_p95_s"],
        "book_first_p50_s": firsts(book)["first_p50_s"],
    }


#: What a step may read: everything, 500 tokens, or as much as fits into 100 ms beside the words.
BUDGETS = {"everything": Batching(step=None), "500 tokens": Batching(piece=500, step=None), "what fits into 100 ms": Batching()}


def _budget(batching: Batching, rate: float, seed: int, seconds: float = 800.0) -> dict[str, Any]:
    lone = Lone(LARGE, batching)
    people = impatient(lone, steady(CHAT, rate, seconds, seed))
    lone.loop.run_until(seconds)
    asked = between(people.asked, EDGE, seconds - EDGE)
    first = [a for a in asked if a.waited is not None and a.end is not None and a.end.answered]
    return {
        "useful_pct": useful(asked) or 0.0,
        "useful_pct_120": useful(asked, SLOWER) or 0.0,
        "left_pct": pct(sum(a.first is None for a in asked), len(asked)) or 0.0,
        "too_slow_pct": pct(sum(a.pace > 0.1 for a in first), len(asked)) or 0.0,
        "first_p95_s": firsts(asked)["first_p95_s"],
        "gap_p95_ms": gaps([lone.server])["gap_p95_ms"],
        "words_s": lone.server.count.written / seconds,
    }


def long_prompts() -> dict[str, Any]:
    """Example 4: reading a long prompt at once stops everybody; reading it in pieces has a price as well."""
    ways = [(piece, order) for order in ("first", "shortest", "shared") for piece in PIECES]
    found = iter(
        spread(
            [(_one_long, p) for p in PIECES]
            + [(_some_long, *way, seed) for way in ways for seed in SEEDS]
            + [(_budget, b, rate, seed) for rate in (1.4, 2.2) for b in BUDGETS.values() for seed in SEEDS]
        )
    )
    one, rows = [next(found) for _ in PIECES], []
    for piece, order in ways:
        runs = [next(found) for _ in SEEDS]
        rows.append({"piece": piece, "order": order, **middles(runs, 2)})
    limited = []
    for rate in (1.4, 2.2):
        for name in BUDGETS:
            runs = [next(found) for _ in SEEDS]
            limited.append({"rate": rate, "reads": name, **middles(runs, 2)})
    return {
        "writers": WRITERS,
        "prompt": BOOK,
        "one": one,
        "traffic": rows,
        "budget": limited,
        "patience_s": PATIENCE,
        "seeds": len(SEEDS),
        "chats_s": 0.8,
        "documents_s": 0.05,
    }


# -- example 5 -------------------------------------------------------------------------------------------------
RULES = {
    "refuse what may not fit": Batching(full="refuse", most=256),
    "wait until the largest answer fits": Batching(full="wait", most=256),
    **{f"put back, keep {round(100 * keep)}% free": Batching(full="put back", keep_free=keep, most=256) for keep in (0.0, 0.05, 0.1, 0.2, 0.4)},
}


def _stories(batching: Batching, rate: float, seed: int, seconds: float = 1_200.0) -> dict[str, float]:
    lone, held, running = Lone(LARGE, batching), [], []

    def look() -> None:
        lone.loop.after(1.0, look)
        held.append(lone.server.report().limit - lone.server.memory.free)
        running.append(len(lone.server.batch))

    look()
    people = impatient(lone, steady(STORY, rate, seconds, seed))
    lone.loop.run_until(seconds)
    asked, count = between(people.asked, EDGE, seconds - EDGE), lone.server.count
    return {
        "useful_pct": useful(asked) or 0.0,
        "left_pct": pct(sum(a.first is None for a in asked), len(asked)) or 0.0,
        "too_slow_pct": pct(sum(a.end is not None and a.end.answered and a.pace > PROMISE.word + 1e-9 for a in asked), len(asked)) or 0.0,
        "words_s": count.written / seconds,
        "put_back": count.put_back,
        "again_pct": pct(count.again, count.written) or 0.0,
        "held_pct": 100 * sum(held) / len(held) / LARGE.memory,
        "running": sum(running) / len(running),
        "gap_p50_ms": gaps([lone.server])["gap_p50_ms"] or 0,
        "gap_p99_ms": gaps([lone.server])["gap_p99_ms"] or 0,
    }


def memory_full() -> dict[str, Any]:
    """Example 5: refuse, wait, or put somebody back; and how much room to keep."""
    rates, seeds = (0.6, 0.8, 1.2), SEEDS
    found = iter(spread([(_stories, rule, rate, seed) for rule in RULES.values() for rate in rates for seed in seeds]))
    rows = []
    for name in RULES:
        for rate in rates:
            runs = [next(found) for _ in seeds]
            rows.append({"rule": name, "rate": rate, **middles(runs)})
    return {"rows": rows, "rates": rates, "seeds": len(seeds), "memory": LARGE.memory, "largest": 2_000}
