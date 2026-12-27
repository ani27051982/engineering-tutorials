"""Named regressions for the "Going deeper" code: each test is a bug that was
made (or is easy to make) and must not come back. The bug is in the name.

Author: Animesh Kumar Dubey
"""

import os
import subprocess
import sys
import threading
from pathlib import Path

import pytest

from caching import consistency as c
from caching.http_service import ProductCatalogService, _make_handler
from caching.metrics import Histogram, Registry
from caching.lru import LRUCache
from caching.sharded import HashRing, ShardedCache
from caching.simulation import SimConfig, simulate
from caching.tinylfu import CountMinSketch, TinyLFUCache, stable_hash64
from caching.ttl import TTLCache
from caching.write_policies import FakeDatabase

pytestmark = pytest.mark.regression

FOLDER = Path(__file__).resolve().parents[2]


def test_sketch_hash_is_stable_across_processes():
    """Bug: indexing the sketch with built-in ``hash()`` changed with
    PYTHONHASHSEED, so hit ratios (and golden files) differed on every run."""
    code = "from caching.tinylfu import stable_hash64; print(stable_hash64('product:42'))"
    outputs = set()
    for seed in ("1", "2"):
        env = dict(os.environ, PYTHONHASHSEED=seed, PYTHONPATH=str(FOLDER))
        outputs.add(subprocess.run([sys.executable, "-c", code], env=env, capture_output=True, text=True,
                                   check=True).stdout.strip())
    assert outputs == {str(stable_hash64("product:42"))}


def test_tiny_sketch_for_small_cache_is_not_all_collisions():
    """Bug: sizing the sketch to the capacity gave a 2-entry cache 2 counters per
    row, so every key shared counters and a popular newcomer could not get in."""
    cache = TinyLFUCache(2)
    assert cache.sketch.width >= 64
    cache.put("a", 1)
    cache.put("b", 2)
    for _ in range(3):
        cache.get("c")
    cache.put("c", 3)
    assert "c" in cache


def test_tinylfu_counts_access_on_get_only_not_on_fill():
    """Bug: counting both the miss (get) and the fill (put) doubled every
    newcomer's frequency, so one-hit wonders beat genuinely warm keys."""
    cache = TinyLFUCache(64)
    cache.get("x")
    cache.put("x", 1)
    assert cache.sketch.estimate("x") == 1


def test_sketch_halving_keeps_additions_consistent():
    """Bug: resetting ``additions`` to 0 instead of halving it made the next
    reset come twice as late as the counters suggested."""
    sketch = CountMinSketch(64, sample_size=8)
    for i in range(8):
        sketch.increment(f"k{i}")
    assert sketch.resets == 1 and sketch.additions == 4


def test_versioned_set_rejects_older_version_after_reordered_invalidation():
    """Bug: storing the latest invalidation instead of the maximum let a late,
    older invalidation lower the tombstone and re-admit a stale fill."""
    cache = c.CacheServer()
    cache.invalidate("k", 5)
    cache.invalidate("k", 4)
    assert not cache.set_if_newer("k", "old", 4)


def test_versioned_set_accepts_current_version_after_plain_delete():
    """Bug: refusing a fill whose version equals the cached one meant that,
    after a plain delete, the current row could never be cached again."""
    cache = c.CacheServer()
    assert cache.set_if_newer("k", "v1", 1)
    cache.delete("k")
    assert cache.set_if_newer("k", "v1", 1) and cache.get("k") == "v1"


def test_lease_invalidated_by_delete_rejects_stale_fill():
    """Bug: a delete that removed the value but left the lease in place let
    the reader that read the old row fill it after the write."""
    cache = c.CacheServer()
    _, token = cache.lease_get("k")
    cache.delete("k")
    assert not cache.lease_set("k", "old", token)


def test_histogram_quantile_of_single_sample():
    """Bug: interpolating between ranks returned 0 for p50 of one sample."""
    h = Histogram("x", "x")
    h.observe(0.25)
    assert h.percentiles() == {"p50": 0.25, "p95": 0.25, "p99": 0.25}
    assert Histogram("y", "y").quantile(0.99) == 0.0


def test_prometheus_label_values_are_escaped():
    """Bug: a quote or newline in a label value (a path, an error message)
    broke the exposition format and the whole scrape failed."""
    reg = Registry()
    reg.counter("errors_total", "errors", ("kind",)).inc(kind='bad "x"\nline')
    assert 'errors_total{kind="bad \\"x\\"\\nline"} 1' in reg.expose()


def test_consistent_hash_node_removal_moves_only_its_keys():
    """Bug: rebuilding the ring from a list re-numbered the virtual nodes, so
    removing one node reshuffled keys between the survivors too."""
    ring = HashRing(["a", "b", "c", "d"])
    owners = {f"k{i}": ring.node_for(f"k{i}") for i in range(3000)}
    ring.remove_node("b")
    assert all(ring.node_for(k) == n for k, n in owners.items() if n != "b")


def test_node_that_joins_can_be_asked_at_once():
    """Bug: a joining node was on the ring before its cache existed (and a
    failing one left the ring first), so readers got a KeyError meanwhile."""
    keys = [f"k{i}" for i in range(500)]
    cache = None

    def factory(capacity):
        if cache is not None:  # in the middle of add_node("n2")
            for k in keys:
                cache.get(k)
        return LRUCache(capacity)

    cache = ShardedCache(["n0", "n1"], 1_000, factory=factory)
    for k in keys:
        cache.put(k, k)
    cache.add_node("n2")

    errors, stop = [], threading.Event()

    def reader():
        while not stop.is_set():
            for k in keys:
                try:
                    cache.get(k)
                except Exception as exc:  # noqa: BLE001 - any error is the bug
                    errors.append(exc)
                    return

    interval = sys.getswitchinterval()
    sys.setswitchinterval(1e-6)  # switch threads often, so the old gap would show
    threads = [threading.Thread(target=reader) for _ in range(3)]
    try:
        for t in threads:
            t.start()
        for _ in range(60):
            cache.fail_node("n2")
            cache.add_node("n2")
    finally:
        stop.set()
        for t in threads:
            t.join()
        sys.setswitchinterval(interval)
    assert errors == []


def test_old_copy_does_not_come_back_when_a_joined_node_fails():
    """Bug: the old owner kept its copy of a key that moved to a new node. It
    missed the later deletes and was served again when the new node failed."""
    cache = ShardedCache(["n0", "n1"], 1_000)
    keys = [f"k{i}" for i in range(300)]
    for k in keys:
        cache.put(k, "v1")
    cache.add_node("n2")
    for k in keys:
        cache.delete(k)  # the rows have changed
    cache.fail_node("n2")
    assert [k for k in keys if cache.get(k) is not None] == []


def test_http_handler_disables_nagle_so_keep_alive_is_not_delayed():
    """Bug: with Nagle on, the body (a second write after the headers) waited
    for the client's delayed ACK, about 40 ms per keep-alive request."""
    service = ProductCatalogService(FakeDatabase(), TTLCache(ttl=1))
    assert _make_handler(service).disable_nagle_algorithm is True


def test_simulation_retry_waits_in_queue_behind_earlier_arrivals():
    """Bug: a retry scheduled 30 ms ahead grabbed a database connection at once,
    ahead of requests that really arrived earlier, which inflated errors when
    a retry budget was on. Retries are now events in time order, so with a
    budget the database load stays close to the no-retry run."""
    base = dict(qps=40_000, warmup_s=0.5, duration_s=1.0, keys=5_000, cache_entries=150, db_failure_rate=0.05)
    calm = simulate(SimConfig("calm", **base))
    budget = simulate(SimConfig("budget", retries=2, retry_budget=0.1, **base))
    assert budget["error_rate"] <= calm["error_rate"] + 0.01
