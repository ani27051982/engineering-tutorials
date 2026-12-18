"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README's worked examples and
the numbers drawn in ``docs/*.png`` come from these files, so a behaviour
change (a compression ratio, a merged top 10, a freshness lag) shows up as a
JSON diff before it shows up in production.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from stores.examples import (cardinality, compression, distributed_search, ooo_and_rollups, search_segments,
                             tsdb_sharding)
from stores.simulation import run_all


def load_simulation():
    """The virtual-clock load test (``make load-test`` part 1)."""
    return run_all()


SCENARIOS = {
    "compression": compression,
    "cardinality": cardinality,
    "ooo_and_rollups": ooo_and_rollups,
    "tsdb_sharding": tsdb_sharding,
    "search_segments": search_segments,
    "distributed_search": distributed_search,
    "load_simulation": load_simulation,
}
