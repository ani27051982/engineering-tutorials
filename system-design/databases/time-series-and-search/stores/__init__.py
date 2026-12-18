"""Two specialised stores: a time-series database and a search index, each sharded and measured.

Time series

* :mod:`stores.gorilla`: delta-of-delta timestamps and XOR floats (Gorilla / Prometheus XOR chunks)
* :mod:`stores.tsdb`: series and labels, the head with out-of-order writes, 2 h blocks, the inverted
  index, the memory model, series and query limits
* :mod:`stores.rollup`: 1m and 1h rollups, retention tiers, which tier answers a query
* :mod:`stores.tsquery`: a PromQL subset (rate, increase, *_over_time, quantile_over_time, sum by, quantile)
* :mod:`stores.tsshard`: sharding by series hash, by metric or by time

Search

* :mod:`stores.analysis`: tokenise, stop words, stem
* :mod:`stores.segments`: one shard Lucene style: immutable segments, refresh, tombstones, merges, translog, BM25
* :mod:`stores.searchcluster`: shards and replicas, routing, scatter-gather top k, DFS, failures, split

Around them

* :mod:`stores.service`, :mod:`stores.http_api`: what ``make run`` serves, with ``/metrics``
* :mod:`stores.examples`, :mod:`stores.demo`: the six worked examples
* :mod:`stores.simulation`, :mod:`stores.loadtest`: ``make load-test``
* :mod:`stores.metrics`, :mod:`stores.clock`, :mod:`stores.hashing`: counters and histograms, clocks, stable hashes

Author: Animesh Kumar Dubey
"""

from stores.clock import FakeClock, SystemClock
from stores.gorilla import XORChunk, encode_series
from stores.rollup import Rollups, choose_tier
from stores.searchcluster import SearchCluster
from stores.segments import ShardIndex
from stores.service import Config, StoresService
from stores.tsdb import TSDB, Matcher, QueryLimitError, make_labels
from stores.tsquery import Engine, QueryError
from stores.tsshard import ShardedTSDB

__all__ = [
    "Config",
    "Engine",
    "FakeClock",
    "Matcher",
    "QueryError",
    "QueryLimitError",
    "Rollups",
    "SearchCluster",
    "ShardIndex",
    "ShardedTSDB",
    "StoresService",
    "SystemClock",
    "TSDB",
    "XORChunk",
    "choose_tier",
    "encode_series",
    "make_labels",
]
