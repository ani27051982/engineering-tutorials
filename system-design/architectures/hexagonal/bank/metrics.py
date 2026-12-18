"""Observability: counters, gauges, labelled latency histograms and JSON log lines.

In a hexagonal service the most useful latency view is **per port and per
adapter**: when ``POST /transfers`` gets slow you want to see at once
whether the repository (sqlite commit), the payment gateway (the legacy
API behind the anti-corruption layer) or the notifier is the slow one. So
the histogram here takes labels (``port``, ``adapter``), and the registry
exposes both the Prometheus buckets and the exact p50/p95/p99 per label set
as a summary, which is what the tests and the load-test tables read.

* :class:`Counter` only goes up; :class:`Gauge` goes up and down or reads a
  callback at scrape time; :class:`Histogram` keeps cumulative buckets and a
  window of raw samples per label set.
* :func:`log_event` writes one JSON object per line with ``event`` and
  ``request_id`` first.

The domain core never imports this module: timing is added around the
ports by :mod:`bank.adapters.instrument` at the composition root.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import json
import logging
import math
import threading
from collections import deque
from collections.abc import Iterable, Sequence

#: Default latency buckets in seconds: 50 us to 10 s.
DEFAULT_BUCKETS: tuple[float, ...] = (
    0.00005, 0.0001, 0.00025, 0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5,
    5.0, 10.0,
)

LabelKey = tuple[tuple[str, str], ...]


def _escape(value: str) -> str:
    """Escape a label value as the exposition format requires (\\, " and newline)."""
    return value.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n")


def _labels(key: LabelKey, extra: Iterable[tuple[str, str]] = ()) -> str:
    pairs = [*key, *extra]
    if not pairs:
        return ""
    return "{" + ",".join(f'{name}="{_escape(value)}"' for name, value in pairs) + "}"


def _fmt(value: float) -> str:
    """Format a sample value: integers without a trailing .0, +Inf spelled out."""
    if math.isinf(value):
        return "+Inf" if value > 0 else "-Inf"
    if float(value).is_integer():
        return str(int(value))
    return repr(float(value))


def nearest_rank(samples: Sequence[float], q: float) -> float:
    """Exact quantile by nearest rank (0.0 when empty): the smallest x with at least q of samples <= x."""
    if not 0.0 <= q <= 1.0:
        raise ValueError("q must be in [0, 1]")
    data = sorted(samples)
    if not data:
        return 0.0
    return data[max(1, math.ceil(q * len(data))) - 1]


class _Metric:
    kind = "untyped"

    def __init__(self, name: str, help_text: str, labelnames: Sequence[str] = ()) -> None:
        self.name = name
        self.help = help_text
        self.labelnames = tuple(labelnames)
        self._lock = threading.Lock()

    def _key(self, labels: dict[str, str]) -> LabelKey:
        if set(labels) != set(self.labelnames):
            raise ValueError(f"{self.name} expects labels {self.labelnames}, got {sorted(labels)}")
        return tuple((name, str(labels[name])) for name in self.labelnames)

    def header(self, kind: str | None = None) -> list[str]:
        return [f"# HELP {self.name} {self.help}", f"# TYPE {self.name} {kind or self.kind}"]


class Counter(_Metric):
    """A value that only increases."""

    kind = "counter"

    def __init__(self, name: str, help_text: str, labelnames: Sequence[str] = (), fn=None) -> None:
        super().__init__(name, help_text, labelnames)
        self._values: dict[LabelKey, float] = {}
        self._fn = fn  # an unlabelled callback counter reads a total kept elsewhere at scrape time

    def inc(self, amount: float = 1.0, **labels: str) -> None:
        """Add ``amount`` (must not be negative)."""
        if amount < 0:
            raise ValueError("a counter cannot decrease")
        key = self._key(labels)
        with self._lock:
            self._values[key] = self._values.get(key, 0.0) + amount

    def value(self, **labels: str) -> float:
        """Current value for one label combination (0 if never incremented)."""
        if self._fn is not None:
            return float(self._fn())
        with self._lock:
            return self._values.get(self._key(labels), 0.0)

    def total(self) -> float:
        """Sum over every label combination."""
        if self._fn is not None:
            return float(self._fn())
        with self._lock:
            return sum(self._values.values())

    def expose(self) -> list[str]:
        if self._fn is not None:
            return self.header() + [f"{self.name} {_fmt(float(self._fn()))}"]
        with self._lock:
            items = sorted(self._values.items())
        if not items and not self.labelnames:
            items = [((), 0.0)]  # an unlabelled series exists from the start, at 0
        return self.header() + [f"{self.name}{_labels(k)} {_fmt(v)}" for k, v in items]


class Gauge(_Metric):
    """A value that can go up and down, or a callback read at scrape time.

    A labelled callback returns ``{label value tuple: value}``.
    """

    kind = "gauge"

    def __init__(self, name: str, help_text: str, labelnames: Sequence[str] = (), fn=None) -> None:
        super().__init__(name, help_text, labelnames)
        self._values: dict[LabelKey, float] = {}
        self._fn = fn

    def set(self, value: float, **labels: str) -> None:
        """Set the gauge."""
        with self._lock:
            self._values[self._key(labels)] = float(value)

    def _items(self) -> list[tuple[LabelKey, float]]:
        if self._fn is None:
            with self._lock:
                return sorted(self._values.items())
        result = self._fn()
        if not self.labelnames:
            return [((), float(result))]
        return sorted((tuple(zip(self.labelnames, map(str, k))), float(v)) for k, v in result.items())

    def value(self, **labels: str) -> float:
        """Current value for one label combination."""
        key = self._key(labels)
        return dict(self._items()).get(key, 0.0)

    def expose(self) -> list[str]:
        items = self._items()
        if not items and not self.labelnames:
            items = [((), 0.0)]
        return self.header() + [f"{self.name}{_labels(k)} {_fmt(v)}" for k, v in items]


class _HistState:
    __slots__ = ("counts", "sum", "count", "samples")

    def __init__(self, nbuckets: int, window: int | None) -> None:
        self.counts = [0] * (nbuckets + 1)
        self.sum = 0.0
        self.count = 0
        self.samples: deque[float] = deque(maxlen=window)


class Histogram(_Metric):
    """Latency histogram with optional labels: Prometheus buckets plus a window of raw samples.

    ``quantile`` is exact (nearest rank) over the last ``window`` samples of one
    label set, which is what tests and the deterministic load test need. The
    registry also exposes those quantiles as a ``<name>_quantile`` summary so a
    slow adapter is visible on ``/metrics`` without a query language.
    """

    kind = "histogram"

    def __init__(self, name: str, help_text: str, labelnames: Sequence[str] = (),
                 buckets: Sequence[float] = DEFAULT_BUCKETS, window: int | None = 10_000) -> None:
        super().__init__(name, help_text, labelnames)
        if list(buckets) != sorted(buckets) or not buckets:
            raise ValueError("buckets must be a non-empty increasing sequence")
        self.buckets = tuple(float(b) for b in buckets)
        self.window = window
        self._states: dict[LabelKey, _HistState] = {}

    def observe(self, value: float, **labels: str) -> None:
        """Record one observation (seconds for latency)."""
        key = self._key(labels)
        with self._lock:
            st = self._states.get(key)
            if st is None:
                st = self._states[key] = _HistState(len(self.buckets), self.window)
            st.counts[bisect.bisect_left(self.buckets, value)] += 1
            st.sum += value
            st.count += 1
            st.samples.append(value)

    def count(self, **labels: str) -> int:
        """Observations recorded for one label set."""
        with self._lock:
            st = self._states.get(self._key(labels))
            return st.count if st else 0

    def label_sets(self) -> list[dict[str, str]]:
        """Every label set observed so far, sorted."""
        with self._lock:
            return [dict(k) for k in sorted(self._states)]

    def quantile(self, q: float, **labels: str) -> float:
        """Exact quantile of the retained samples of one label set; 0.0 when empty."""
        with self._lock:
            st = self._states.get(self._key(labels))
            data = list(st.samples) if st else []
        return nearest_rank(data, q)

    def percentiles(self, **labels: str) -> dict[str, float]:
        """``{"p50": ..., "p95": ..., "p99": ...}`` for one label set."""
        return {f"p{round(q * 100)}": self.quantile(q, **labels) for q in (0.5, 0.95, 0.99)}

    def expose(self) -> list[str]:
        with self._lock:
            states = sorted((k, list(s.counts), s.sum, s.count, list(s.samples)) for k, s in self._states.items())
        lines = self.header()
        for key, counts, total, count, _ in states:
            running = 0
            for bound, n in zip([*self.buckets, math.inf], counts):
                running += n
                lines.append(f"{self.name}_bucket{_labels(key, [('le', _fmt(bound))])} {running}")
            lines.append(f"{self.name}_sum{_labels(key)} {_fmt(total)}")
            lines.append(f"{self.name}_count{_labels(key)} {count}")
        if states:
            qname = f"{self.name}_quantile"
            lines.append(f"# HELP {qname} exact p50/p95/p99 of the last {self.window} samples of {self.name}")
            lines.append(f"# TYPE {qname} gauge")
            for key, _, _, _, samples in states:
                for q in (0.5, 0.95, 0.99):
                    lines.append(f"{qname}{_labels(key, [('quantile', str(q))])} {_fmt(nearest_rank(samples, q))}")
        return lines


class Registry:
    """A named set of metrics that renders itself as Prometheus text."""

    def __init__(self) -> None:
        """Create an empty registry."""
        self._metrics: dict[str, _Metric] = {}
        self._lock = threading.Lock()

    def _add(self, metric: _Metric):
        with self._lock:
            if metric.name in self._metrics:
                raise ValueError(f"duplicate metric {metric.name}")
            self._metrics[metric.name] = metric
        return metric

    def counter(self, name: str, help_text: str, labelnames: Sequence[str] = (), fn=None) -> Counter:
        """Register and return a counter (``fn`` makes it a callback counter)."""
        return self._add(Counter(name, help_text, labelnames, fn))

    def gauge(self, name: str, help_text: str, labelnames: Sequence[str] = (), fn=None) -> Gauge:
        """Register and return a gauge (``fn`` makes it a callback gauge)."""
        return self._add(Gauge(name, help_text, labelnames, fn))

    def histogram(self, name: str, help_text: str, labelnames: Sequence[str] = (),
                  buckets: Sequence[float] = DEFAULT_BUCKETS, window: int | None = 10_000) -> Histogram:
        """Register and return a histogram."""
        return self._add(Histogram(name, help_text, labelnames, buckets, window))

    def get(self, name: str) -> _Metric:
        """Look a metric up by name."""
        with self._lock:
            return self._metrics[name]

    def expose(self) -> str:
        """The whole registry in Prometheus text format, metrics sorted by name."""
        with self._lock:
            metrics = sorted(self._metrics.values(), key=lambda m: m.name)
        return "\n".join(line for m in metrics for line in m.expose()) + "\n"


def parse_prometheus_text(text: str) -> dict[str, float]:
    """Parse exposition text into ``{"name{labels}": value}`` (for tests and the load test)."""
    out: dict[str, float] = {}
    for line in text.splitlines():
        if not line or line.startswith("#"):
            continue
        series, _, value = line.rpartition(" ")
        out[series] = float(value)
    return out


def log_event(logger: logging.Logger, event: str, request_id: str | None = None, **fields) -> str:
    """Log one structured line: a JSON object with ``event`` and ``request_id`` first.

    Returns the line so callers and tests can see exactly what was written.
    """
    record = {"event": event, "request_id": request_id}
    record.update(sorted(fields.items()))
    line = json.dumps(record, default=str)
    logger.info(line)
    return line
