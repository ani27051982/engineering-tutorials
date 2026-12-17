"""Example 2: turning a query log into scores, with time decay.

Suggestions are ranked by how often people searched for something, but "how
often" needs a time frame. Counting all time keeps last month's news at the
top forever; counting only today is noisy and empty at midnight. The usual
compromise is an exponentially decaying count: every period (a day here) old
counts are multiplied by a decay factor, so a search ``n`` days old weighs
``decay ** n``. With ``decay = 1/2`` the *half-life* is one day.

The aggregation is a batch job, like the hourly or daily jobs that real
systems run over their logs (MapReduce, Spark, a stream processor's windowed
counts):

1. normalise each logged query (so ``"Weather  Radar"`` counts for ``"weather radar"``);
2. count per ``(period, query)`` (a "rollup");
3. score every query as of a moment: ``sum(count_p * SCALE * num**age // den**age)``
   over its periods, where ``age`` is how many whole periods ago ``p`` was;
4. drop queries whose undecayed count in the window is below ``min_count``.

Step 4 matters more than it looks: rare queries are mostly typos, and a query
typed by one person can contain private information (a name, an address) that
must never be suggested to everyone else.

Everything is integer arithmetic. ``SCALE`` keeps precision when counts are
halved (one search 3 days old is ``1000 // 8 = 125``, not 0), and integer
scores make ties exact and the output identical on every machine. The score
does not depend on the order in which log lines arrive.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import Counter
from collections.abc import Iterable

from autocomplete.text import normalize

DAY_MS = 24 * 60 * 60 * 1_000

#: Fixed-point scale: one search in the current period is worth this many points.
SCALE = 1_000


class FrequencyAggregator:
    """Counts normalised queries per period and scores them with exponential decay."""

    def __init__(
        self,
        period_ms: int = DAY_MS,
        decay: tuple[int, int] = (1, 2),
        window_periods: int = 7,
        min_count: int = 5,
    ) -> None:
        """``decay = (num, den)`` multiplies a count by ``num/den`` per period of age.

        Only the last ``window_periods`` periods (the current one included) are
        kept; older counts would weigh almost nothing and cost memory.
        ``decay=(1, 1)`` turns decay off (a plain count over the window).
        """
        num, den = decay
        if period_ms < 1 or window_periods < 1 or min_count < 1:
            raise ValueError("period, window and min_count must be positive")
        if not 0 < num <= den:
            raise ValueError("decay must be a fraction in (0, 1]")
        self.period_ms = period_ms
        self.decay = (num, den)
        self.window_periods = window_periods
        self.min_count = min_count
        self._counts: dict[int, Counter[str]] = {}
        self.ingested = 0
        self.dropped = 0  # empty after normalisation

    def period_of(self, ts_ms: int) -> int:
        """Index of the period that contains ``ts_ms``."""
        return ts_ms // self.period_ms

    def ingest(self, entries: Iterable[tuple[int, str]]) -> None:
        """Count ``(timestamp_ms, raw query)`` log lines."""
        for ts, raw in entries:
            query = normalize(raw)
            if not query:
                self.dropped += 1
                continue
            self._counts.setdefault(self.period_of(ts), Counter())[query] += 1
            self.ingested += 1

    def record(self, ts_ms: int, raw: str) -> str | None:
        """Count one search; return its normalised form, or None if nothing is left of it."""
        before = self.ingested
        self.ingest([(ts_ms, raw)])
        return normalize(raw) if self.ingested > before else None

    def expire(self, as_of_ms: int) -> int:
        """Forget periods that left the window; return how many were dropped."""
        oldest = self.period_of(as_of_ms) - self.window_periods + 1
        old = [p for p in self._counts if p < oldest]
        for p in old:
            del self._counts[p]
        return len(old)

    def counts(self, as_of_ms: int) -> Counter[str]:
        """Plain (undecayed) counts per query inside the window ending at ``as_of_ms``."""
        total: Counter[str] = Counter()
        for p, counter in self._window(as_of_ms):
            total.update(counter)
        return total

    def history(self, query: str, as_of_ms: int) -> list[int]:
        """Searches for the (normalised) ``query`` in each period of the window, oldest first."""
        q = normalize(query)
        current = self.period_of(as_of_ms)
        return [self._counts.get(p, Counter())[q] for p in range(current - self.window_periods + 1, current + 1)]

    def scores(self, as_of_ms: int) -> dict[str, int]:
        """Decayed integer score per query, for queries with at least ``min_count`` searches."""
        num, den = self.decay
        current = self.period_of(as_of_ms)
        scores: Counter[str] = Counter()
        for p, counter in self._window(as_of_ms):
            age = current - p
            # One multiply and one floor division per (period, query): exact and
            # independent of the order the log lines arrived in.
            weight_num, weight_den = SCALE * num**age, den**age
            for query, n in counter.items():
                scores[query] += n * weight_num // weight_den
        keep = {q for q, n in self.counts(as_of_ms).items() if n >= self.min_count}
        return {q: s for q, s in sorted(scores.items()) if q in keep and s > 0}

    def _window(self, as_of_ms: int) -> list[tuple[int, Counter[str]]]:
        current = self.period_of(as_of_ms)
        oldest = current - self.window_periods + 1
        # Periods in the future (log lines stamped after as_of) are ignored, not
        # given a negative age, which would *amplify* them.
        return sorted((p, c) for p, c in self._counts.items() if oldest <= p <= current)

    def top(self, as_of_ms: int, n: int = 10) -> list[tuple[str, int]]:
        """The ``n`` highest-scoring queries, ties broken alphabetically."""
        return sorted(self.scores(as_of_ms).items(), key=lambda kv: (-kv[1], kv[0]))[:n]
