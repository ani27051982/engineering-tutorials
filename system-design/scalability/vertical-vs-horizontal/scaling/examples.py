"""The five worked examples. Each returns plain data; the golden files and the README come from them.

1. :func:`vertical_scaling`: one box from 1 to 32 cores, global lock against striped
   locks (and a flash sale), Amdahl and USL fitted to the measurements, and which of
   cores, disk and network runs out first on each instance size.
2. :func:`horizontal_scaling`: N replicas behind a load balancer; cache hit rate per
   node with round robin against hash routing; where the bottleneck moves (app tier,
   shared primary, replicas, shards); coordination cost per write and per order.
3. :func:`partitioning`: going from 4 to 5 nodes with modulo hashing, consistent
   hashing and fixed slots; balance, data moved, and a hot product.
4. :func:`consistency`: one primary against asynchronous replicas: stale reads,
   read-your-writes, monotonic reads, writes lost on failover, and the lost update
   that a lock prevents on one node and only a conditional write prevents on several.
5. :func:`cost_and_availability`: the price table and its cliff, plans at four loads,
   availability in nines, and the capacity plan of a large deployment.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import contextlib
import functools
import random

from scaling import availability
from scaling.catalog import Catalog, OutOfStock
from scaling.clock import FakeClock
from scaling.cluster import Setup, Traffic, cache_walk
from scaling.cores import CoreModel, fitted, scaling_curve, zipf_cumulative
from scaling.cost import PRICE_TABLE, advise, capacity_plan, price_cliff
from scaling.machine import Workload, capacity
from scaling.routing import ConsistentHashRing, ModuloRouter, SlotRouter, moved_share
from scaling.store import ReplicatedStore

# ---------------------------------------------------------------------------
# 1. Vertical
# ---------------------------------------------------------------------------


def vertical_scaling() -> dict:
    """One box, more cores: measured throughput, the fits, and the machine's other limits."""
    curves = {
        "global_lock": scaling_curve(1),
        "striped_64": scaling_curve(64),
        "striped_64_flash_sale": scaling_curve(64, CoreModel(hot_share=0.3)),
    }
    g = fitted(1)
    amd = curves["global_lock"]["amdahl"]
    boxes = [b for b in PRICE_TABLE if b.vcpus <= 128]
    machines = []
    for box in boxes:
        read_heavy = capacity(box, Workload(), stripes=64)
        machines.append({
            "box": box.name,
            "vcpus": box.vcpus,
            "memory_gb": box.memory_gb,
            "cache_hit_rate": read_heavy["cache_hit_rate"],
            "global_lock_cores_per_s": round(g.predict(box.vcpus), 0),
            "striped_cores_per_s": read_heavy["limits_per_s"]["cores"],
            "disk_per_s": read_heavy["limits_per_s"]["disk"],
            "network_per_s": read_heavy["limits_per_s"]["network"],
            "read_heavy_capacity_per_s": read_heavy["capacity_per_s"],
            "read_heavy_bottleneck": read_heavy["bottleneck"],
            "write_heavy_capacity_per_s": capacity(box, Workload(write_share=0.5))["capacity_per_s"],
            "write_heavy_bottleneck": capacity(box, Workload(write_share=0.5))["bottleneck"],
            "usd_per_month_per_1k_rps": read_heavy["usd_per_month_per_1k_rps"],
        })
    return {
        "curves": curves,
        "global_lock_at_64_cores": {
            "usl_predicts_per_s": round(g.predict(64), 0),
            "amdahl_predicts_per_s": round(amd["lam"] * 64 / (1 + amd["sigma"] * 63), 0),
        },
        "machines": machines,
    }


# ---------------------------------------------------------------------------
# 2. Horizontal
# ---------------------------------------------------------------------------


@functools.lru_cache(maxsize=4)
def _traffic_share(nodes: int, routing: str, products: int = 200_000, s: float = 0.9) -> float:
    """Busiest node's share of traffic divided by the mean share (1.0 = perfectly even)."""
    cum = zipf_cumulative(products, s)
    total = cum[-1]
    names = [f"app-{i}" for i in range(nodes)]
    router = ConsistentHashRing(names, vnodes=64) if routing == "consistent_hash" else SlotRouter(names, 1024)
    share = dict.fromkeys(names, 0.0)
    prev = 0.0
    for i, c in enumerate(cum):
        share[router.route(f"p{i:06d}")] += (c - prev) / total
        prev = c
    return max(share.values()) * nodes


def _stage(name: str, nodes: int, routing: str, hit: float, shards: int = 1, replicas: int = 0,
           traffic: Traffic = Traffic(), node_cores: int = 4, db_cores: int = 8) -> dict:
    w = traffic.write_share
    miss_reads = (1 - w) * (1 - hit)
    app_imbalance = _traffic_share(nodes, routing) if routing == "consistent_hash" and nodes > 1 else 1.0
    shard_imbalance = _traffic_share(shards, "slots") if shards > 1 else 1.0
    app = nodes * fitted(64).predict(node_cores) / app_imbalance
    primary_ms = w * traffic.db_write_ms + (0.0 if replicas else miss_reads * traffic.db_read_ms)
    primary = shards * db_cores * 1000 / primary_ms / shard_imbalance
    limits = {"app tier": app, "db primary": primary}
    if replicas:
        replica_ms = miss_reads * traffic.db_read_ms / replicas + w * traffic.replica_apply_ms
        limits["db replicas"] = shards * db_cores * 1000 / replica_ms / shard_imbalance
    bottleneck = min(limits, key=limits.get)
    return {"stage": name, "nodes": nodes, "routing": routing, "cache_hit_rate": hit, "shards": shards,
            "replicas_per_shard": replicas, "app_imbalance": round(app_imbalance, 3),
            "shard_imbalance": round(shard_imbalance, 3),
            "limits_per_s": {k: round(v, 0) for k, v in limits.items()},
            "capacity_per_s": round(limits[bottleneck], 0), "bottleneck": bottleneck}


def horizontal_scaling() -> dict:
    """Cache hit rate per node, the moving bottleneck, and the coordination cost."""
    walks = []
    for n in (1, 2, 4, 8, 16):
        for routing in ("round_robin", "consistent_hash"):
            if n == 1 and routing == "consistent_hash":
                continue
            walks.append(cache_walk(Setup("walk", n, 4, 64, 10_000, routing)))
    # The same 80,000 cache entries in one box instead of 8 x 10,000.
    one_box = cache_walk(Setup("one box", 1, 32, 64, 80_000, "round_robin"))
    hit = {(w["nodes"], w["routing"]): w["hit_rate"] for w in walks}
    stages = [
        _stage("1 node", 1, "round_robin", hit[(1, "round_robin")]),
        _stage("4 nodes, round robin", 4, "round_robin", hit[(4, "round_robin")]),
        _stage("8 nodes, round robin", 8, "round_robin", hit[(8, "round_robin")]),
        _stage("8 nodes, hash routing", 8, "consistent_hash", hit[(8, "consistent_hash")]),
        _stage("8 nodes, hash routing, 2 read replicas", 8, "consistent_hash", hit[(8, "consistent_hash")],
               replicas=2),
        _stage("16 nodes, hash routing, 4 shards x 1 replica", 16, "consistent_hash",
               hit[(16, "consistent_hash")], shards=4, replicas=1),
        _stage("32 nodes, hash routing, 8 shards x 1 replica", 32, "consistent_hash",
               hit[(16, "consistent_hash")], shards=8, replicas=1),
    ]
    # Coordination: an order for two products spans two shards with probability ~ 1 - 1/S.
    rng = random.Random(4)
    pairs = [(f"p{rng.randrange(200_000):06d}", f"p{rng.randrange(200_000):06d}") for _ in range(10_000)]
    cross = []
    for s in (1, 2, 4, 8, 16):
        router = SlotRouter([f"db-{i}" for i in range(s)], 1024)
        share = sum(1 for a, b in pairs if router.route(a) != router.route(b)) / len(pairs)
        # one shard: 1 commit round trip (2 messages); two shards with two-phase commit:
        # prepare and commit to each participant (2 x 2 x 2 = 8 messages) and 2 forced log writes each.
        cross.append({"shards": s, "cross_shard_share": round(share, 4),
                      "messages_per_order": round(2 * (1 - share) + 8 * share, 2)})
    return {"cache_walks": walks, "one_box_same_total_memory": one_box, "stages": stages,
            "two_product_orders": cross}


# ---------------------------------------------------------------------------
# 3. Partitioning and rebalancing
# ---------------------------------------------------------------------------


def partitioning(keys: int = 100_000) -> dict:
    """Going from 4 to 5 nodes: keys moved, balance, data moved at scale, and the hot product."""
    ids = [f"p{i:06d}" for i in range(keys)]
    before_nodes = [f"node-{i}" for i in range(4)]
    schemes = {
        "hash mod N": lambda: ModuloRouter(before_nodes),
        "consistent hashing, 1 point per node": lambda: ConsistentHashRing(before_nodes, vnodes=1),
        "consistent hashing, 16 points per node": lambda: ConsistentHashRing(before_nodes, vnodes=16),
        "consistent hashing, 128 points per node": lambda: ConsistentHashRing(before_nodes, vnodes=128),
        "1,024 fixed slots": lambda: SlotRouter(before_nodes, 1024),
    }
    full_products, item_kb = 100_000_000, 2.0
    rows = []
    for name, make in schemes.items():
        router = make()
        before = {k: router.route(k) for k in ids}
        router.add_node("node-4")
        after = {k: router.route(k) for k in ids}
        counts: dict[str, int] = {}
        for owner in after.values():
            counts[owner] = counts.get(owner, 0) + 1
        moved = moved_share(before, after)
        rows.append({
            "scheme": name,
            "moved_share": round(moved, 4),
            "ideal_share": 0.2,
            "max_over_mean_after": round(max(counts.values()) / (keys / 5), 3),
            "moved_gb_at_100m_products": round(moved * full_products * item_kb / 1024 / 1024, 1),
            "new_node_share": round(counts.get("node-4", 0) / keys, 4),
        })
    slots = SlotRouter(before_nodes, 1024)
    moved_slots = slots.add_node("node-4")
    donors: dict[str, int] = {}
    original = SlotRouter(before_nodes, 1024)
    for slot in moved_slots:
        donors[original.table[slot]] = donors.get(original.table[slot], 0) + 1
    # A hot product. On a normal day it is 4% of traffic; in a flash sale 30% of all orders are for it.
    cum = zipf_cumulative(200_000, 0.9)
    total = cum[-1]
    five = SlotRouter([f"node-{i}" for i in range(5)], 1024)
    normal = dict.fromkeys(five.nodes, 0.0)
    prev = 0.0
    for i, c in enumerate(cum):
        normal[five.route(f"p{i:06d}")] += (c - prev) / total
        prev = c
    hot_home = five.route("p000000")
    sale = {n: 0.7 * share + (0.3 if n == hot_home else 0.0) for n, share in normal.items()}
    # The fix for writes: split the hot product's stock into 5 buckets that live on 5 shards
    # (an order takes one unit from any bucket; "sold out" only when all are empty).
    split = {n: 0.7 * share + 0.3 / 5 for n, share in normal.items()}
    return {
        "keys": keys,
        "rebalance_4_to_5": rows,
        "slots_moved": len(moved_slots),
        "slots_moved_from": dict(sorted(donors.items())),
        "slots_owned_after": {n: slots.owned(n) for n in slots.nodes},
        "hot_product": {
            "normal_day_traffic_share": round(cum[0] / total, 4),
            "normal_day_busiest_over_mean": round(max(normal.values()) * 5, 3),
            "flash_sale_order_share": 0.3,
            "flash_sale_busiest_over_mean": round(max(sale.values()) * 5, 3),
            "stock_split_in_5_buckets_busiest_over_mean": round(max(split.values()) * 5, 3),
        },
    }


# ---------------------------------------------------------------------------
# 4. Consistency
# ---------------------------------------------------------------------------


def _stale_reads(policy: str, delay_ms: float, sessions: int = 1_000) -> dict:
    clock = FakeClock(0)
    store = ReplicatedStore(clock, (50.0, 200.0))
    stale = primary_reads = 0
    for i in range(sessions):
        key = f"p{i % 200:06d}"
        store.write(key, {"price_cents": 1_000})
        clock.advance(300)  # let the old version reach every replica
        token = store.write(key, {"price_cents": 1_000 + i + 1})
        clock.advance(delay_ms)
        result = store.read(key, policy, min_lsn=token, session=f"s{i}")
        stale += result.value["price_cents"] != 1_000 + i + 1
        primary_reads += result.source == "primary"
        clock.advance(1_000)
    return {"policy": policy, "read_after_ms": delay_ms, "stale_reads": stale,
            "stale_share": round(stale / sessions, 4), "reads_on_primary_share": round(primary_reads / sessions, 4)}


def _time_goes_backwards(policy: str, sessions: int = 1_000) -> int:
    """Sessions that see the new price and then the old one (two reads, 20 ms apart)."""
    clock = FakeClock(0)
    store = ReplicatedStore(clock, (50.0, 200.0))
    bad = 0
    for i in range(sessions):
        key = f"q{i:06d}"
        store.write(key, 1)
        clock.advance(300)
        store.write(key, 2)
        clock.advance(60 + (i % 7) * 20)  # somewhere between the two replicas' lag
        first = store.read(key, policy, session=f"s{i}").value
        clock.advance(20)
        second = store.read(key, policy, session=f"s{i}").value
        bad += first == 2 and second == 1
        clock.advance(1_000)
    return bad


def _failover_loss(lag_ms: float, writes_per_s: int = 1_000) -> dict:
    clock = FakeClock(0)
    store = ReplicatedStore(clock, (lag_ms,))
    for _ in range(writes_per_s):
        store.write("stock", 1)
        clock.advance(1000 / writes_per_s)
    lost = store.promote(0)
    return {"replica_lag_ms": lag_ms, "writes_per_s": writes_per_s, "acknowledged_writes_lost": lost}


class _PausingStore(ReplicatedStore):
    """Runs ``pause`` once, right after a read on the primary: the moment between check and write."""

    pause = None

    def read_primary(self, key: str):
        result = super().read_primary(key)
        pause, self.pause = self.pause, None
        if pause is not None:
            pause()
        return result


def _lost_update(nodes: int, stripes: int, conditional_writes: bool) -> dict:
    """Two orders for 2 of the last 3 units; the second one arrives while the first has read but not written.

    Both go through the real ``place_order``. With two nodes the second order
    runs on the other node, which has locks of its own and the same primary.
    """
    store = _PausingStore(FakeClock(0), ())
    apps = [Catalog(store, stripes=stripes, conditional_writes=conditional_writes) for _ in range(nodes)]
    apps[0].put_product("p1", "lamp", 2_500, 3)
    accepted, waiting = 0, []

    def order(app: Catalog) -> None:
        nonlocal accepted
        with contextlib.suppress(OutOfStock):
            app.place_order([("p1", 2)])
            accepted += 1

    def second_order() -> None:
        if apps[-1].locks.busy(["p1"]):
            waiting.append(apps[-1])  # it queues for the stripe until the first order is done
        else:
            order(apps[-1])

    store.pause = second_order
    order(apps[0])
    for app in waiting:
        order(app)
    return {"nodes": nodes, "stripes": stripes, "conditional_writes": conditional_writes, "orders_accepted": accepted,
            "units_sold": 2 * accepted, "stock_left": store.read_primary("p1").value["stock"],
            "oversold_units": max(0, 2 * accepted - 3)}


def consistency() -> dict:
    """What moving reads off the single primary gives up, measured."""
    stale = [_stale_reads(p, d) for d in (10.0, 100.0, 300.0)
             for p in ("primary", "eventual", "read_your_writes", "monotonic")]
    return {
        "replica_lags_ms": [50.0, 200.0],
        "read_after_write": stale,
        "monotonic_reads": {p: _time_goes_backwards(p) for p in ("eventual", "monotonic", "primary")},
        "failover": [_failover_loss(lag) for lag in (0.0, 50.0, 200.0)],
        "lost_update": [_lost_update(1, 0, False), _lost_update(1, 1, False), _lost_update(1, 64, False),
                        _lost_update(2, 64, False), _lost_update(2, 64, True)],
    }


# ---------------------------------------------------------------------------
# 5. Cost and availability
# ---------------------------------------------------------------------------


def cost_and_availability() -> dict:
    """Price cliff, plans at four loads, availability, and the capacity plan."""
    plans = []
    for rps in (2_000, 10_000, 40_000, 120_000):
        a = advise(rps)
        plans.append({"rps": rps, "choice": a["choice"], "reasons": a["reasons"], "vertical": a["vertical"],
                      "horizontal": a["horizontal"]})
    return {
        "price_table_note": "illustrative prices shaped like public cloud on-demand lists, not a quote",
        "price_cliff": price_cliff(),
        "plans": plans,
        "availability": availability.summary(8),
        "capacity_plan": capacity_plan(),
    }
