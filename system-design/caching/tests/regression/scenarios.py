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


#: name -> function; one golden file per entry.
SCENARIOS = {
    "lru_script": lru_script,
    "lfu_script": lfu_script,
    "ttl_script": ttl_script,
    "hit_ratios": hit_ratios,
    "write_policy_costs": write_policy_costs,
    "ttl_jitter_deadlines": ttl_jitter_deadlines,
}
