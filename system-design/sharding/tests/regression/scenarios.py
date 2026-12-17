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
from sharding.clock import VirtualClock
from sharding.cluster import Cluster
from sharding.indexes import GlobalIndex, GlobalIndexer, find_by_global_index, find_by_local_index
from sharding.report import key_movement_table
from sharding.resharding import ReshardJob, plan_hot_split
from sharding.shard_map import slot_of
from sharding.simulation import run_all
from sharding.skew import shard_key_comparison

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


def reshard_end_to_end():
    """A hot-shard split with writes in every phase, read through a stale router."""
    from collections import Counter

    cluster = Cluster(["s0", "s1", "s2", "s3"])
    router = cluster.router(name="writer", clock=VirtualClock())
    for i in range(4_000):
        router.put(f"k{i}", i)
    stale = cluster.router(name="stale", clock=VirtualClock())
    ranges_before = [[lo, hi, s] for lo, hi, s in cluster.shard_map.ranges()]
    plan = plan_hot_split(cluster.shard_map, "s2", Counter(slot_of(k) for k in cluster.nodes["s2"].data))
    cluster.add_node("s4")
    job = ReshardJob(cluster.map_service, cluster.nodes, plan.at, plan.hi, "s4", batch_size=100)
    phases = [job.phase.value]
    job.start()
    phases.append(job.phase.value)
    job.copy_batch()
    for i in range(0, 4_000, 7):
        router.put(f"k{i}", -i)
    job.backfill()
    for i in range(0, 4_000, 101):
        router.delete(f"k{i}")
    report = job.verify()
    phases.append(job.phase.value)
    job.begin_cutover()
    phases.append(job.phase.value)
    job.finish_cutover()
    phases.append(job.phase.value)
    readable = sum(1 for i in range(4_000) if stale.get(f"k{i}") is not None)
    dropped = job.cleanup()
    phases.append(job.phase.value)
    return {
        "plan": plan.as_dict(),
        "phases": phases,
        "verify": {"slots": report.slots_checked, "source_keys": report.source_keys,
                   "target_keys": report.target_keys, "mismatched": len(report.mismatched_slots)},
        "job": job.summary(),
        "source_rows_dropped": dropped,
        "stale_router": {"keys_readable": readable,
                         "redirects": int(cluster.metrics.get("sharding_wrong_shard_total").value(router="stale")),
                         "map_version": stale.map.version},
        "distribution": cluster.distribution(),
        "map_ranges_before": ranges_before,
        "map_ranges": [[lo, hi, s] for lo, hi, s in cluster.shard_map.ranges()],
    }


def cross_shard_queries():
    """Local vs global secondary index, and a partial scatter-gather."""
    cluster = Cluster(["s0", "s1", "s2", "s3"], index_fields=("email", "city"))
    index = GlobalIndex("email", cluster.shard_map)
    indexer = GlobalIndexer(cluster.nodes, index)
    router = cluster.router(clock=VirtualClock())
    for i in range(300):
        router.put(f"user:{i}", {"email": f"u{i}@example.com", "city": ["Pune", "Delhi", "Goa"][i % 3]})
    lag_before = indexer.pending()
    global_before = len(find_by_global_index(router, index, "u10@example.com")["rows"])
    indexer.drain()
    global_after = len(find_by_global_index(router, index, "u10@example.com")["rows"])
    full = find_by_local_index(cluster.nodes, cluster.shard_map, "city", "Goa", timeout_s=0.05)
    cluster.nodes["s1"].extra_latency_s = 0.2
    partial = find_by_local_index(cluster.nodes, cluster.shard_map, "city", "Goa", timeout_s=0.05)
    return {
        "global_index": {"lag_events_before_drain": lag_before, "hits_before_drain": global_before,
                         "hits_after_drain": global_after, "partition": index.partition_for("u10@example.com")},
        "local_full": {"rows": len(full.rows), "shards_asked": len(full.shards_ok), "partial": full.partial},
        "local_with_slow_shard": {"rows": len(partial.rows), "timed_out": partial.shards_timed_out,
                                  "partial": partial.partial, "latency_ms": round(partial.latency_s * 1000, 3)},
    }


def shard_key_skew():
    """Load spread of four shard-key choices under a celebrity tenant."""
    return shard_key_comparison()


def load_test():
    """The deterministic load-test table printed by ``make load-test``."""
    return run_all()


#: name -> function; one golden file per entry.
SCENARIOS = {
    "stable_hashes": stable_hashes,
    "routing_assignments": routing_assignments,
    "range_router_script": range_router_script,
    "directory_placements": directory_placements,
    "online_migration": online_migration,
    "key_movement": key_movement,
    "reshard_end_to_end": reshard_end_to_end,
    "cross_shard_queries": cross_shard_queries,
    "shard_key_skew": shard_key_skew,
    "load_test": load_test,
}
