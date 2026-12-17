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

Author: Animesh Kumar Dubey
"""

from caching.clock import Clock, FakeClock, SystemClock
from caching.lfu import LFUCache
from caching.lru import LRUCache
from caching.stats import CacheStats
from caching.stampede import CoalescingLoader, SingleFlight
from caching.ttl import TTLCache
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
    "FakeClock",
    "FakeDatabase",
    "LFUCache",
    "LRUCache",
    "SingleFlight",
    "SystemClock",
    "TTLCache",
    "WriteBackCache",
    "WriteThroughCache",
]
