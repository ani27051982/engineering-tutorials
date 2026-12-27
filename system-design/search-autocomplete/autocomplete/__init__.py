"""Search-autocomplete tutorial: five worked examples and a small service.

* :mod:`autocomplete.trie` - a trie that caches the top-k completions at every node.
* :mod:`autocomplete.aggregation` - query-log counts per period with exponential time decay.
* :mod:`autocomplete.suggest` - ranked prefix suggestions, exact matches blended with corrections.
* :mod:`autocomplete.fuzzy` - typo tolerance: stored prefixes within one edit of the typed one.
* :mod:`autocomplete.sharding` - the trie split by prefix ranges across shards, with a router.

:class:`autocomplete.service.AutocompleteService` combines them (query log in,
periodic rebuild, suggestions out) and :mod:`autocomplete.http_api` serves it
over HTTP. :mod:`autocomplete.workload` generates a seeded query log.

Running it at scale (the README's "Going deeper" section):

* :mod:`autocomplete.snapshot` - offline builds into versioned, immutable, checksummed snapshots; validation.
* :mod:`autocomplete.cluster` - replicas with blue/green slots, version pinning, rollback, a router with
  failover, hedged requests and partial answers; traffic-based rebalancing and replica plans.
* :mod:`autocomplete.trending` - distinct users per minute, merged with the snapshot at query time.
* :mod:`autocomplete.edge` - edge cache with TTLs by prefix length; :mod:`autocomplete.client` - debounce,
  minimum length, browser cache, dead prefixes.
* :mod:`autocomplete.personalize` - a user's own history within a budget; :mod:`autocomplete.identity` - the signed
  token that proves who is asking; :mod:`autocomplete.safety` - the blocklist.
* :class:`autocomplete.scaled.ScaledAutocomplete` - all of it behind the same HTTP API, with
  :mod:`autocomplete.metrics` (``GET /metrics``).
* :mod:`autocomplete.lifecycle` - an index's life step by step; :mod:`autocomplete.simulation` and
  :mod:`autocomplete.loadtest` - ``make load-test``.

Author: Animesh Kumar Dubey
"""

from autocomplete.aggregation import DAY_MS, SCALE, FrequencyAggregator
from autocomplete.clock import Clock, FakeClock, ShiftedClock, SystemClock
from autocomplete.cluster import DeployRejected, HedgePolicy, ReplicaDown, ServingCluster, VersionNotLoaded
from autocomplete.edge import EdgeCache
from autocomplete.metrics import Registry
from autocomplete.safety import Blocklist
from autocomplete.scaled import ScaledAutocomplete
from autocomplete.fuzzy import edit_distance, one_edit_variants, prefixes_within_one_edit
from autocomplete.service import AutocompleteService, Snapshot
from autocomplete.snapshot import IndexBuilder, IndexSnapshot, SnapshotStore
from autocomplete.sharding import (
    PrefixRangeRouter,
    ShardNode,
    balanced_boundaries,
    equal_letter_boundaries,
    prefix_overlaps,
    shard_loads,
)
from autocomplete.suggest import Suggester, Suggestion, merge_ranked
from autocomplete.text import normalize, normalize_prefix
from autocomplete.trending import TrendingLayer
from autocomplete.trie import Trie

__all__ = [
    "AutocompleteService",
    "Blocklist",
    "Clock",
    "DAY_MS",
    "DeployRejected",
    "EdgeCache",
    "FakeClock",
    "FrequencyAggregator",
    "HedgePolicy",
    "IndexBuilder",
    "IndexSnapshot",
    "PrefixRangeRouter",
    "Registry",
    "ReplicaDown",
    "SCALE",
    "ScaledAutocomplete",
    "ServingCluster",
    "ShardNode",
    "ShiftedClock",
    "Snapshot",
    "SnapshotStore",
    "Suggester",
    "Suggestion",
    "SystemClock",
    "TrendingLayer",
    "Trie",
    "VersionNotLoaded",
    "balanced_boundaries",
    "edit_distance",
    "equal_letter_boundaries",
    "merge_ranked",
    "normalize",
    "normalize_prefix",
    "one_edit_variants",
    "prefix_overlaps",
    "prefixes_within_one_edit",
    "shard_loads",
]
