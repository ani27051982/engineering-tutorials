"""Caching tutorial: five worked examples of the caching ideas used in system design.

Examples (one module each):

* :mod:`caching.lru` - least recently used eviction.
* :mod:`caching.lfu` - least frequently used eviction, O(1) per operation.
* :mod:`caching.ttl` - time-to-live expiry with an injected clock.
* :mod:`caching.write_policies` - cache-aside, write-through and write-back
  against a fake database that counts its reads and writes.
* :mod:`caching.stampede` - cache stampede protection with single-flight
  (request coalescing) using threads.

:mod:`caching.http_service` ties them together behind a real HTTP server.

Going deeper (running it at scale):

* :mod:`caching.consistency` - cache/database invalidation races, reproduced
  on exact interleavings, and the fixes (delete after commit, delayed second
  delete, versioned sets, leases).
* :mod:`caching.tinylfu` - TinyLFU admission (count-min sketch) in front of LRU.
* :mod:`caching.sizing` - working set, hit ratio curve (Mattson), memory per entry.
* :mod:`caching.sharded` - consistent hashing across cache nodes, node loss.
* :mod:`caching.resilience` - retries with full-jitter backoff and a retry budget.
* :mod:`caching.metrics` - counters, gauges, histograms, Prometheus text, JSON logs.
* :mod:`caching.simulation` and :mod:`caching.loadtest` - ``make load-test``.

Author: Animesh Kumar Dubey
"""

from caching.clock import Clock, FakeClock, SystemClock
from caching.lfu import LFUCache
from caching.lru import LRUCache
from caching.stats import CacheStats
from caching.stampede import CoalescingLoader, SingleFlight
from caching.ttl import TTLCache
from caching.metrics import Counter, Gauge, Histogram, Registry
from caching.resilience import RetryBudget, call_with_retries
from caching.sharded import HashRing, ShardedCache
from caching.tinylfu import CountMinSketch, TinyLFUCache
from caching.write_policies import (
    CacheAsideRepository,
    FakeDatabase,
    WriteBackCache,
    WriteThroughCache,
)

__all__ = [
    "CacheAsideRepository",
    "CacheStats",
    "Clock",
    "CoalescingLoader",
    "CountMinSketch",
    "Counter",
    "FakeClock",
    "FakeDatabase",
    "Gauge",
    "HashRing",
    "Histogram",
    "LFUCache",
    "LRUCache",
    "Registry",
    "RetryBudget",
    "ShardedCache",
    "SingleFlight",
    "SystemClock",
    "TTLCache",
    "TinyLFUCache",
    "WriteBackCache",
    "WriteThroughCache",
    "call_with_retries",
]
