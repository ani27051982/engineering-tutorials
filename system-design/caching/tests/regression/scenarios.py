"""Deterministic scenarios shared by the golden-file generator and its test.

Each function returns plain JSON-able data. ``generate_golden.py`` writes it to
``golden/<name>.json``; ``test_golden.py`` recomputes it and compares. Any
behaviour change in the caches therefore shows up as a readable JSON diff.

Operation scripts follow the repo's fixture encoding (CONTRIBUTING.md): ``ops``
is a list of ``[operation, ...args]`` on one fresh object and ``expected[i]``
is the result of ``ops[i]`` (``null`` for mutators).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

from caching import consistency, sharded, simulation, sizing
from caching.tinylfu import TinyLFUCache
from caching.workload import ZipfKeys, with_scan, zipf_trace
from caching import (
    CacheAsideRepository,
    FakeClock,
    FakeDatabase,
    LFUCache,
    LRUCache,
    TTLCache,
    WriteBackCache,
    WriteThroughCache,
)


def _run_script(cache, ops, clock=None):
    expected = []
    for op, *args in ops:
        if op == "advance":
            clock.advance(*args)
            expected.append(None)
        elif op == "get":
            expected.append(cache.get(*args))
        elif op == "put":
            cache.put(*args)
            expected.append(None)
        elif op == "delete":
            expected.append(cache.delete(*args))
        elif op == "keys":
            expected.append(list(cache.keys()))
        elif op == "len":
            expected.append(len(cache))
        else:  # pragma: no cover - a typo in a script should fail loudly
            raise ValueError(op)
    return expected


LRU_OPS = [
    ["put", "a", 1], ["put", "b", 2], ["put", "c", 3], ["get", "a"],
    ["put", "d", 4], ["get", "b"], ["keys"], ["put", "c", 30], ["put", "e", 5],
    ["keys"], ["delete", "c"], ["delete", "zz"], ["len"],
]

LFU_OPS = [
    ["put", "a", 1], ["put", "b", 2], ["put", "c", 3], ["get", "a"], ["get", "a"],
    ["get", "b"], ["put", "d", 4], ["keys"], ["get", "c"], ["put", "e", 5],
    ["keys"], ["put", "b", 20], ["get", "b"], ["keys"], ["len"],
]

TTL_OPS = [
    ["put", "a", 1], ["advance", 4], ["put", "b", 2], ["get", "a"], ["advance", 6],
    ["get", "a"], ["get", "b"], ["advance", 4], ["get", "b"], ["len"],
]


def lru_script():
    """Operation script for an LRU cache of capacity 3."""
    cache = LRUCache(3)
    return {"capacity": 3, "ops": LRU_OPS, "expected": _run_script(cache, LRU_OPS),
            "stats": cache.stats.as_dict()}


def lfu_script():
    """Operation script for an LFU cache of capacity 3."""
    cache = LFUCache(3)
    return {"capacity": 3, "ops": LFU_OPS, "expected": _run_script(cache, LFU_OPS),
            "stats": cache.stats.as_dict()}


def ttl_script():
    """Operation script for a TTL cache (ttl=10) on a fake clock."""
    clock = FakeClock()
    cache = TTLCache(ttl=10, clock=clock)
    return {"ttl": 10, "ops": TTL_OPS, "expected": _run_script(cache, TTL_OPS, clock),
            "stats": cache.stats.as_dict()}


def _skewed(n, seed, universe):
    rng = random.Random(seed)
    weights = [1 / (rank + 1) for rank in range(universe)]
    return rng.choices([f"k{i}" for i in range(universe)], weights=weights, k=n)


def hit_ratios():
    """LRU vs LFU hit ratio on a seeded, skewed (Zipf-like) read workload."""
    keys = _skewed(10_000, seed=2024, universe=500)
    result = {}
    for capacity in (10, 50, 100):
        row = {}
        for name, cache in (("lru", LRUCache(capacity)), ("lfu", LFUCache(capacity))):
            repo = CacheAsideRepository(FakeDatabase({k: 1 for k in set(keys)}), cache)
            for k in keys:
                repo.get(k)
            row[name] = {"hits": cache.stats.hits, "misses": cache.stats.misses,
                         "evictions": cache.stats.evictions}
        result[str(capacity)] = row
    return {"workload": {"requests": 10_000, "keys": 500, "seed": 2024}, "capacities": result}


def write_policy_costs():
    """Database reads/writes of each write policy on the same mixed workload."""
    rng = random.Random(7)
    workload = [("put" if rng.random() < 0.3 else "get", f"k{rng.randrange(40)}", i) for i in range(2_000)]
    initial = {f"k{i}": 0 for i in range(40)}
    out = {}

    db = FakeDatabase(initial)
    aside = CacheAsideRepository(db, LRUCache(16))
    for op, key, value in workload:
        aside.get(key) if op == "get" else aside.update(key, value)
    out["cache_aside"] = db.counters()

    db = FakeDatabase(initial)
    through = WriteThroughCache(db, LRUCache(16))
    for op, key, value in workload:
        through.get(key) if op == "get" else through.put(key, value)
    out["write_through"] = db.counters()

    db = FakeDatabase(initial)
    back = WriteBackCache(db, capacity=16, max_dirty=8)
    for op, key, value in workload:
        back.get(key) if op == "get" else back.put(key, value)
    back.flush()
    out["write_back"] = db.counters()
    out["final_state_equal"] = len({repr(sorted(d.items())) for d in (
        aside.db.snapshot(), through.db.snapshot(), back.db.snapshot())}) == 1
    return {"workload": {"operations": 2_000, "write_share": 0.3, "keys": 40, "cache_capacity": 16},
            "costs": out}


def ttl_jitter_deadlines():
    """Seeded jittered deadlines of 10 keys (ttl=100, jitter=0.1, seed=99)."""
    cache = TTLCache(ttl=100, clock=FakeClock(), jitter=0.1, seed=99)
    for i in range(10):
        cache.put(f"k{i}", i)
    return {f"k{i}": round(cache.ttl_remaining(f"k{i}"), 6) for i in range(10)}


# ---------------------------------------------------------------------------
# Advanced scenarios ("Going deeper" in the README)
# ---------------------------------------------------------------------------
def consistency_races():
    """Every interleaving of each cache/database strategy, and how many leave the cache stale."""
    named = {
        "stale_fill_delete_after_commit": (consistency.DeleteAfterCommit, False, ["R", "R", "W", "W", "R"]),
        "stale_fill_versioned_sets": (consistency.VersionedSets, False, ["R", "R", "W", "W", "R"]),
        "stale_fill_leases": (consistency.Leases, False, ["R", "R", "W", "W", "R"]),
        "delete_before_commit": (consistency.DeleteBeforeCommit, True, ["W", "R", "R", "R", "W"]),
    }
    examples = {}
    for name, (strategy, warm, schedule) in named.items():
        out = consistency.run_schedule(consistency.reader_writer_world(strategy, warm), schedule)
        examples[name] = {"schedule": schedule, "trace": out.trace, "stale": out.stale}
    writers = consistency.run_schedule(consistency.two_writers_world(consistency.UpdateOnWrite),
                                       ["A", "B", "B", "A"])
    examples["update_on_write_two_writers"] = {"schedule": ["A", "B", "B", "A"], "trace": writers.trace,
                                               "stale": writers.stale}
    return {"interleavings": consistency.race_table(), "examples": examples}


ADMISSION_CAPACITIES = (100, 1000)


def _admission_trace():
    """Zipf(0.9) over 10,000 keys, a 5,000-key scan in the middle, then a new hot set."""
    first = ZipfKeys(10_000, 0.9, seed=7, prefix="a")
    second = ZipfKeys(10_000, 0.9, seed=8, prefix="b")
    trace = with_scan([first.next() for _ in range(40_000)], 20_000, 5_000)
    phases = {"before_scan": (0, 20_000), "scan": (20_000, 25_000), "after_scan": (25_000, 45_000)}
    trace += [second.next() for _ in range(40_000)]
    phases["after_shift"] = (45_000, len(trace))
    return trace, phases


def admission():
    """LRU vs LFU vs TinyLFU vs W-TinyLFU hit ratio per phase of a Zipf + scan + shift trace."""
    trace, phases = _admission_trace()
    factories = {
        "lru": LRUCache,
        "lfu": LFUCache,
        "tinylfu": TinyLFUCache,
        "w_tinylfu": lambda cap: TinyLFUCache(cap, window_fraction=0.01),
    }
    out = {}
    for cap in ADMISSION_CAPACITIES:
        row = {}
        for name, factory in factories.items():
            cache = factory(cap)
            hits_at = []
            missing = object()
            hits = 0
            for key in trace:
                if cache.get(key, missing) is missing:
                    cache.put(key, True)
                else:
                    hits += 1
                hits_at.append(hits)
            per_phase = {}
            for phase, (a, b) in phases.items():
                before = hits_at[a - 1] if a else 0
                per_phase[phase] = round((hits_at[b - 1] - before) / (b - a), 4)
            entry = {"overall": round(hits / len(trace), 4), "phases": per_phase}
            if isinstance(cache, TinyLFUCache):
                entry.update(admitted=cache.admitted, rejected=cache.rejected, sketch_resets=cache.sketch.resets,
                             sketch_counters=cache.sketch.width * cache.sketch.depth)
            row[name] = entry
        out[str(cap)] = row
    return {"workload": {"requests": len(trace), "keys_per_phase": 10_000, "zipf_s": 0.9, "scan": 5_000,
                         "phases": {k: list(v) for k, v in phases.items()}},
            "capacities": out}


SIZING_SIZES = (125, 250, 500, 1000, 2000, 4000)


def sizing_curve():
    """Working set, hit ratio curve per policy, the knee, and memory per entry."""
    trace = zipf_trace(60_000, 10_000, 0.9, seed=11)
    lru = sizing.lru_hit_ratio_curve(trace, SIZING_SIZES)
    curves = {"lru": {str(k): round(v, 4) for k, v in lru.items()}}
    for name, factory in (("lfu", LFUCache), ("tinylfu", TinyLFUCache)):
        curves[name] = {str(size): round(sizing.simulated_hit_ratio(trace, lambda s=size: factory(s)), 4)
                        for size in SIZING_SIZES}
    windows = sizing.working_set_sizes(trace, 10_000)
    key_bytes, value_bytes = 16, 1024
    redis = sizing.redis_entry_bytes(key_bytes, value_bytes)
    memcached = sizing.memcached_entry_bytes(key_bytes, value_bytes)
    return {
        "workload": {"requests": len(trace), "keys": 10_000, "zipf_s": 0.9, "seed": 11},
        "working_set": {
            "distinct_keys_per_10k_requests": windows,
            "distinct_keys_total": len(set(trace)),
            "keys_for_share": {f"{int(p * 100)}%": sizing.keys_for_share(trace, p) for p in (0.5, 0.8, 0.9, 0.95)},
        },
        "hit_ratio_curve": curves,
        "lru_gain_per_doubling": [round(g, 4) for g in sizing.gain_per_doubling(lru)],
        "size_for_target": {f"{int(t * 100)}%": {name: sizing.size_for_target(
            {int(k): v for k, v in curve.items()}, t) for name, curve in curves.items()} for t in (0.5, 0.7)},
        "memory_per_entry": {
            "key_bytes": key_bytes, "value_bytes": value_bytes,
            "redis_bytes": redis, "memcached_chunk_bytes": memcached,
            "redis_10m_entries_gib": round(sizing.cache_memory_bytes(10_000_000, redis) / 2**30, 2),
        },
    }


def sharding_moves():
    """Key movement when nodes join or leave (ring vs modulo) and per-node load under Zipf."""
    keys = [f"k{i}" for i in range(20_000)]
    four = [f"cache-{i}" for i in range(4)]
    five = four + ["cache-4"]
    ring4, ring5 = sharded.HashRing(four), sharded.HashRing(five)
    ring3 = sharded.HashRing(four[:3])
    trace = zipf_trace(50_000, 20_000, 0.99, seed=5)
    load = sharded.load_by_node(trace, ring4)
    hottest = "k0"  # rank 0 of the Zipf distribution
    return {
        "keys": len(keys),
        "add_fifth_node": {
            "ring": round(sharded.moved_fraction(keys, ring4, ring5), 4),
            "modulo": round(sharded.moved_fraction(keys, sharded.ModuloRouter(four), sharded.ModuloRouter(five)), 4),
        },
        "lose_one_of_four": {
            "ring": round(sharded.moved_fraction(keys, ring4, ring3), 4),
            "modulo": round(sharded.moved_fraction(keys, sharded.ModuloRouter(four),
                                                   sharded.ModuloRouter(four[:3])), 4),
        },
        "ring_key_share": {n: round(c / len(keys), 4) for n, c in sharded.load_by_node(keys, ring4).items()},
        "zipf_request_share": {n: round(c / len(trace), 4) for n, c in load.items()},
        "hottest_key": {"key": hottest, "node": ring4.node_for(hottest),
                        "request_share": round(trace.count(hottest) / len(trace), 4)},
    }


def load_simulation():
    """The tables printed by ``make load-test`` (virtual clock)."""
    return simulation.run_all()


#: name -> function; one golden file per entry.
SCENARIOS = {
    "lru_script": lru_script,
    "lfu_script": lfu_script,
    "ttl_script": ttl_script,
    "hit_ratios": hit_ratios,
    "write_policy_costs": write_policy_costs,
    "ttl_jitter_deadlines": ttl_jitter_deadlines,
    "consistency_races": consistency_races,
    "admission": admission,
    "sizing_curve": sizing_curve,
    "sharding_moves": sharding_moves,
    "load_simulation": load_simulation,
}
