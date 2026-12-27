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
from scaling.catalog import Catalog, OutOfStock, stripe_of
from scaling.clock import FakeClock, SystemClock
from scaling.cluster import Failure, Setup, cache_walk, run
from scaling.cores import CoreModel, fitted, measure, scaling_curve
from scaling.cost import app_capacity, instance, plan_horizontal, plan_vertical
from scaling.machine import Workload, capacity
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
    sorted stripe order. The first half looks at the order of the locks themselves: threads alone would
    rarely meet at the bad moment. The second half runs crossing orders and needs them to finish."""
    x, y = "p0", "p1"
    assert stripe_of(x, 8) > stripe_of(y, 8)  # so item order and stripe order differ
    taken = []

    class Recorded:
        def __init__(self, index):
            self.index, self.lock = index, threading.Lock()

        def acquire(self, *args, **kwargs):
            taken.append(self.index)
            return self.lock.acquire(*args, **kwargs)

        def release(self):
            self.lock.release()

    one = Catalog(ReplicatedStore(FakeClock(0), ()), stripes=8)
    one.locks._locks = [Recorded(i) for i in range(8)]
    for p in (x, y):
        one.put_product(p, p, 1, 10)
    for items in ([(x, 1), (y, 1)], [(y, 1), (x, 1)]):
        taken.clear()
        one.place_order(items)
        assert taken == sorted({stripe_of(x, 8), stripe_of(y, 8)})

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


def test_stock_never_negative_under_concurrent_orders():
    """Bug: check stock and decrement it without holding the product's lock (or with a lock per
    request instead of per product). Two orders for the last units both pass the check and the
    product is oversold. With the stripes, exactly the stock is sold. (Conditional writes are off here, so
    that the stripes alone have to do it on this one node.)"""
    clock = FakeClock(0)
    catalog = Catalog(ReplicatedStore(clock, ()), stripes=4, work_s=0.0001, conditional_writes=False)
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
    B keeps serving the old price forever. The TTL bounds that staleness. (Hash routing avoids it for writes
    of one product; an order for two products runs on the node of one of them.)"""
    clock = FakeClock(0)
    cache = LocalCache(10, 1_000, clock)
    cache.put("p1", "old")
    clock.advance(999)
    assert cache.get("p1") == "old"
    clock.advance(1)
    assert cache.get("p1") is None


def _pause_after_the_stock_is_read(store, other):
    """Run ``other`` once, between the first order's check of the stock and its write."""
    read = store.read_primary

    def read_primary(key):
        result = read(key)
        store.read_primary = read
        other()
        return result

    store.read_primary = read_primary


def test_two_app_nodes_must_not_oversell_the_same_stock():
    """Bug: rely on the stripe locks after scaling out. They live in one process: a second app node has
    its own, reads the same stock and writes over the first node's order. The primary has to refuse the
    write of an order whose product changed since it was read."""
    store = ReplicatedStore(FakeClock(0), ())
    node_a, node_b = Catalog(store), Catalog(store)
    node_a.put_product("p1", "lamp", 2_500, 3)
    _pause_after_the_stock_is_read(store, lambda: node_b.place_order([("p1", 2)]))
    with pytest.raises(OutOfStock):
        node_a.place_order([("p1", 2)])
    assert store.read_primary("p1").value["stock"] == 1


def test_many_app_nodes_sell_exactly_the_stock():
    """The same bug with four nodes, crossing two-product orders and a price edit in the middle of it all."""
    store = ReplicatedStore(FakeClock(0), ())
    nodes = [Catalog(store, work_s=0.0001) for _ in range(4)]
    for p in ("a", "b"):
        nodes[0].put_product(p, p, 1, 25)
    sold = []

    def buyer(i):
        for j in range(10):
            try:
                sold.append(nodes[(i + j) % 4].place_order([("a", 1), ("b", 1)] if i % 2 else [("b", 1), ("a", 1)]))
            except OutOfStock:
                pass
            nodes[i % 4].edit_product("a", 1 + j)

    threads = [threading.Thread(target=buyer, args=(i,), daemon=True) for i in range(8)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(timeout=60)
    assert not any(t.is_alive() for t in threads)
    assert len(sold) == 25
    assert [store.read_primary(p).value["stock"] for p in ("a", "b")] == [0, 0]
    assert len({order.order_id for order in sold}) == 25  # a counter per node would give the same id twice


def test_price_edit_must_not_bring_sold_units_back():
    """Bug: a price change that writes the whole product with the stock its editor read earlier. Orders
    placed in between are undone and their units are sold a second time."""
    store = ReplicatedStore(FakeClock(0), ())
    node_a, node_b = Catalog(store), Catalog(store)
    node_a.put_product("p1", "kettle", 1_999, 5)
    _pause_after_the_stock_is_read(store, lambda: node_b.place_order([("p1", 4)]))
    product, _ = node_a.edit_product("p1", 1_799)
    assert product == {"id": "p1", "name": "kettle", "price_cents": 1_799, "stock": 1}
    with pytest.raises(OutOfStock):
        node_b.place_order([("p1", 5)])


def test_a_replica_or_a_failover_never_has_half_an_order():
    """Bug: one log entry per product of an order. A replica promoted between the two entries keeps the
    stock of the first product reduced and that of the second not. One order is one entry."""

    class TickingClock(FakeClock):
        def now_ms(self):
            self.advance(1)  # every look at the clock is a little later, as on a real machine
            return super().now_ms()

    clock = TickingClock(0)
    store = ReplicatedStore(clock, (50.0,))
    catalog = Catalog(store)
    for p in ("a", "b"):
        catalog.put_product(p, p, 1, 10)
    clock.advance(1_000)
    before = store.primary_lsn
    order = catalog.place_order([("a", 1), ("b", 1)])
    assert order.lsn == store.primary_lsn == before + 1
    while store.applied_lsn(0) == before:
        pass
    store.promote(0)
    assert [store.read_primary(p).value["stock"] for p in ("a", "b")] == [9, 9]


def test_system_clock_must_not_follow_the_wall_clock_back(monkeypatch):
    """Bug: replica lag and TTLs measured with the wall clock. When NTP sets it back, the log times are out
    of order, replicas look empty and cache entries live on. The server's clock is monotonic."""
    wall = iter(range(2_000_000_000_000_000_000, 0, -10_000_000_000))  # each look is 10 s earlier
    monkeypatch.setattr("time.time_ns", lambda: next(wall))
    monkeypatch.setattr("time.time", lambda: next(wall) / 1e9)
    clock = SystemClock()
    times = [clock.now_ms() for _ in range(5)]
    assert times == sorted(times)


def test_write_heavy_capacity_counts_the_cpu_of_the_orders():
    """Bug: take the cores limit of a 50% orders mix from the curve measured at 10% orders. Orders cost
    almost twice the CPU and hold the lock five times as long, so the cores run out long before that,
    and the plan blames the disk."""
    box = instance("gp.8xlarge")
    measured = measure(box.vcpus, 64, CoreModel(write_share=0.5))["throughput_per_s"]
    planned = capacity(box, Workload(write_share=0.5))
    assert planned["bottleneck"] == "cores"
    assert planned["capacity_per_s"] == pytest.approx(measured, rel=0.05)


def test_the_fit_promises_too_much_beyond_the_measured_cores():
    """Bug: read a 64 or 128 core box off a fit that was measured up to 32 cores. The lock of the hottest
    stripe is full only past 32 cores, so the fit has no peak while the box itself gets slower."""
    fit, measured = fitted(64), {n: measure(n, 64)["throughput_per_s"] for n in (32, 64, 128)}
    assert fit.predict(32) == pytest.approx(measured[32], rel=0.02)
    assert fit.predict(64) > 1.3 * measured[64]
    assert fit.predict(128) > 3 * measured[128]
    assert measured[128] < measured[32]


@pytest.mark.parametrize("rps", [2_000, 40_000, 120_000, 400_000, 1_000_000])
def test_every_replica_has_room_to_apply_every_order(rps):
    """Bug: divide the cost of applying the orders over the replicas. Each replica applies all of them, so
    at 400,000/s (40,000 orders/s) the applies alone take 20 cores of a 16-core replica: it falls behind
    for ever, and adding replicas does not help."""
    plan = plan_horizontal(rps)
    count, _, name = plan["db"].split(" + ")[-1].split()[:3]
    active = int(count) - 1  # one spare
    reads_ms, apply_ms = rps * 0.9 * 0.15 * 0.5, rps * 0.1 * 0.5
    assert reads_ms / active + apply_ms <= 0.6 * instance(name).vcpus * 1_000


def test_a_dead_box_sends_no_more_answers():
    """Bug in the simulation: a request whose database answer came back after its app box had crashed was
    counted as served, so the dead box still served requests in the second after the crash."""
    rows = run(Setup("v", 1, 8, 64, 2_000), [(6_000, 500.0)] * 2, warmup_requests=5_000,
               failure=Failure(at_ms=500.0, failover_ms=1_000.0))
    assert rows[1]["error_rate"] == 1.0 and rows[1]["throughput_per_s"] == 0
    assert 0 < rows[0]["error_rate"] < 0.01
