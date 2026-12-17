"""Hot keys in a cache tier: detection, mitigations and their consistency costs.

* :mod:`hotkeys.detection`: Count-Min Sketch, Space-Saving top-k, sliding-window detector
* :mod:`hotkeys.partitioning`: consistent hashing, bounded load, key copies, adaptive re-splitting
* :mod:`hotkeys.cache`: nodes with a capacity, replicas, near cache, coalescing, origin, rate limiter
* :mod:`hotkeys.service`: the cache tier with every mitigation switchable (what ``make run`` serves)
* :mod:`hotkeys.examples`, :mod:`hotkeys.demo`: the five worked examples
* :mod:`hotkeys.simulation`, :mod:`hotkeys.loadtest`: ``make load-test``
* :mod:`hotkeys.http_api`: the HTTP service, with ``/hot`` and ``/metrics``

Author: Animesh Kumar Dubey
"""

from hotkeys.cache import CacheShard, KeyRateLimiter, NearCache, Origin, ShardLoad, SingleFlight
from hotkeys.clock import FakeClock, SystemClock
from hotkeys.detection import CountMinSketch, HotKeyDetector, SpaceSaving
from hotkeys.partitioning import AdaptiveSplitter, HashRing
from hotkeys.service import Config, HotKeyService, ReadResult, WriteResult

__all__ = [
    "AdaptiveSplitter",
    "CacheShard",
    "Config",
    "CountMinSketch",
    "FakeClock",
    "HashRing",
    "HotKeyDetector",
    "HotKeyService",
    "KeyRateLimiter",
    "NearCache",
    "Origin",
    "ReadResult",
    "ShardLoad",
    "SingleFlight",
    "SpaceSaving",
    "SystemClock",
    "WriteResult",
]
