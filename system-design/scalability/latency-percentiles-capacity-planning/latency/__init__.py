"""Latency percentiles and capacity planning: measure the tail correctly, then size for it.

* :mod:`latency.histogram`: the log-linear (HDR-style) histogram and its windowed version
* :mod:`latency.sketches`: exact sort, a DDSketch-like sketch and Prometheus buckets, for comparison
* :mod:`latency.loadgen`: closed and open load generators, coordinated omission
* :mod:`latency.tail`: fan-out, hedged and tied requests
* :mod:`latency.queueing`: M/M/1, M/M/c (Erlang C), Little's law, the Universal Scalability Law
* :mod:`latency.capacity`: forecast to instance count, error budgets and burn-rate alerts
* :mod:`latency.partitioning`: shard routing and rebalancing
* :mod:`latency.service`, :mod:`latency.http_api`: the HTTP service (``make run``), with ``/metrics``
* :mod:`latency.examples`, :mod:`latency.demo`: the six worked examples
* :mod:`latency.simulation`, :mod:`latency.loadtest`: ``make load-test``

Author: Animesh Kumar Dubey
"""

from latency.capacity import Forecast, plan
from latency.clock import FakeClock, SystemClock
from latency.histogram import LogLinearHistogram, WindowedHistogram, delta_since, ms_to_us
from latency.partitioning import ShardMap, plan_rebalance
from latency.service import Config, IngestResult, LatencyService
from latency.sketches import DDSketch, ExactQuantiles, PrometheusBuckets

__all__ = [
    "Config",
    "DDSketch",
    "ExactQuantiles",
    "FakeClock",
    "Forecast",
    "IngestResult",
    "LatencyService",
    "LogLinearHistogram",
    "PrometheusBuckets",
    "ShardMap",
    "SystemClock",
    "WindowedHistogram",
    "delta_since",
    "ms_to_us",
    "plan",
    "plan_rebalance",
]
