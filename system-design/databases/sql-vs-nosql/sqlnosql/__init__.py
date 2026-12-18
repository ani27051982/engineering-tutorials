"""SQL vs NoSQL at production scale: one shop modelled four ways.

* :mod:`sqlnosql.domain`: the e-commerce dataset (users, products, orders, lines, reviews)
* :mod:`sqlnosql.models`: the same seven access patterns on a relational store (sqlite3),
  a document store, a wide-column single-table design with GSIs, and a property graph
* :mod:`sqlnosql.cost`: the cost model (round trips, items read and written) every answer carries
* :mod:`sqlnosql.partitioning`, :mod:`sqlnosql.sharded_sql`: consistent hashing, routing,
  scatter-gather, two-phase commit, timeouts, retries and a circuit breaker
* :mod:`sqlnosql.examples`, :mod:`sqlnosql.demo`: the five worked examples
* :mod:`sqlnosql.simulation`, :mod:`sqlnosql.loadtest`: ``make load-test``
* :mod:`sqlnosql.service`, :mod:`sqlnosql.http_api`: the HTTP service (``?model=``) with ``/metrics``

Author: Animesh Kumar Dubey
"""

from sqlnosql.clock import FakeClock, SystemClock
from sqlnosql.cost import ConditionFailed, Cost, DocumentTooLarge, NotFound, OutOfStock, StoreError
from sqlnosql.domain import Dataset, generate
from sqlnosql.models import MODELS, DocumentStore, GraphStore, SqlStore, WideStore, build
from sqlnosql.partitioning import HashRing, Router
from sqlnosql.service import ShopService
from sqlnosql.sharded_sql import ShardedSql

__all__ = [
    "MODELS",
    "ConditionFailed",
    "Cost",
    "Dataset",
    "DocumentStore",
    "DocumentTooLarge",
    "FakeClock",
    "GraphStore",
    "HashRing",
    "NotFound",
    "OutOfStock",
    "Router",
    "ShardedSql",
    "ShopService",
    "SqlStore",
    "StoreError",
    "SystemClock",
    "WideStore",
    "build",
    "generate",
]
