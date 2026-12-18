"""``make load-test`` part 1: a mixed workload on 1, 4 and 16 nodes per model, on a virtual clock.

The simulation drives the **real stores**. One seeded stream of operations
(order history, product pages, top sellers, orders, reviews, also-bought, a
few reports) is run once against each model; every operation returns the
:class:`~sqlnosql.cost.Cost` its code actually produced (items read and
written per routing key). That stream of costs is then replayed on 1, 4 and
16 nodes: :class:`~sqlnosql.partitioning.Router` splits each cost over the
nodes, each node is a FIFO queue whose service time is its share of the work
(``REQUEST_MS`` per request, ``READ_MS`` per item read, ``WRITE_MS`` per item
written, doubled for transactional writes), and an operation finishes when
its slowest node does, plus one round trip per sequential step (and one more
for a distributed commit). A node whose queue is more than 100 ms long sheds
the request: that operation fails.

The stream is a steady mix at 500 operations a second plus a one-second
flash sale (t = 2 s to 3 s) of 1,500 extra orders a second. For the
wide-column model each partition key also has DynamoDB's limit of 1,000
writes a second; writes beyond it in one second are throttled (the operation
fails), which is what a bad partition key turns a flash sale into.

Reported per model and node count: completed operations per second, error
rate, p50/p95/p99 latency, the share of operations that touched more than
one node (and the distributed commits among them), the hottest node's share
of all work, the hottest partition key's share of all writes, and the
throughput the layout could carry with its busiest node at 100%.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

from sqlnosql.clock import FakeClock
from sqlnosql.cost import READ_MS, REQUEST_MS, RTT_MS, TXN_FACTOR, WRITE_MS, Cost, StoreError
from sqlnosql.domain import CATEGORIES, DAY_MS, DAYS, Zipf, generate, product_id, user_id
from sqlnosql.metrics import Histogram
from sqlnosql.models import build
from sqlnosql.partitioning import Router

#: Offered load, duration and mix (shares of operations).
RATE_PER_S = 500.0
DURATION_MS = 5_000.0
#: The flash sale: extra orders per second between these times.
SALE_RATE_PER_S = 1_500.0
SALE_FROM_MS, SALE_TO_MS = 2_000.0, 3_000.0
#: Writes per second one partition key accepts (wide-column model only).
PARTITION_WRITE_LIMIT = 1_000
MIX: tuple[tuple[str, float], ...] = (
    ("order_history", 0.36), ("product_page", 0.34), ("top_sellers", 0.06), ("place_order", 0.12),
    ("add_review", 0.05), ("also_bought", 0.065), ("revenue_report", 0.005))
QUEUE_LIMIT_MS = 100.0
NODE_COUNTS = (1, 4, 16)
SEED = 2026

#: (label, model, store options, replicated key prefixes for routing)
VARIANTS: tuple[tuple[str, str, dict, tuple[str, ...]], ...] = (
    ("sql", "sql", {}, ()),
    ("sql, product table on every node", "sql", {}, ("pr:",)),
    ("document", "document", {}, ()),
    ("wide", "wide", {}, ()),
    ("wide, bad keys", "wide", {"report_feed": "single", "gsi_shards": 1}, ()),
    ("graph", "graph", {}, ()),
)


def workload(seed: int = SEED, rate_per_s: float = RATE_PER_S, duration_ms: float = DURATION_MS) -> list[tuple]:
    """The operation stream: ``(arrival_ms, op, args)``, Poisson arrivals, Zipf users and products."""
    rng = random.Random(seed)
    users, products = Zipf(300, 0.8, rng), Zipf(120, 1.0, rng)
    ops, weights = zip(*MIX)
    out, n_orders, n_reviews = [], 0, 0

    def product() -> str:
        i = products.draw()
        return product_id(i if i % 40 != 39 else i - 1)  # the limited editions are not on sale here

    arrivals, t = [], 0.0
    while True:
        t += rng.expovariate(rate_per_s / 1_000.0)
        if t >= duration_ms:
            break
        arrivals.append((t, rng.choices(ops, weights)[0]))
    t = SALE_FROM_MS
    while True:
        t += rng.expovariate(SALE_RATE_PER_S / 1_000.0)
        if t >= min(SALE_TO_MS, duration_ms):
            break
        arrivals.append((t, "place_order"))
    arrivals.sort()
    for t, op in arrivals:
        if op == "order_history":
            args = (user_id(users.draw()),)
        elif op in ("product_page", "also_bought"):
            args = (product(),)
        elif op == "top_sellers":
            args = (CATEGORIES[rng.randrange(len(CATEGORIES))],)
        elif op == "place_order":
            n_orders += 1
            items: dict[str, int] = {}
            for _ in range(1 + (rng.random() < 0.55) + (rng.random() < 0.25)):
                items.setdefault(product(), 1 + (rng.random() < 0.3))
            args = (user_id(users.draw()), list(items.items()), f"n{n_orders:06d}", None, f"idem-{n_orders}")
        elif op == "add_review":
            n_reviews += 1
            args = (f"rn{n_reviews:06d}", user_id(users.draw()), product(), rng.randint(1, 5), None)
        else:
            args = ()
        out.append((t, op, args))
    return out


def run_stream(model: str, options: dict, stream: list[tuple]) -> list[tuple[float, str, Cost | None]]:
    """Run every operation on a fresh store of ``model``; return ``(arrival, op, cost or None on error)``."""
    start = DAYS * DAY_MS
    clock = FakeClock(start)
    store = build(model, clock=clock, **options)
    store.load(generate())
    out = []
    for t, op, args in stream:
        clock.set(start + t)
        now = int(start + t)
        if op == "place_order":
            args = (args[0], args[1], args[2], now, args[4])
        elif op == "add_review":
            args = (*args[:4], now)
        try:
            _, cost = getattr(store, op)(*args)
        except StoreError:
            cost = None
        out.append((t, op, cost))
    return out


def replay(costs: list[tuple[float, str, Cost | None]], nodes: int, replicated: tuple[str, ...] = (),
           partition_limit: int | None = None, duration_ms: float = DURATION_MS) -> dict:
    """Queue the recorded costs on ``nodes`` nodes; return the table row.

    ``partition_limit`` caps the writes each partition key takes per second
    (DynamoDB's per-partition throughput); an operation that would exceed it is
    throttled and fails.
    """
    router = Router(nodes, replicated=replicated)
    window: dict[str, tuple[int, int]] = {}  # partition key -> (second, writes in it)
    key_writes: dict[str, int] = {}
    throttled = 0
    busy_until: dict[str, float] = {}
    demand: dict[str, float] = {}
    lat = Histogram("sim_latency_ms", "simulated latency", window=None)
    ok = errors = cross = commits = writes_ok = 0
    by_op: dict[str, list[int]] = {}
    for t, op, cost in costs:
        stats = by_op.setdefault(op, [0, 0])
        if cost is None:
            errors += 1
            stats[1] += 1
            continue
        for key, (_, w) in cost.touched.items():
            key_writes[key] = key_writes.get(key, 0) + w
        if partition_limit is not None:
            sec = int(t // 1_000)
            if any(w and (window.get(k, (sec, 0))[1] if window.get(k, (sec, 0))[0] == sec else 0) + w > partition_limit
                   for k, (_, w) in cost.touched.items()):
                throttled += 1
                errors += 1
                stats[1] += 1
                continue
            for k, (_, w) in cost.touched.items():
                if w:
                    s0, c0 = window.get(k, (sec, 0))
                    window[k] = (sec, (c0 if s0 == sec else 0) + w)
        routed = router.route(cost)
        factor = TXN_FACTOR if cost.txn else 1.0
        plan = []
        shed = False
        for node, (requests, reads, writes) in routed.per_node.items():
            service = requests * REQUEST_MS + reads * READ_MS + writes * WRITE_MS * factor
            demand[node] = demand.get(node, 0.0) + service
            begin = max(t, busy_until.get(node, 0.0))
            if begin - t > QUEUE_LIMIT_MS:
                shed = True
            plan.append((node, begin, service))
        if shed:
            errors += 1
            stats[1] += 1
            continue
        finish = t
        for node, begin, service in plan:
            busy_until[node] = begin + service
            finish = max(finish, begin + service)
        lat.observe((cost.serial + routed.extra_serial) * RTT_MS + (finish - t))
        ok += 1
        stats[0] += 1
        cross += routed.cross_shard
        if cost.writes:
            writes_ok += 1
            commits += routed.distributed_commit
    total = sum(demand.values())
    hottest = max(demand.values(), default=0.0) or 1e-9
    seconds = duration_ms / 1_000.0
    offered = len(costs) / seconds
    p = lat.percentiles()
    hot_key, hot_writes = max(key_writes.items(), key=lambda kv: (kv[1], kv[0]), default=("none", 0))
    all_writes = sum(key_writes.values()) or 1  # a read-only stream has no hottest write partition
    return {
        "nodes": nodes, "ops_per_s": round(ok / seconds, 1), "errors": errors,
        "error_rate": round(errors / len(costs), 4),
        "latency_ms": {k: round(v, 2) for k, v in p.items()},
        "cross_node_share": round(cross / ok, 3) if ok else 0.0,
        "distributed_commit_share_of_writes": round(commits / writes_ok, 3) if writes_ok else 0.0,
        "hottest_node_share": round(hottest / total, 3) if total else 0.0,
        "hottest_partition": hot_key, "hottest_partition_share": round(hot_writes / all_writes, 3),
        "throttled": throttled,
        "busiest_utilisation": round(hottest / duration_ms, 2),
        "capacity_ops_per_s": round(offered * duration_ms / hottest),
        "work_ms_per_op": round(total / len(costs), 3) if costs else 0.0,
        "errors_by_op": {k: v[1] for k, v in sorted(by_op.items()) if v[1]},
    }


def run_all() -> dict:
    """Every variant on 1, 4 and 16 nodes (the golden file ``load_simulation.json``)."""
    stream = workload()
    counts: dict[str, int] = {}
    for _, op, _ in stream:
        counts[op] = counts.get(op, 0) + 1
    rows = []
    for label, model, options, replicated in VARIANTS:
        costs = run_stream(model, options, stream)
        single = [c.node_work_ms() for _, _, c in costs if c is not None]
        limit = PARTITION_WRITE_LIMIT if model == "wide" else None
        for n in NODE_COUNTS:
            rows.append({"name": label, "model": model, **replay(costs, n, replicated, limit),
                         "single_node_work_ms_per_op": round(sum(single) / len(single), 3)})
    return {"workload": {"rate_per_s": RATE_PER_S, "duration_ms": DURATION_MS, "operations": len(stream),
                         "sale_rate_per_s": SALE_RATE_PER_S, "sale_from_ms": SALE_FROM_MS, "sale_to_ms": SALE_TO_MS,
                         "partition_write_limit_per_s": PARTITION_WRITE_LIMIT,
                         "mix": dict(MIX), "operations_by_type": dict(sorted(counts.items())),
                         "queue_limit_ms": QUEUE_LIMIT_MS, "rtt_ms": RTT_MS, "request_ms": REQUEST_MS,
                         "read_ms": READ_MS, "write_ms": WRITE_MS, "txn_factor": TXN_FACTOR, "seed": SEED},
            "rows": rows}
