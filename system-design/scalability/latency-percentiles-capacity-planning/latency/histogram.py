"""A log-linear (HDR-style) latency histogram, built from scratch, and a windowed version.

Why not keep every sample and sort? A service doing 10,000 requests a second
produces 864 million latencies a day; sorting them is 7 GB of floats per day
per series, and they cannot be added up across hosts without shipping every
sample. A histogram with a fixed set of buckets has constant memory, adds up
by adding counts, and answers any percentile to within a known relative error.

The layout (the same idea as Gil Tene's HdrHistogram, written here in a few
lines): values are integers (microseconds). With ``m`` bits of precision,

* values below ``2^m`` get one bucket each (exact);
* above that, a value ``v`` with ``b = v.bit_length()`` is shifted right by
  ``shift = b - m`` so its top ``m`` bits ``top`` (between ``2^(m-1)`` and
  ``2^m - 1``) pick one of ``2^(m-1)`` linear sub-buckets inside the
  power-of-two range ``[2^(b-1), 2^b)``.

So every power of two is cut into the same number of equal slices: linear
inside, logarithmic across, hence "log-linear". A bucket starting at
``top << shift`` is ``2^shift`` wide, so its width over its lower edge is
``1 / top <= 2 / 2^m``; reporting the bucket's midpoint is off by at most
``1 / 2^m`` of the true value. ``significant_digits=2`` picks ``m = 7``
(``2^7 = 128 >= 100``): every percentile is within 0.78% of the exact
nearest-rank sample, for 1,708 counters (13,664 bytes) from 1 us to 1 hour.

:class:`WindowedHistogram` keeps one such histogram per aligned time slot
(slot = ``floor(event_time / interval)``, the same boundaries on every host)
plus a cumulative one, so a query can ask for "the last 60 s" instead of
"since the process started".

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from array import array
from collections.abc import Iterable, Iterator

#: One hour in microseconds: the default highest trackable value.
ONE_HOUR_US = 3_600_000_000


def ms_to_us(ms: float) -> int:
    """Milliseconds (float) to whole microseconds, rounded half away from zero for positives."""
    return int(math.floor(ms * 1000 + 0.5))


def precision_bits(significant_digits: int) -> int:
    """Bits ``m`` such that ``2^m >= 10^digits`` (2 digits -> 7 bits, 3 digits -> 10 bits)."""
    if not 1 <= significant_digits <= 5:
        raise ValueError("significant_digits must be 1 to 5")
    return math.ceil(significant_digits * math.log2(10))


class LogLinearHistogram:
    """Counts of integer values (microseconds) in log-linear buckets. Not thread-safe by itself."""

    __slots__ = ("digits", "bits", "sub", "half", "highest", "counts", "total", "sum", "min", "max",
                 "_lo", "_hi", "clamped")

    def __init__(self, significant_digits: int = 2, highest: int = ONE_HOUR_US) -> None:
        """Track values from 0 to ``highest``; larger values are clamped (and counted in ``clamped``)."""
        self.digits = significant_digits
        self.bits = precision_bits(significant_digits)
        self.sub = 1 << self.bits
        self.half = self.sub >> 1
        if highest < self.sub:
            raise ValueError("highest must be at least 2^bits")
        self.highest = int(highest)
        size = self.index_of(self.highest) + 1
        self.counts = array("q", bytes(8 * size))
        self.total = 0
        self.sum = 0
        self.min: int | None = None
        self.max = 0
        self.clamped = 0
        self._lo = size  # lowest and highest non-empty index, so merges and scans skip empty space
        self._hi = -1

    # -- layout -------------------------------------------------------------
    def index_of(self, value: int) -> int:
        """Bucket index of a non-negative integer value."""
        if value < self.sub:
            return value
        shift = value.bit_length() - self.bits
        top = value >> shift
        return self.sub + (shift - 1) * self.half + (top - self.half)

    def bounds(self, index: int) -> tuple[int, int]:
        """Lowest and highest integer value that land in bucket ``index``."""
        if index < self.sub:
            return index, index
        k = index - self.sub
        shift = k // self.half + 1
        top = k % self.half + self.half
        return top << shift, ((top + 1) << shift) - 1

    @property
    def buckets(self) -> int:
        """Number of counters (fixed at construction: this is the constant memory)."""
        return len(self.counts)

    @property
    def memory_bytes(self) -> int:
        """Bytes of the counters (8 bytes each)."""
        return 8 * len(self.counts)

    @property
    def relative_error(self) -> float:
        """Worst relative error of a reported percentile against the exact nearest-rank sample."""
        return 1 / self.sub

    def same_layout(self, other: LogLinearHistogram) -> bool:
        """True when ``other`` has the same buckets (only then can the two be merged)."""
        return self.bits == other.bits and self.highest == other.highest

    # -- recording ------------------------------------------------------------
    def record(self, value: int, count: int = 1) -> bool:
        """Count ``value`` ``count`` times. Returns True if it was clamped into range."""
        if count <= 0:
            raise ValueError("count must be positive")
        value = int(value)
        clamped = False
        if value < 0:
            value, clamped = 0, True
        elif value > self.highest:
            value, clamped = self.highest, True
        i = self.index_of(value)
        self.counts[i] += count
        if i < self._lo:
            self._lo = i
        if i > self._hi:
            self._hi = i
        self.total += count
        self.sum += value * count
        if self.min is None or value < self.min:
            self.min = value
        if value > self.max:
            self.max = value
        if clamped:
            self.clamped += count
        return clamped

    def record_corrected(self, value: int, expected_interval: int) -> int:
        """Record ``value`` and the samples a stalled closed-loop generator never sent.

        HdrHistogram's correction for coordinated omission: if requests were
        meant to go out every ``expected_interval`` but one took ``value``,
        the requests that should have been sent meanwhile would have waited
        ``value - interval``, ``value - 2 x interval``, ... Returns how many
        samples were recorded (1 + the synthetic ones).
        """
        self.record(value)
        n = 1
        if expected_interval > 0:
            missing = int(value) - expected_interval
            while missing >= expected_interval:
                self.record(missing)
                missing -= expected_interval
                n += 1
        return n

    # -- combining --------------------------------------------------------------
    def merge(self, other: LogLinearHistogram) -> LogLinearHistogram:
        """Add ``other``'s counts into this histogram (the right way to combine hosts or windows)."""
        if not self.same_layout(other):
            raise ValueError("histograms with different layouts cannot be merged")
        if other.total == 0:
            return self
        mine, theirs = self.counts, other.counts
        for i in range(other._lo, other._hi + 1):
            c = theirs[i]
            if c:
                mine[i] += c
        self._lo = min(self._lo, other._lo)
        self._hi = max(self._hi, other._hi)
        self.total += other.total
        self.sum += other.sum
        self.clamped += other.clamped
        if other.min is not None and (self.min is None or other.min < self.min):
            self.min = other.min
        self.max = max(self.max, other.max)
        return self

    def subtract(self, earlier: LogLinearHistogram) -> LogLinearHistogram:
        """``self - earlier`` as a new histogram: what was recorded between two cumulative snapshots.

        Raises ``ValueError`` if any bucket went down, which means the
        process restarted in between (a counter reset); see
        :func:`delta_since`. Min and max of a difference are not known, so
        they are set from the non-empty buckets' bounds.
        """
        if not self.same_layout(earlier):
            raise ValueError("histograms with different layouts cannot be subtracted")
        out = LogLinearHistogram(self.digits, self.highest)
        for i in range(min(self._lo, earlier._lo), max(self._hi, earlier._hi) + 1):
            d = self.counts[i] - earlier.counts[i]
            if d < 0:
                raise ValueError("a bucket decreased: the source restarted (counter reset)")
            if d:
                out.counts[i] = d
                out._lo = min(out._lo, i)
                out._hi = max(out._hi, i)
                out.total += d
        if out.total:
            out.min = out.bounds(out._lo)[0]
            out.max = out.bounds(out._hi)[1]
        out.sum = self.sum - earlier.sum
        return out

    def copy(self) -> LogLinearHistogram:
        """An independent copy."""
        out = LogLinearHistogram(self.digits, self.highest)
        return out.merge(self)

    def nonzero(self) -> Iterator[tuple[int, int, int]]:
        """``(low, high, count)`` for each non-empty bucket, in increasing order."""
        for i in range(self._lo, self._hi + 1):
            c = self.counts[i]
            if c:
                lo, hi = self.bounds(i)
                yield lo, hi, c

    # -- answering ----------------------------------------------------------------
    def value_at_quantile(self, q: float) -> float:
        """Nearest-rank quantile: the midpoint of the bucket holding rank ``ceil(q x total)``.

        Clamped to the exact recorded min and max; the first and last ranks
        are the exact min and max. Returns 0.0 for an empty histogram.
        """
        if not 0.0 <= q <= 1.0:
            raise ValueError("q must be in [0, 1]")
        if self.total == 0:
            return 0.0
        rank = max(1, math.ceil(q * self.total - 1e-9))
        if rank >= self.total:
            return float(self.max)
        if rank == 1:
            return float(self.min)
        seen = 0
        counts = self.counts
        for i in range(self._lo, self._hi + 1):
            seen += counts[i]
            if seen >= rank:
                lo, hi = self.bounds(i)
                mid = (lo + hi) / 2
                return float(min(max(mid, self.min), self.max))
        return float(self.max)  # ranks never exceed total

    def percentiles(self, qs: Iterable[float] = (0.5, 0.95, 0.99, 0.999)) -> dict[str, float]:
        """``{"p50": us, "p99.9": us, ...}`` for the given quantiles."""
        return {quantile_name(q): self.value_at_quantile(q) for q in qs}

    def count_le(self, value: float) -> int:
        """Samples certainly at or below ``value``: whole buckets whose highest value is <= value.

        A bucket that straddles ``value`` is left out, so this can undercount
        by at most one bucket (under 1.6% of ``value`` wide). For SLO "good
        events" that errs on the safe side.
        """
        total = 0
        for i in range(self._lo, self._hi + 1):
            c = self.counts[i]
            if not c:
                continue
            if self.bounds(i)[1] <= value:
                total += c
            else:
                break
        return total

    def mean(self) -> float:
        """Exact mean of the recorded (clamped) values."""
        return self.sum / self.total if self.total else 0.0


def quantile_name(q: float) -> str:
    """0.5 -> "p50", 0.999 -> "p99.9", 0.9999 -> "p99.99"."""
    text = f"{q * 100:.4f}".rstrip("0").rstrip(".")
    return f"p{text}"


def delta_since(now: LogLinearHistogram, before: LogLinearHistogram) -> tuple[LogLinearHistogram, bool]:
    """What happened between two cumulative snapshots, surviving a restart.

    Prometheus treats any decrease of a cumulative counter as a reset and
    takes the new value as the increase since the reset. Returns ``(delta,
    reset_detected)``. Without this, a restart makes ``now - before``
    negative (or silently wrong when added bucket by bucket). Snapshots with
    different layouts raise ``ValueError``: that is a mistake, not a restart.
    """
    if not now.same_layout(before):
        raise ValueError("histograms with different layouts cannot be compared")
    try:
        return now.subtract(before), False
    except ValueError:
        return now.copy(), True


class WindowedHistogram:
    """A cumulative histogram plus one histogram per aligned time slot (a ring of ``slots``).

    Slot ``k`` holds the samples whose *event time* falls in
    ``[k x interval, (k + 1) x interval)``, measured from time 0 of the shared
    clock, so every host cuts time at the same boundaries and their slots
    merge cleanly. Samples older than the ring still count in the cumulative
    histogram but in no window (``late``); the caller decides what "too far
    in the future" means.
    """

    def __init__(self, interval_ms: int = 10_000, slots: int = 60, significant_digits: int = 2,
                 highest: int = ONE_HOUR_US) -> None:
        """``slots x interval_ms`` is the longest window a query can ask for."""
        if interval_ms <= 0 or slots <= 0:
            raise ValueError("interval and slots must be positive")
        self.interval_ms = interval_ms
        self.slots = slots
        self.digits = significant_digits
        self.highest = highest
        self.cumulative = LogLinearHistogram(significant_digits, highest)
        self._ring: dict[int, LogLinearHistogram] = {}
        self._newest = None  # newest slot seen

    def slot_of(self, t_ms: float) -> int:
        """Aligned slot number of a time."""
        return int(t_ms // self.interval_ms)

    def record(self, value_us: int, t_ms: float, now_ms: float) -> str:
        """Record one value at event time ``t_ms``; ``now_ms`` decides what is too old.

        Returns ``"ok"``, ``"clamped"`` or ``"late"`` (older than the ring:
        counted in the cumulative histogram only).
        """
        slot = self.slot_of(t_ms)
        oldest = self.slot_of(now_ms) - self.slots + 1
        if slot < oldest:
            self.cumulative.record(value_us)
            return "late"
        hist = self._ring.get(slot)
        if hist is None:
            hist = self._ring[slot] = LogLinearHistogram(self.digits, self.highest)
            self._prune(oldest)
        clamped = hist.record(value_us)
        self.cumulative.record(value_us)
        if self._newest is None or slot > self._newest:
            self._newest = slot
        return "clamped" if clamped else "ok"

    def _prune(self, oldest: int) -> None:
        for slot in [s for s in self._ring if s < oldest]:
            del self._ring[slot]

    def window(self, now_ms: float, window_ms: float) -> LogLinearHistogram:
        """Merge of whole slots: the current one, still filling, and those before it.

        ``ceil(window / interval)`` slots, at most the ring. With 10 s slots a
        60 s window therefore covers the last 50 to 60 s.
        """
        last = self.slot_of(now_ms)
        count = max(1, min(self.slots, math.ceil(window_ms / self.interval_ms)))
        out = LogLinearHistogram(self.digits, self.highest)
        for slot in range(last - count + 1, last + 1):
            hist = self._ring.get(slot)
            if hist is not None:
                out.merge(hist)
        return out

    def slot(self, slot: int) -> LogLinearHistogram | None:
        """One slot's histogram, if it is still in the ring."""
        return self._ring.get(slot)

    @property
    def memory_bytes(self) -> int:
        """Counters held right now (the cumulative histogram plus live slots)."""
        return self.cumulative.memory_bytes * (1 + len(self._ring))
