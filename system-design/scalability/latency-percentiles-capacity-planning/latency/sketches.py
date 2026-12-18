"""Other ways to answer "what is p99?", to compare with the log-linear histogram.

* :class:`ExactQuantiles` keeps every sample and sorts: no error, memory
  grows with the number of samples, and two hosts can only be combined by
  shipping all their samples.
* :class:`DDSketch` (after Masson, Rim and Lee, "DDSketch: A Fast and
  Fully-Mergeable Quantile Sketch with Relative-Error Guarantees", VLDB 2019):
  purely logarithmic buckets ``(gamma^(i-1), gamma^i]`` with
  ``gamma = (1 + alpha) / (1 - alpha)``. Every quantile is within ``alpha``
  relative error; memory grows with the log of the value range, not with
  the sample count; mergeable by adding bins.
* :class:`PrometheusBuckets`: a handful of fixed bucket bounds (the client
  library defaults) and ``histogram_quantile``'s linear interpolation inside
  a bucket. Cheap and mergeable, but the error is as wide as the bucket that
  holds the quantile (a p99 between 250 ms and 500 ms can be reported
  anywhere in that range).

Values here are integer microseconds, like :mod:`latency.histogram`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import math
from collections.abc import Sequence

#: The Prometheus client libraries' default histogram buckets, in seconds.
PROMETHEUS_DEFAULT_BUCKETS_S: tuple[float, ...] = (
    0.005, 0.01, 0.025, 0.05, 0.075, 0.1, 0.25, 0.5, 0.75, 1.0, 2.5, 5.0, 7.5, 10.0,
)


def exact_quantile(sorted_values: Sequence[float], q: float) -> float:
    """Nearest rank on an already sorted sequence (the definition every estimate is checked against)."""
    if not sorted_values:
        return 0.0
    rank = max(1, math.ceil(q * len(sorted_values) - 1e-9))
    return float(sorted_values[rank - 1])


class ExactQuantiles:
    """Every sample, sorted on demand."""

    def __init__(self) -> None:
        """Start empty."""
        self.values: list[int] = []
        self._sorted = True

    def record(self, value: int) -> None:
        """Keep one sample."""
        if self.values and value < self.values[-1]:
            self._sorted = False
        self.values.append(int(value))

    def merge(self, other: ExactQuantiles) -> ExactQuantiles:
        """Concatenate (the only exact way to combine: ship every sample)."""
        self.values.extend(other.values)
        self._sorted = False
        return self

    def value_at_quantile(self, q: float) -> float:
        """Exact nearest-rank quantile."""
        if not self._sorted:
            self.values.sort()
            self._sorted = True
        return exact_quantile(self.values, q)

    @property
    def count(self) -> int:
        """Samples held."""
        return len(self.values)

    @property
    def memory_bytes(self) -> int:
        """8 bytes per sample (a packed array of 64-bit values)."""
        return 8 * len(self.values)


class DDSketch:
    """Relative-error quantile sketch with logarithmic bins (dense store between min and max bin)."""

    def __init__(self, alpha: float = 0.01, max_bins: int = 2048) -> None:
        """``alpha`` is the relative accuracy; beyond ``max_bins`` the lowest bins are collapsed."""
        if not 0 < alpha < 1:
            raise ValueError("alpha must be in (0, 1)")
        self.alpha = alpha
        self.gamma = (1 + alpha) / (1 - alpha)
        self._log_gamma = math.log(self.gamma)
        self.max_bins = max_bins
        self.bins: dict[int, int] = {}
        self.zero = 0  # values below 1 us
        self.count = 0
        self.collapsed = 0

    def _index(self, value: float) -> int:
        return math.ceil(math.log(value) / self._log_gamma)

    def record(self, value: int) -> None:
        """Count one value."""
        self.count += 1
        if value < 1:
            self.zero += 1
            return
        i = self._index(value)
        self.bins[i] = self.bins.get(i, 0) + 1
        if len(self.bins) > self.max_bins:
            self._collapse()

    def _collapse(self) -> None:
        """Fold the two lowest bins into one (keeps the high quantiles accurate)."""
        lowest = sorted(self.bins)[:2]
        self.bins[lowest[1]] += self.bins.pop(lowest[0])
        self.collapsed += 1

    def merge(self, other: DDSketch) -> DDSketch:
        """Add bins (requires the same ``alpha``)."""
        if other.alpha != self.alpha:
            raise ValueError("sketches with different alpha cannot be merged")
        for i, c in other.bins.items():
            self.bins[i] = self.bins.get(i, 0) + c
        self.zero += other.zero
        self.count += other.count
        while len(self.bins) > self.max_bins:
            self._collapse()
        return self

    def value_at_quantile(self, q: float) -> float:
        """Nearest-rank quantile, reported as ``2 gamma^i / (gamma + 1)`` (within alpha of the bin)."""
        if self.count == 0:
            return 0.0
        rank = max(1, math.ceil(q * self.count - 1e-9))
        seen = self.zero
        if seen >= rank:
            return 0.0
        for i in sorted(self.bins):
            seen += self.bins[i]
            if seen >= rank:
                return 2 * self.gamma ** i / (self.gamma + 1)
        return 0.0  # pragma: no cover

    @property
    def memory_bytes(self) -> int:
        """A dense array of 8-byte counters from the lowest to the highest bin, plus the index offset."""
        if not self.bins:
            return 16
        return 8 * (max(self.bins) - min(self.bins) + 1) + 16


class PrometheusBuckets:
    """Fixed cumulative buckets and ``histogram_quantile`` interpolation."""

    def __init__(self, bounds_s: Sequence[float] = PROMETHEUS_DEFAULT_BUCKETS_S) -> None:
        """Bucket upper bounds in seconds (``le``); a +Inf bucket is added."""
        self.bounds_us = [b * 1_000_000 for b in bounds_s]
        self.counts = [0] * (len(self.bounds_us) + 1)
        self.count = 0

    def record(self, value: int) -> None:
        """Count one value into the first bucket whose bound is >= it."""
        self.counts[bisect.bisect_left(self.bounds_us, value)] += 1
        self.count += 1

    def merge(self, other: PrometheusBuckets) -> PrometheusBuckets:
        """Add counts (requires the same bounds)."""
        if other.bounds_us != self.bounds_us:
            raise ValueError("different bucket bounds")
        self.counts = [a + b for a, b in zip(self.counts, other.counts)]
        self.count += other.count
        return self

    def value_at_quantile(self, q: float) -> float:
        """What PromQL's ``histogram_quantile(q, ...)`` would answer (linear inside the bucket)."""
        if self.count == 0:
            return 0.0
        rank = q * self.count
        seen = 0
        for i, c in enumerate(self.counts):
            if seen + c >= rank and c > 0:
                if i == len(self.bounds_us):  # the +Inf bucket: Prometheus returns the last finite bound
                    return self.bounds_us[-1]
                lower = 0.0 if i == 0 else self.bounds_us[i - 1]
                upper = self.bounds_us[i]
                return lower + (upper - lower) * (rank - seen) / c
            seen += c
        return self.bounds_us[-1]  # pragma: no cover

    @property
    def memory_bytes(self) -> int:
        """8 bytes per bucket including +Inf."""
        return 8 * len(self.counts)
