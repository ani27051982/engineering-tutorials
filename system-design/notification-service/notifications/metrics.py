"""Observability: counters, gauges, a latency histogram and structured log lines.

A notification service is judged by a few numbers: how long an OTP takes from
"accepted" to "handed to the SMS provider", how many deliveries end in each
state, how deep the queues are, and how often each provider fails. This
module keeps those numbers in a tiny registry and prints them in the
Prometheus text exposition format (version 0.0.4), so ``GET /metrics`` can be
scraped by Prometheus, VictoriaMetrics or the OpenTelemetry collector as is.

* :class:`Counter` only goes up (requests, sends, provider errors).
* :class:`Gauge` goes up and down (queue depth, dead letters, breaker state).
* :class:`Histogram` counts observations into cumulative buckets for
  Prometheus and keeps a window of raw samples so ``quantile`` can report
  exact p50/p95/p99 for tests and the load-test tables.

Counters and gauges accept ``fn``: a callback read at scrape time. It returns a
number for an unlabelled metric, or ``{(label values...): number}`` for a
labelled one (for example deliveries by status, read from the service's own
records). That keeps a single source of truth instead of two counts that can
drift apart.

:func:`log_event` writes one JSON object per line with a ``request_id`` so a
slow request can be followed from the access log to the provider call.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import json
import logging
import math
import threading
from collections import deque
from collections.abc import Callable, Iterable, Sequence

#: Default latency buckets in seconds: 100 us to 10 s.
DEFAULT_BUCKETS: tuple[float, ...] = (
    0.0001, 0.00025, 0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0,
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


class _Metric:
    kind = "untyped"

    def __init__(self, name: str, help_text: str, labelnames: Sequence[str] = (),
                 fn: Callable[[], object] | None = None) -> None:
        self.name = name
        self.help = help_text
        self.labelnames = tuple(labelnames)
        self._values: dict[LabelKey, float] = {}
        self._fn = fn
        self._lock = threading.Lock()

    def _key(self, labels: dict[str, str]) -> LabelKey:
        if set(labels) != set(self.labelnames):
            raise ValueError(f"{self.name} expects labels {self.labelnames}, got {sorted(labels)}")
        return tuple((name, str(labels[name])) for name in self.labelnames)

    def _items(self) -> list[tuple[LabelKey, float]]:
        """Every series as ``(labels, value)``, from the callback or the stored values."""
        if self._fn is not None:
            raw = self._fn()
            if not self.labelnames:
                return [((), float(raw))]
            items = []
            for values, v in raw.items():
                values = values if isinstance(values, tuple) else (values,)
                items.append((tuple(zip(self.labelnames, (str(x) for x in values))), float(v)))
            return sorted(items)
        with self._lock:
            items = sorted(self._values.items())
        if not items and not self.labelnames:
            items = [((), 0.0)]  # an unlabelled series exists from the start, at 0
        return items

    def value(self, **labels: str) -> float:
        """Current value for one label combination (0 if never set)."""
        key = self._key(labels)
        return dict(self._items()).get(key, 0.0)

    def total(self) -> float:
        """Sum over every label combination."""
        return sum(v for _, v in self._items())

    def header(self) -> list[str]:
        return [f"# HELP {self.name} {self.help}", f"# TYPE {self.name} {self.kind}"]

    def expose(self) -> list[str]:
        return self.header() + [f"{self.name}{_labels(k)} {_fmt(v)}" for k, v in self._items()]


class Counter(_Metric):
    """A value that only increases. Rates come from ``rate()`` in the query."""

    kind = "counter"

    def inc(self, amount: float = 1.0, **labels: str) -> None:
        """Add ``amount`` (must not be negative)."""
        if amount < 0:
            raise ValueError("a counter cannot decrease")
        if self._fn is not None:
            raise TypeError(f"{self.name} is read from a callback")
        key = self._key(labels)
        with self._lock:
            self._values[key] = self._values.get(key, 0.0) + amount


class Gauge(_Metric):
    """A value that can go up and down, or be read from a callback at scrape time."""

    kind = "gauge"

    def set(self, value: float, **labels: str) -> None:
        """Set the gauge."""
        if self._fn is not None:
            raise TypeError(f"{self.name} is read from a callback")
        with self._lock:
            self._values[self._key(labels)] = float(value)


class Histogram(_Metric):
    """Latency histogram: Prometheus buckets plus a window of raw samples.

    Buckets are cumulative (``le`` = less than or equal), as Prometheus
    expects, so ``histogram_quantile(0.99, rate(..._bucket[5m]))`` works on
    the server side. ``quantile`` here is exact over the last ``window``
    observations (all of them when ``window`` is None), which is what tests
    and the deterministic load test need.
    """

    kind = "histogram"

    def __init__(self, name: str, help_text: str, buckets: Sequence[float] = DEFAULT_BUCKETS,
                 window: int | None = 10_000) -> None:
        super().__init__(name, help_text)
        if list(buckets) != sorted(buckets) or not buckets:
            raise ValueError("buckets must be a non-empty increasing sequence")
        self.buckets = tuple(float(b) for b in buckets)
        self._counts = [0] * (len(self.buckets) + 1)  # last slot is +Inf
        self._sum = 0.0
        self._count = 0
        self._samples: deque[float] = deque(maxlen=window)

    def observe(self, value: float) -> None:
        """Record one observation."""
        with self._lock:
            self._counts[bisect.bisect_left(self.buckets, value)] += 1
            self._sum += value
            self._count += 1
            self._samples.append(value)

    @property
    def count(self) -> int:
        """Number of observations ever recorded."""
        with self._lock:
            return self._count

    @property
    def sum(self) -> float:
        """Sum of all observations."""
        with self._lock:
            return self._sum

    def quantile(self, q: float) -> float:
        """Exact quantile (nearest rank) of the retained samples; 0.0 when empty.

        Nearest rank: the smallest sample such that at least ``q`` of the
        samples are less than or equal to it.
        """
        if not 0.0 <= q <= 1.0:
            raise ValueError("q must be in [0, 1]")
        with self._lock:
            data = sorted(self._samples)
        if not data:
            return 0.0
        rank = max(1, math.ceil(q * len(data)))
        return data[rank - 1]

    def percentiles(self) -> dict[str, float]:
        """``{"p50": ..., "p95": ..., "p99": ...}``."""
        return {f"p{round(q * 100)}": self.quantile(q) for q in (0.5, 0.95, 0.99)}

    def expose(self) -> list[str]:
        with self._lock:
            counts, total, count = list(self._counts), self._sum, self._count
        lines = self.header()
        running = 0
        for bound, n in zip([*self.buckets, math.inf], counts):
            running += n
            lines.append(f"{self.name}_bucket{_labels((), [('le', _fmt(bound))])} {running}")
        lines.append(f"{self.name}_sum {_fmt(total)}")
        lines.append(f"{self.name}_count {count}")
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

    def histogram(self, name: str, help_text: str, buckets: Sequence[float] = DEFAULT_BUCKETS,
                  window: int | None = 10_000) -> Histogram:
        """Register and return a histogram."""
        return self._add(Histogram(name, help_text, buckets, window))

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
    Keys are sorted after the first two so log lines diff cleanly.
    """
    record = {"event": event, "request_id": request_id}
    record.update(sorted(fields.items()))
    line = json.dumps(record, default=str)
    logger.info(line)
    return line
