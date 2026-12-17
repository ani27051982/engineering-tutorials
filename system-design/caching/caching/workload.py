"""Seeded, skewed key workloads for the sizing, admission and load-test examples.

Real cache traffic is skewed: a few keys get most requests. The usual model is
a Zipf distribution, where the key of popularity rank ``r`` (1 = most popular)
is requested with probability proportional to ``1 / r**s``. With ``s`` close
to 1 (typical for web objects, video views, product pages) the top 1% of keys
take roughly half of all requests.

Everything here is driven by ``random.Random(seed)``, whose Mersenne Twister
sequence is identical on every platform and Python version, so the golden
files built from these workloads are reproducible.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import itertools
import random


class ZipfKeys:
    """Draw keys ``k0 .. k{n-1}`` where ``k0`` is the most popular."""

    def __init__(self, n_keys: int, s: float = 0.99, seed: int = 1, prefix: str = "k") -> None:
        """Precompute the cumulative weights once; each draw is a binary search."""
        if n_keys <= 0:
            raise ValueError("n_keys must be positive")
        if s < 0:
            raise ValueError("s must not be negative")
        self.n_keys = n_keys
        self.s = s
        self.prefix = prefix
        self._rng = random.Random(seed)
        self._cum = list(itertools.accumulate(1.0 / (rank ** s) for rank in range(1, n_keys + 1)))
        self._total = self._cum[-1]
        self._names = [f"{prefix}{i}" for i in range(n_keys)]

    def rank(self) -> int:
        """Return a popularity rank, 0-based (0 is the hottest key)."""
        i = bisect.bisect_right(self._cum, self._rng.random() * self._total)
        return min(i, self.n_keys - 1)

    def next(self) -> str:
        """Return the next key name."""
        return self._names[self.rank()]

    def probability(self, rank: int) -> float:
        """Probability of the key with 0-based ``rank``."""
        return (1.0 / ((rank + 1) ** self.s)) / self._total

    def top_share(self, top_n: int) -> float:
        """Share of all requests that go to the ``top_n`` hottest keys."""
        top_n = max(0, min(top_n, self.n_keys))
        return self._cum[top_n - 1] / self._total if top_n else 0.0


def zipf_trace(n_requests: int, n_keys: int, s: float = 0.99, seed: int = 1) -> list[str]:
    """A list of ``n_requests`` keys drawn from :class:`ZipfKeys`."""
    keys = ZipfKeys(n_keys, s, seed)
    return [keys.next() for _ in range(n_requests)]


def with_scan(trace: list[str], at: int, length: int, prefix: str = "scan") -> list[str]:
    """Insert a one-off scan of ``length`` never-repeated keys at position ``at``.

    A scan is a batch job, a crawler or a report that touches many keys once.
    It is the classic way to flush an LRU cache: every scanned key becomes
    "most recently used" and pushes a genuinely hot key out.
    """
    scan = [f"{prefix}{i}" for i in range(length)]
    return trace[:at] + scan + trace[at:]
