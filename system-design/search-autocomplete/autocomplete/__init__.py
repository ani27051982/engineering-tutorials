"""Search-autocomplete tutorial: five worked examples and a small service.

* :mod:`autocomplete.trie` - a trie that caches the top-k completions at every node.
* :mod:`autocomplete.aggregation` - query-log counts per period with exponential time decay.
* :mod:`autocomplete.suggest` - ranked prefix suggestions, exact matches blended with corrections.
* :mod:`autocomplete.fuzzy` - typo tolerance: stored prefixes within one edit of the typed one.
* :mod:`autocomplete.sharding` - the trie split by prefix ranges across shards, with a router.

:class:`autocomplete.service.AutocompleteService` combines them (query log in,
periodic rebuild, suggestions out) and :mod:`autocomplete.http_api` serves it
over HTTP. :mod:`autocomplete.workload` generates a seeded query log.

Author: Animesh Kumar Dubey
"""

from autocomplete.aggregation import DAY_MS, SCALE, FrequencyAggregator
from autocomplete.clock import Clock, FakeClock, SystemClock
from autocomplete.fuzzy import edit_distance, one_edit_variants, prefixes_within_one_edit
from autocomplete.service import AutocompleteService, Snapshot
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
from autocomplete.trie import Trie

__all__ = [
    "DAY_MS",
    "SCALE",
    "AutocompleteService",
    "Clock",
    "FakeClock",
    "FrequencyAggregator",
    "PrefixRangeRouter",
    "ShardNode",
    "Snapshot",
    "Suggester",
    "Suggestion",
    "SystemClock",
    "Trie",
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
