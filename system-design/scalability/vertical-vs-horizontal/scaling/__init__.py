"""Vertical against horizontal scaling of one catalogue API: one module per idea.

* :mod:`scaling.usl`, :mod:`scaling.cores`: Amdahl, the Universal Scalability Law, and a
  machine model that measures throughput on 1 to 32 cores with a global or striped lock
* :mod:`scaling.machine`, :mod:`scaling.cost`: cores, memory, disk and network of one box;
  an illustrative price table, plans per load, the decision guide
* :mod:`scaling.catalog`, :mod:`scaling.store`, :mod:`scaling.cache`: the service, its
  primary with lagging replicas and read policies, the node-local cache
* :mod:`scaling.routing`: round robin, hash mod N, consistent hashing and fixed slots
* :mod:`scaling.cluster`, :mod:`scaling.simulation`: a whole deployment on a virtual clock,
  ramped to its knee; :mod:`scaling.availability`: the nines of each layout
* :mod:`scaling.http_api`, :mod:`scaling.loadtest`: the HTTP service of ``make run`` and
  ``make load-test``

Author: Animesh Kumar Dubey
"""

from scaling.cache import LocalCache
from scaling.catalog import Catalog, OutOfStock, StripedLocks, UnknownProduct, stripe_of
from scaling.clock import FakeClock, SystemClock
from scaling.routing import ConsistentHashRing, ModuloRouter, RoundRobin, SlotRouter, stable_hash
from scaling.store import ReplicatedStore
from scaling.usl import Fit, amdahl, fit_amdahl, fit_usl, usl

__all__ = [
    "Catalog",
    "ConsistentHashRing",
    "FakeClock",
    "Fit",
    "LocalCache",
    "ModuloRouter",
    "OutOfStock",
    "ReplicatedStore",
    "RoundRobin",
    "SlotRouter",
    "StripedLocks",
    "SystemClock",
    "UnknownProduct",
    "amdahl",
    "fit_amdahl",
    "fit_usl",
    "stable_hash",
    "stripe_of",
    "usl",
]
