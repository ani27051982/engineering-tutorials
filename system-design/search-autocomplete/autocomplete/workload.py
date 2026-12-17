"""A seeded, realistic-looking query log for the examples, the golden files and the demo server.

Real query logs are skewed (a few queries are searched constantly, most
rarely), noisy (``"Weather  Radar"``, typos) and bursty (an event makes one
query spike for a day or two). This module fakes all three, deterministically:

* :data:`VOCABULARY` is ordered by popularity; query ``i`` gets weight
  ``1000 // (i + 1)`` (a Zipf-like curve);
* :data:`BURSTS` adds extra searches for a few queries on given days;
* a share of searches is typed with odd capitals and spacing, and a smaller
  share with one random typo, so normalisation and ``min_count`` have
  something to do.

Run ``python3 -m autocomplete.workload`` to print a summary.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

from autocomplete.aggregation import DAY_MS

#: Everyday searches, most popular first.
VOCABULARY = [
    "weather", "youtube", "news", "amazon", "maps", "translate", "calculator", "weather tomorrow",
    "netflix", "restaurants near me", "speed test", "stock market", "recipes", "movies", "music",
    "pizza near me", "world news", "calendar", "hotels near me", "cheap flights", "coffee near me",
    "dictionary", "spotify", "nba scores", "nfl scores", "how to tie a tie", "how to cook rice",
    "jobs near me", "python tutorial", "java tutorial", "car insurance", "dinner ideas", "dog food",
    "sunrise time", "tv shows", "zoom", "word counter", "wordle", "water bottle", "washing machine",
    "amazon prime", "apple watch", "airline tickets", "android update", "best laptops",
    "best restaurants near me", "bitcoin price", "booking flights", "chocolate cake recipe",
    "how many ounces in a cup", "iphone case", "instagram", "minecraft", "paris weather",
    "sports news", "stock price", "sushi near me", "time zones", "yoga for beginners",
    "zip codes", "quotes", "xbox games", "kindle books", "electric cars", "flight status",
    "gas prices", "graduation gifts", "lottery results", "earthquake today", "unit converter",
]

#: (query, day index, extra searches that day): events that make a query trend.
BURSTS = [
    ("world cup final", 1, 900),
    ("world cup final", 2, 300),
    ("weather radar", 6, 700),
    ("earthquake today", 5, 250),
]

DAY0_MS = 1_767_571_200_000  # 2026-01-05 00:00 UTC


def weight(rank: int) -> int:
    """Zipf-like weight of the query at popularity ``rank`` (0 = most popular)."""
    return 1_000 // (rank + 1)


def _noisy(query: str, rng: random.Random) -> str:
    """The query as a person might type it: odd capitals and spaces, sometimes a typo."""
    roll = rng.randrange(100)
    if roll < 10:
        return "  " + query.upper().replace(" ", "  ") + " "
    if roll < 15:
        return query.title()
    if roll < 17 and len(query) > 3:
        i = rng.randrange(len(query))
        return query[:i] + rng.choice("abcdefghijklmnopqrstuvwxyz") + query[i + 1:]
    return query


def query_log(seed: int = 7, days: int = 7, per_day: int = 2_000, start_ms: int = DAY0_MS) -> list[tuple[int, str]]:
    """``(timestamp_ms, raw query)`` lines for ``days`` days, sorted by time."""
    rng = random.Random(seed)
    weights = [weight(i) for i in range(len(VOCABULARY))]
    log: list[tuple[int, str]] = []
    for day in range(days):
        picks = rng.choices(VOCABULARY, weights=weights, k=per_day)
        picks += [q for q, d, n in BURSTS if d == day for _ in range(n)]
        for q in picks:
            ts = start_ms + day * DAY_MS + rng.randrange(DAY_MS)
            log.append((ts, _noisy(q, rng)))
    log.sort()
    return log


def keystrokes(query: str, max_length: int = 8) -> list[str]:
    """The prefixes a user sends while typing ``query`` (one request per keystroke, up to ``max_length``)."""
    return [query[:i] for i in range(1, min(len(query), max_length) + 1)]


def keystroke_stream(seed: int = 11, searches: int = 2_000) -> list[str]:
    """Prefixes sent by ``searches`` users typing popular queries (drawn like the log)."""
    rng = random.Random(seed)
    weights = [weight(i) for i in range(len(VOCABULARY))]
    return [p for q in rng.choices(VOCABULARY, weights=weights, k=searches) for p in keystrokes(q)]


if __name__ == "__main__":  # pragma: no cover - manual demo
    from autocomplete.aggregation import FrequencyAggregator

    log = query_log()
    agg = FrequencyAggregator()
    agg.ingest(log)
    as_of = DAY0_MS + 7 * DAY_MS - 1
    print(f"{len(log):,} log lines, {len(agg.scores(as_of))} queries kept")
    for q, s in agg.top(as_of, 10):
        print(f"{s:>10,}  {q}")
