"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import os
import subprocess
import sys
import threading

import pytest

from scaling.availability import n_plus_k, naive_product
from scaling.cache import LocalCache
from scaling.catalog import Catalog, OutOfStock, StripedLocks
from scaling.clock import FakeClock
from scaling.cluster import Setup, cache_walk
from scaling.cores import scaling_curve
from scaling.cost import app_capacity, instance, plan_horizontal, plan_vertical
from scaling.routing import ConsistentHashRing, ModuloRouter, moved_share, stable_hash
from scaling.store import ReplicatedStore
from scaling.usl import fit_amdahl, fit_usl

pytestmark = pytest.mark.regression

KEYS = [f"p{i:06d}" for i in range(20_000)]


def test_global_lock_around_the_catalogue_makes_more_cores_slower():
    """Bug: one lock around the whole catalogue. Past about 8 cores, more cores mean LESS throughput
    (every core waits for the lock and the lock's cache line bounces between them). Buying a bigger
    box makes the service slower. The fix is striped locks; if this starts passing with the global
    lock removed from the model, the lesson's main example no longer shows anything."""
    glob = {r["cores"]: r["throughput_per_s"] for r in scaling_curve(1)["rows"]}
    striped = {r["cores"]: r["throughput_per_s"] for r in scaling_curve(64)["rows"]}
    assert glob[32] < glob[16] < glob[8]
    assert striped[32] > striped[16] > striped[8]


def test_amdahl_fit_cannot_show_the_retrograde_region():
    """Bug: capacity planning with Amdahl's law. Amdahl only flattens out; it never predicts the drop
    that the measured curve shows, so it tells you 32 cores beat 8 when they do not. Fit the USL
    (it has the coherence term kappa) and check its peak."""
    rows = scaling_curve(1)["rows"]
    ns = [r["cores"] for r in rows]
    xs = [r["throughput_per_s"] for r in rows]
    amd, u = fit_amdahl(ns, xs), fit_usl(ns, xs)
    assert amd.predict(32) > amd.predict(8)  # Amdahl's wrong answer
    assert u.predict(32) < u.predict(8)  # the USL's right one
    assert 8 <= u.peak_n <= 16
    assert u.r2 > amd.r2 + 0.3


def test_routing_must_not_use_pythons_salted_hash():
    """Bug: ``hash(key) % N`` with Python's built-in hash. String hashing is salted per process
    (PYTHONHASHSEED), so two app replicas, or one replica after a restart, send the same product
    to different nodes and every cache is cold. Routing uses md5, the same everywhere."""
    code = ("from scaling.routing import ConsistentHashRing;"
            "r = ConsistentHashRing(['a', 'b', 'c'], 64);"
            "print([r.route(f'p{i}') for i in range(50)], hash('p1'))")
    outputs = []
    for seed in ("1", "2"):
        env = {**os.environ, "PYTHONHASHSEED": seed}
        out = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, env=env, check=True,
                             cwd=os.path.dirname(os.path.dirname(os.path.dirname(__file__))))
        outputs.append(out.stdout.rsplit(" ", 1))
    assert outputs[0][0] == outputs[1][0]  # same routes in both processes
    assert outputs[0][1] != outputs[1][1]  # while the built-in hash differs
    assert stable_hash("p1") == stable_hash("p1")


def test_modulo_routing_moves_most_keys_when_a_node_is_added():
    """Bug: shard by ``hash % N``. Going from 4 to 5 nodes moves about 80% of keys (every cache
    goes cold at once, the database takes the full read load). Consistent hashing moves about 20%."""
    mod = ModuloRouter(["a", "b", "c", "d"])
    ring = ConsistentHashRing(["a", "b", "c", "d"], 128)
    before_mod = {k: mod.route(k) for k in KEYS}
    before_ring = {k: ring.route(k) for k in KEYS}
    mod.add_node("e")
    ring.add_node("e")
    assert moved_share(before_mod, {k: mod.route(k) for k in KEYS}) > 0.75
    assert moved_share(before_ring, {k: ring.route(k) for k in KEYS}) < 0.26


def test_round_robin_cache_hit_rate_falls_as_nodes_are_added():
    """Bug: scale out stateless nodes with a local cache behind round robin and expect the same hit
    rate. Each node sees every product, so each caches the same hot set: the hit rate per node falls
    as nodes are added, and the database load goes UP with the node count. Route by product."""
    def hit(nodes, routing):
        return cache_walk(Setup("x", nodes, 4, routing=routing, cache_items=2_000), requests=6_000,
                          warmup_requests=6_000)["hit_rate"]
    rr1, rr8 = hit(1, "round_robin"), hit(8, "round_robin")
    ch8 = hit(8, "consistent_hash")
    assert rr8 < rr1 - 0.05
    assert ch8 > rr1


def test_read_after_write_on_replica_is_stale_without_lsn_token():
    """Bug: move reads to replicas and keep the client code. A shopper who just changed a price (or
    placed an order) reads it back from a replica that is 50 to 200 ms behind and sees the old one.
    Pass the write's LSN and read from a replica that has applied it, or from the primary."""
    clock = FakeClock(0)
    store = ReplicatedStore(clock, (50.0, 200.0))
    store.write("p1", "old")
    clock.advance(300)
    token = store.write("p1", "new")
    clock.advance(10)
    assert store.read("p1", "eventual").value == "old"
    assert store.read("p1", "read_your_writes", min_lsn=token).value == "new"


def test_multi_product_orders_take_stripes_in_order():
    """Bug: lock the stripes of an order in the order the items arrive. Order A (x then y) and order
    B (y then x) each hold one stripe and wait for the other forever. Locks are always taken in
    sorted stripe order; this test runs crossing orders from many threads and needs them to finish."""
    clock = FakeClock(0)
    catalog = Catalog(ReplicatedStore(clock, ()), stripes=8)
    pids = [f"p{i}" for i in range(6)]
    for p in pids:
        catalog.put_product(p, p, 1, 10_000)

    def worker(i):
        for j in range(300):
            a, b = pids[(i + j) % 6], pids[(i + 2 * j + 1) % 6]
            if a != b:
                catalog.place_order([(a, 1), (b, 1)] if i % 2 else [(b, 1), (a, 1)])

    threads = [threading.Thread(target=worker, args=(i,), daemon=True) for i in range(8)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(timeout=20)
    assert not any(t.is_alive() for t in threads), "deadlock between crossing multi-product orders"
    locks = StripedLocks(8)
    assert locks.indexes(["p5", "p0", "p3"]) == sorted(locks.indexes(["p5", "p0", "p3"]))


def test_stock_never_negative_under_concurrent_orders():
    """Bug: check stock and decrement it without holding the product's lock (or with a lock per
    request instead of per product). Two orders for the last units both pass the check and the
    product is oversold. With the stripes, exactly the stock is sold."""
    clock = FakeClock(0)
    catalog = Catalog(ReplicatedStore(clock, ()), stripes=4, work_s=0.0001)
    catalog.put_product("last", "last units", 1, 25)
    sold = []

    def buyer():
        for _ in range(10):
            try:
                catalog.place_order([("last", 1)])
                sold.append(1)
            except OutOfStock:
                pass

    threads = [threading.Thread(target=buyer) for _ in range(8)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(timeout=20)
    assert len(sold) == 25
    assert catalog.store.read_primary("last").value["stock"] == 0


def test_availability_of_n_plus_one_is_not_the_product_of_availabilities():
    """Bug: multiply the availability of all N + 1 nodes as if all were needed. That says more boxes
    mean LESS availability. With one spare the tier is down only when two nodes are down at once."""
    node = 1 - n_plus_k(8, 1)["node_unavailability"]
    assert naive_product(9, node) < node  # the wrong formula: worse than one box
    assert n_plus_k(8, 1)["availability"] > node  # the right one: better than one box


def test_cost_of_vertical_includes_the_standby():
    """Bug: compare one big box against N + 1 small ones. A single box with no standby is down for
    hours when it fails; the fair comparison pays for its standby (and the database's)."""
    v = plan_vertical(10_000)
    assert v["app"].startswith("2 x") and v["db"].startswith("2 x")
    app_box = instance(v["app"].split()[2])
    assert v["usd_per_month"] >= 2 * app_box.usd_per_month


def test_n_plus_one_capacity_must_survive_one_node_loss():
    """Bug: size the fleet for the peak with every node up. Lose one node at peak and the rest run
    past 100% and the queue never drains. The plan keeps the target utilisation with one node gone."""
    for rps in (5_000, 20_000, 60_000):
        plan = plan_horizontal(rps)
        survivors = (plan["app_nodes"] - 1) * app_capacity(instance("gp.xlarge"))
        assert survivors * 0.6 >= rps * 0.999, rps


def test_cache_entry_must_not_outlive_its_ttl_after_a_write_elsewhere():
    """Bug: a node cache with no TTL behind round robin. A write on node A invalidates A's copy, but
    B keeps serving the old price forever. The TTL bounds that staleness (and hash routing removes it)."""
    clock = FakeClock(0)
    cache = LocalCache(10, 1_000, clock)
    cache.put("p1", "old")
    clock.advance(999)
    assert cache.get("p1") == "old"
    clock.advance(1)
    assert cache.get("p1") is None
