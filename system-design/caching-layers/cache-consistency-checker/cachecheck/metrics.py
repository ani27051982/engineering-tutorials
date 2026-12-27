"""Prometheus text, one latency histogram and structured log lines.

The checker keeps its counters in plain Python and hands them over as
:class:`Family` objects when ``GET /metrics`` is scraped. That keeps the hot
path free of metric code. Keys never become labels: a series per key would be
a cardinality explosion, so the wrong keys are on ``GET /findings``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import json
import logging
import math
import threading
from collections.abc import Iterable
from dataclasses import dataclass, field
from typing import Any


def _number(value: float) -> str:
    """Integers without a trailing .0, infinity the way Prometheus spells it."""
    if math.isinf(value):
        return "+Inf"
    return str(int(value)) if float(value).is_integer() else repr(float(value))


def _labels(labels: dict[str, str]) -> str:
    if not labels:
        return ""
    escaped = {k: str(v).replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n") for k, v in labels.items()}
    return "{" + ",".join(f'{k}="{v}"' for k, v in escaped.items()) + "}"


@dataclass
class Family:
    """One metric with its help text, its type and its samples ``(labels, value)``."""

    name: str
    kind: str
    help: str
    samples: list[tuple[dict[str, str], float]] = field(default_factory=list)

    def lines(self) -> list[str]:
        """The family in the Prometheus text format."""
        return [f"# HELP {self.name} {self.help}", f"# TYPE {self.name} {self.kind}",
                *(f"{self.name}{_labels(labels)} {_number(value)}" for labels, value in self.samples)]


class Histogram:
    """Request latency in cumulative buckets, as Prometheus expects them. Thread-safe."""

    BOUNDS = (0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5)

    def __init__(self, name: str, help_text: str) -> None:
        """Create an empty histogram."""
        self.name = name
        self.help = help_text
        self._counts = [0] * (len(self.BOUNDS) + 1)
        self._sum = 0.0
        self._lock = threading.Lock()

    def observe(self, seconds: float) -> None:
        """Record one duration."""
        with self._lock:
            self._counts[bisect.bisect_left(self.BOUNDS, seconds)] += 1
            self._sum += seconds

    def lines(self) -> list[str]:
        """The histogram in the Prometheus text format."""
        with self._lock:
            counts, total = list(self._counts), self._sum
        out, running = [f"# HELP {self.name} {self.help}", f"# TYPE {self.name} histogram"], 0
        for bound, count in zip((*self.BOUNDS, math.inf), counts):
            running += count
            out.append(f'{self.name}_bucket{{le="{_number(bound)}"}} {running}')
        return [*out, f"{self.name}_sum {_number(total)}", f"{self.name}_count {running}"]


def expose(families: Iterable[Family | Histogram]) -> str:
    """The text body of ``GET /metrics``."""
    return "\n".join(line for family in families for line in family.lines()) + "\n"


def parse_metrics(text: str) -> dict[str, float]:
    """Read exposition text back as ``{"name{labels}": value}``, for tests and the load test."""
    pairs = (line.rpartition(" ") for line in text.splitlines() if line and not line.startswith("#"))
    return {series: float(value) for series, _, value in pairs}


def log_event(logger: logging.Logger, event: str, *, level: int = logging.INFO, **fields: Any) -> None:
    """Write one JSON object per line, the event name first."""
    logger.log(level, json.dumps({"event": event, **dict(sorted(fields.items()))}, default=str))
