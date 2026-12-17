"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. A change to the hash function, the
ring layout or the placement rules shows up as a JSON diff, which matters
because in a real system such a change silently re-routes stored data.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from sharding import (
    ConsistentHashRing,
    DirectoryRouter,
    ModuloRouter,
    RangeRouter,
    Rebalancer,
    ShardedKeyValueStore,
    stable_hash,
)
from sharding.report import key_movement_table

SAMPLE_KEYS = [f"user:{i}" for i in range(25)] + [0, 1, 42, 10**12]


def stable_hashes():
    """The raw 64-bit hash of a few keys; must never change between releases."""
    return {repr(k): stable_hash(k) for k in SAMPLE_KEYS[:10] + [0, 42]}


def routing_assignments():
    """Owner of each sample key under each hash-based router."""
    mod = ModuloRouter(["s0", "s1", "s2", "s3"])
    ring = ConsistentHashRing(["s0", "s1", "s2", "s3"], vnodes=100)
    return {
        repr(k): {"mod4": mod.shard_for(k), "ring4_v100": ring.shard_for(k)} for k in SAMPLE_KEYS
    }


def range_router_script():
    """Routing and scans for a range router, before and after a split."""
    router = RangeRouter(["g", "n", "t"], ["s0", "s1", "s2", "s3"])
    split = router.split("s2", "q", "s2b")
    probes = ["a", "g", "gz", "n", "p", "q", "t", "zzz"]
    return {
        "before": {p: router.shard_for(p) for p in probes},
        "after_split": {p: split.shard_for(p) for p in probes},
        "scans": {
            "a..g": router.shards_for_range("a", "g"),
            "f..o": router.shards_for_range("f", "o"),
            "m..zz": split.shards_for_range("m", "zz"),
        },
        "ranges_after_split": [[lo, hi, s] for lo, hi, s in split.ranges()],
    }


def directory_placements():
    """Least-loaded placement of tenants, then a pinned tenant on a new shard."""
    directory = DirectoryRouter(["s1", "s2", "s3"])
    for tenant in ("acme", "globex", "initech", "umbrella", "hooli"):
        directory.shard_for(f"{tenant}:1")
    directory.add_shard("dedicated")
    directory.assign("bigcorp", "dedicated")
    directory.shard_for("newco:1")
    return directory.table()


def online_migration():
    """A batched migration with writes and deletes interleaved half-way."""
    ring = ConsistentHashRing(["a", "b", "c"], vnodes=50)
    store = ShardedKeyValueStore(ring)
    for i in range(500):
        store.put(f"k{i}", i)
    bigger = ring.copy()
    bigger.add_node("d")
    rebalancer = Rebalancer(store, bigger, batch_size=20)
    planned = len(rebalancer.plan)
    rebalancer.step()
    rebalancer.step()
    for i in range(0, 500, 5):
        store.put(f"k{i}", -i)
    for i in range(1, 500, 50):
        store.delete(f"k{i}")
    rebalancer.finish()
    return {
        "planned_moves": planned,
        "moved": rebalancer.moved,
        "skipped": rebalancer.skipped,
        "distribution": store.distribution(),
        "total_keys": len(store),
    }


def key_movement():
    """The key-movement report (percent of keys moved when a node is added)."""
    return key_movement_table()


#: name -> function; one golden file per entry.
SCENARIOS = {
    "stable_hashes": stable_hashes,
    "routing_assignments": routing_assignments,
    "range_router_script": range_router_script,
    "directory_placements": directory_placements,
    "online_migration": online_migration,
    "key_movement": key_movement,
}
