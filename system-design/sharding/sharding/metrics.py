"""A small metrics module: counters, gauges, a latency histogram, structured logs.

It mirrors the Prometheus data model so ``GET /metrics`` can print the text
exposition format that a Prometheus server scrapes:

* :class:`Counter` only goes up (requests, errors, redirects, keys copied).
* :class:`Gauge` goes up and down (map version, keys per shard, copy cursor).
* :class:`Histogram` counts observations into cumulative ``le`` buckets (what
  Prometheus stores) and also keeps a window of the last ``window`` raw values
  so the process can report exact p50/p95/p99 itself. The window is bounded so
  a long-running server does not leak memory.

:func:`log_event` writes one JSON object per line with a ``request_id`` (the
correlation id that ties together the router's log line, the log lines of a
resharding job and the client's error report).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import logging
import math
import threading
from collections import deque
from collections.abc import Iterable, Sequence

LOG = logging.getLogger("sharding")

#: Latency buckets in seconds: 0.5 ms to 2.5 s, roughly x2.5 apart, plus one
#: at 20 ms, the latency objective: without a bucket there nobody could tell
#: from the histogram whether p99 is above it.
DEFAULT_BUCKETS = (0.0005, 0.001, 0.0025, 0.005, 0.01, 0.02, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5)


def percentile(values: Sequence[float], q: float) -> float:
    """Nearest-rank percentile of ``values`` (``q`` in 0..100); 0.0 when empty.

    Nearest rank (not interpolation) means the answer is always a value that
    was really observed, which keeps golden files stable.
    """
    if not values:
        return 0.0
    ordered = sorted(values)
    rank = max(1, math.ceil(q / 100 * len(ordered)))
    return ordered[rank - 1]


def _labels_key(labelnames: tuple[str, ...], labels: dict[str, str]) -> tuple[str, ...]:
    if set(labels) != set(labelnames):
        raise ValueError(f"expected labels {labelnames}, got {sorted(labels)}")
    return tuple(str(labels[name]) for name in labelnames)


def _fmt_labels(names: Iterable[str], values: Iterable[str]) -> str:
    pairs = [f'{n}="{_escape(v)}"' for n, v in zip(names, values)]
    return "{" + ",".join(pairs) + "}" if pairs else ""


def _escape(value: str) -> str:
    return value.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n")


def _fmt_value(value: float) -> str:
    if value == math.inf:
        return "+Inf"
    if float(value).is_integer():
        return str(int(value))
    return repr(float(value))


class Counter:
    """A monotonically increasing number per label set."""

    kind = "counter"

    def __init__(self, name: str, help_text: str, labelnames: Sequence[str] = ()) -> None:
        """Create a counter; ``labelnames`` fixes the label keys."""
        self.name, self.help, self.labelnames = name, help_text, tuple(labelnames)
        self._values: dict[tuple[str, ...], float] = {}
        self._lock = threading.Lock()

    def inc(self, amount: float = 1.0, **labels: str) -> None:
        """Add ``amount`` (must not be negative)."""
        if amount < 0:
            raise ValueError("a counter cannot go down")
        key = _labels_key(self.labelnames, labels)
        with self._lock:
            self._values[key] = self._values.get(key, 0.0) + amount

    def value(self, **labels: str) -> float:
        """Current value for one label set (0.0 if never incremented)."""
        return self._values.get(_labels_key(self.labelnames, labels), 0.0)

    def total(self) -> float:
        """Sum over every label set."""
        with self._lock:
            return sum(self._values.values())

    def samples(self) -> list[str]:
        """Prometheus text lines for this metric (without HELP/TYPE)."""
        with self._lock:
            items = sorted(self._values.items())
        return [f"{self.name}{_fmt_labels(self.labelnames, k)} {_fmt_value(v)}" for k, v in items]


class Gauge(Counter):
    """A number that can go up and down (set, inc, dec)."""

    kind = "gauge"

    def inc(self, amount: float = 1.0, **labels: str) -> None:
        """Add ``amount`` (may be negative)."""
        key = _labels_key(self.labelnames, labels)
        with self._lock:
            self._values[key] = self._values.get(key, 0.0) + amount

    def dec(self, amount: float = 1.0, **labels: str) -> None:
        """Subtract ``amount``."""
        self.inc(-amount, **labels)

    def set(self, value: float, **labels: str) -> None:
        """Replace the value."""
        key = _labels_key(self.labelnames, labels)
        with self._lock:
            self._values[key] = float(value)


class Histogram:
    """Cumulative buckets for Prometheus plus a bounded window for exact percentiles."""

    kind = "histogram"

    def __init__(
        self, name: str, help_text: str, buckets: Sequence[float] = DEFAULT_BUCKETS, window: int = 10_000
    ) -> None:
        """Create a histogram with upper bounds ``buckets`` (seconds for latency)."""
        if list(buckets) != sorted(buckets):
            raise ValueError("buckets must be increasing")
        self.name, self.help = name, help_text
        self.buckets = tuple(buckets) + (math.inf,)
        self._counts = [0] * len(self.buckets)
        self._sum = 0.0
        self._count = 0
        self._window: deque[float] = deque(maxlen=window)
        self._lock = threading.Lock()

    def observe(self, value: float) -> None:
        """Record one observation."""
        with self._lock:
            for i, bound in enumerate(self.buckets):
                if value <= bound:
                    self._counts[i] += 1
                    break
            self._sum += value
            self._count += 1
            self._window.append(value)

    @property
    def count(self) -> int:
        """Number of observations so far."""
        return self._count

    def percentile(self, q: float) -> float:
        """Exact nearest-rank percentile over the recent window."""
        with self._lock:
            values = list(self._window)
        return percentile(values, q)

    def samples(self) -> list[str]:
        """Prometheus ``_bucket``/``_sum``/``_count`` lines (buckets are cumulative)."""
        with self._lock:
            counts, total, count = list(self._counts), self._sum, self._count
        lines, running = [], 0
        for bound, n in zip(self.buckets, counts):
            running += n
            lines.append(f'{self.name}_bucket{{le="{_fmt_value(bound)}"}} {running}')
        lines.append(f"{self.name}_sum {_fmt_value(round(total, 9))}")
        lines.append(f"{self.name}_count {count}")
        return lines


class Registry:
    """Holds metrics by name and renders them all as Prometheus text."""

    def __init__(self) -> None:
        """An empty registry."""
        self._metrics: dict[str, Counter | Histogram] = {}

    def _add(self, metric):
        existing = self._metrics.get(metric.name)
        if existing is not None:
            if type(existing) is not type(metric):
                raise ValueError(f"{metric.name} already registered as {existing.kind}")
            return existing
        self._metrics[metric.name] = metric
        return metric

    def counter(self, name: str, help_text: str, labelnames: Sequence[str] = ()) -> Counter:
        """Get or create a counter."""
        return self._add(Counter(name, help_text, labelnames))

    def gauge(self, name: str, help_text: str, labelnames: Sequence[str] = ()) -> Gauge:
        """Get or create a gauge."""
        return self._add(Gauge(name, help_text, labelnames))

    def histogram(self, name: str, help_text: str, buckets: Sequence[float] = DEFAULT_BUCKETS) -> Histogram:
        """Get or create a histogram."""
        return self._add(Histogram(name, help_text, buckets))

    def get(self, name: str):
        """The metric called ``name`` (KeyError if missing)."""
        return self._metrics[name]

    def render(self) -> str:
        """The whole registry in Prometheus text exposition format 0.0.4."""
        out: list[str] = []
        for name in sorted(self._metrics):
            metric = self._metrics[name]
            out.append(f"# HELP {name} {metric.help}")
            out.append(f"# TYPE {name} {metric.kind}")
            out.extend(metric.samples())
        return "\n".join(out) + "\n"


def log_event(event: str, request_id: str | None = None, level: int = logging.INFO, **fields: object) -> str:
    """Write one structured JSON log line and return it (handy in tests).

    Keys are sorted so the same event always produces the same line.
    """
    record = {"event": event, "request_id": request_id, **fields}
    line = json.dumps(record, sort_keys=True, default=str)
    LOG.log(level, line)
    return line
