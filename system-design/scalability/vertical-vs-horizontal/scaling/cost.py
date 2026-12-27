"""What each way of scaling costs: an illustrative price table, plans per load, and a decision guide.

**The prices are illustrative.** They are shaped like public-cloud on-demand
price lists (a general-purpose family whose price per vCPU is flat from 2 to
96 vCPUs, then high-memory "scale-up" machines whose price per vCPU is two to
five times higher), rounded, and not a quote from any provider. Use the
shape, not the numbers: within a family, one big box and many small ones cost
the same per vCPU; the cliff is at the top, where only a few machine types
are left and you pay for memory you may not need.

:func:`plan_vertical` sizes one box (plus a standby of the same size, because
one box is a single point of failure) and :func:`plan_horizontal` sizes N
small boxes plus one spare (**N+1**: lose any one and the rest still carry
the load at the target utilisation). Both add the database tier: the vertical
plan runs it on its own big box with a standby, the horizontal plan on a
primary with read replicas. Replicas share the reads, but **each one applies
every order**, so more replicas never help with orders: as orders grow the
replicas need bigger boxes, and past the biggest primary the answer is to
shard. :func:`advise` turns the numbers into the decision guide of the README.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math

from scaling.cores import CoreModel, fitted
from scaling.machine import Instance

#: Illustrative on-demand prices (USD per hour), shaped like a cloud price list; not a quote.
PRICE_TABLE: tuple[Instance, ...] = (
    Instance("gp.large", 2, 8, 3_000, 0.75, 0.096),
    Instance("gp.xlarge", 4, 16, 6_000, 1.25, 0.192),
    Instance("gp.2xlarge", 8, 32, 12_000, 2.5, 0.384),
    Instance("gp.4xlarge", 16, 64, 20_000, 5.0, 0.768),
    Instance("gp.8xlarge", 32, 128, 40_000, 10.0, 1.536),
    Instance("gp.16xlarge", 64, 256, 60_000, 20.0, 3.072),
    Instance("gp.24xlarge", 96, 384, 80_000, 25.0, 4.608),
    Instance("hm.32xlarge", 128, 2_048, 100_000, 50.0, 13.338, "high memory"),
    Instance("hm.56xlarge", 224, 6_144, 160_000, 100.0, 46.40, "high memory"),
    Instance("hm.112xlarge", 448, 12_288, 260_000, 100.0, 109.20, "high memory"),
)

SMALL = "gp.xlarge"  # the horizontal building block: 4 vCPUs
TARGET_UTILISATION = 0.6  # headroom for spikes, deploys and a failed neighbour
DB_READ_MS = 0.5  # database cost of one cache-miss read (per core)
DB_WRITE_MS = 2.5  # database cost of one order (per core): log, fsync, indexes
DB_APPLY_MS = 0.5  # cost for a replica to apply one order from the log; every replica applies every order
LB_USD_PER_MONTH = 25.0  # a managed load balancer at this traffic (illustrative)
HOURS_PER_MONTH = 730


def instance(name: str) -> Instance:
    """Look an instance type up by name."""
    for box in PRICE_TABLE:
        if box.name == name:
            return box
    raise KeyError(name)


def app_capacity(box: Instance, stripes: int = 64, write_share: float = 0.10) -> float:
    """Requests/s the catalogue app does on ``box`` at 100% (USL fit of example 1 at that share of orders).

    The fit is measured on 1 to 32 cores; for a bigger box it is an upper bound (the README, example 1).
    """
    return fitted(stripes, CoreModel(write_share=write_share)).predict(box.vcpus)


def db_cores_needed(rps: float, write_share: float, miss_rate: float, reads_on_primary: bool) -> dict:
    """Database cores for ``rps``: writes on the primary, cache-miss reads on the primary or on replicas.

    ``replica_reads`` is shared by the replicas; ``apply_per_replica`` is needed on each of them.
    """
    writes = rps * write_share
    reads = rps * (1 - write_share) * miss_rate
    primary = writes * DB_WRITE_MS / 1000 + (reads * DB_READ_MS / 1000 if reads_on_primary else 0.0)
    return {"primary": primary, "replica_reads": 0.0 if reads_on_primary else reads * DB_READ_MS / 1000,
            "apply_per_replica": writes * DB_APPLY_MS / 1000}


def plan_vertical(rps: float, stripes: int = 64, write_share: float = 0.10, miss_rate: float = 0.15) -> dict:
    """The smallest single app box (and database box) that carries ``rps`` at the target utilisation."""
    app = next((b for b in PRICE_TABLE if app_capacity(b, stripes, write_share) * TARGET_UTILISATION >= rps), None)
    db_need = db_cores_needed(rps, write_share, miss_rate, reads_on_primary=True)["primary"]
    db = next((b for b in PRICE_TABLE if b.vcpus * TARGET_UTILISATION >= db_need), None)
    if app is None or db is None:
        return {"possible": False, "rps": rps, "reason": "no single box is big enough"
                + (" for the app" if app is None else " for the database")}
    monthly = 2 * app.usd_per_month + 2 * db.usd_per_month  # active + standby, each tier
    return {
        "possible": True,
        "rps": rps,
        "app": f"2 x {app.name} (active + standby)",
        "db": f"2 x {db.name} (primary + standby)",
        "app_vcpus": app.vcpus,
        "usd_per_month": round(monthly, 2),
        "usd_per_1k_rps_month": round(monthly / (rps / 1000), 2),
        "app_utilisation": round(rps / app_capacity(app, stripes, write_share), 3),
        "capacity_after_one_failure": 0.0,  # until the standby takes over
        "blast_radius": 1.0,
        "usd_per_vcpu_hour": round(app.usd_per_vcpu_hour, 4),
        "price_family": app.family,
    }


def plan_horizontal(rps: float, stripes: int = 64, write_share: float = 0.10, miss_rate: float = 0.15,
                    node: str = SMALL, spares: int = 1) -> dict:
    """N small app nodes + ``spares`` (N+1), a database primary and enough read replicas."""
    box = instance(node)
    per_node = app_capacity(box, stripes, write_share) * TARGET_UTILISATION
    n = max(1, math.ceil(rps / per_node))
    need = db_cores_needed(rps, write_share, miss_rate, reads_on_primary=False)
    primary = next((b for b in PRICE_TABLE if b.vcpus * TARGET_UTILISATION >= need["primary"]), None)
    if primary is None:
        return {"possible": False, "rps": rps, "reason": "writes exceed the biggest primary: shard the database",
                "app_nodes": n + spares, "primary_cores_needed": round(need["primary"], 1)}
    # Replicas: the cheapest number and size that carry the reads, plus one spare. Only the reads are divided;
    # each replica applies every order, so a box that the applies alone would fill is no candidate. A box as
    # big as the primary always is one: applying an order costs less than taking it.
    reads, apply = need["replica_reads"], need["apply_per_replica"]
    options = [(b, max(1, math.ceil(reads / (b.vcpus * TARGET_UTILISATION - apply))) + 1)
               for b in PRICE_TABLE if b.vcpus * TARGET_UTILISATION > apply]
    replica, replicas = min(options, key=lambda option: round(option[0].usd_per_month * option[1], 2))
    monthly = ((n + spares) * box.usd_per_month + 2 * primary.usd_per_month + replicas * replica.usd_per_month
               + LB_USD_PER_MONTH)
    return {
        "possible": True,
        "rps": rps,
        "app": f"{n} + {spares} x {box.name}",
        "db": f"2 x {primary.name} (primary + standby) + {replicas} x {replica.name} replicas",
        "app_nodes": n + spares,
        "usd_per_month": round(monthly, 2),
        "usd_per_1k_rps_month": round(monthly / (rps / 1000), 2),
        "app_utilisation": round(rps / ((n + spares) * app_capacity(box, stripes, write_share)), 3),
        "capacity_after_one_failure": round(n / (n + spares), 3),
        "blast_radius": round(1 / (n + spares), 3),
        "usd_per_vcpu_hour": round(box.usd_per_vcpu_hour, 4),
        "price_family": box.family,
    }


def price_cliff() -> list[dict]:
    """Price per vCPU-hour along the table: flat, then the cliff."""
    base = PRICE_TABLE[0].usd_per_vcpu_hour
    return [{"box": b.name, "vcpus": b.vcpus, "memory_gb": b.memory_gb, "usd_per_hour": b.usd_per_hour,
             "usd_per_vcpu_hour": round(b.usd_per_vcpu_hour, 4),
             "x_small_box_price": round(b.usd_per_vcpu_hour / base, 2), "family": b.family}
            for b in PRICE_TABLE]


def advise(rps: float, write_share: float = 0.10, needs_ha: bool = True, global_lock: bool = False,
           strict_consistency: bool = False) -> dict:
    """The decision guide as code: which way to scale for this load, and why."""
    vertical = plan_vertical(rps, write_share=write_share)
    horizontal = plan_horizontal(rps, write_share=write_share)
    reasons: list[str] = []
    if global_lock:
        reasons.append("fix the global lock first: past about 12 cores more cores make it slower "
                       "(neither more cores nor more boxes of the same code helps as much as striping)")
    if not horizontal["possible"]:
        choice = "shard the database"
        reasons.append(horizontal["reason"])
    elif not vertical["possible"]:
        choice = "horizontal"
        reasons.append(vertical["reason"])
    elif rps <= app_capacity(instance("gp.2xlarge"), write_share=write_share) * TARGET_UTILISATION and not needs_ha:
        choice = "vertical"
        reasons.append("one small box carries it; no load balancer, no cache coordination, strong reads")
    elif strict_consistency and vertical["possible"]:
        choice = "vertical (scale the app out, keep one primary)"
        reasons.append("reads must see the latest write: keep reads on one primary and scale the stateless "
                       "app tier only")
    elif vertical["usd_per_month"] <= horizontal["usd_per_month"] * 0.9:
        choice = "vertical"
        reasons.append("a box plus a standby is cheaper here and avoids replica lag")
    else:
        choice = "horizontal"
        reasons.append("N+1 small boxes lose 1/(N+1) of capacity on a failure instead of all of it, and grow "
                       "one box at a time")
    return {"rps": rps, "choice": choice, "reasons": reasons, "vertical": vertical, "horizontal": horizontal}


def capacity_plan(daily_requests: float = 2e9, peak_factor: float = 3.0, write_share: float = 0.10,
                  miss_rate: float = 0.4, products: float = 1e8, product_kb: float = 2.0, order_kb: float = 1.5,
                  wire_kb: float = 10.0, zones: int = 3) -> dict:
    """Back-of-the-envelope numbers for a large catalogue (2 billion requests a day by default)."""
    avg = daily_requests / 86_400
    peak = avg * peak_factor
    node = instance(SMALL)
    per_node = app_capacity(node, write_share=write_share) * TARGET_UTILISATION
    app_nodes = math.ceil(peak / per_node)
    # Survive the loss of one zone: the other zones must carry the peak.
    app_nodes_zones = math.ceil(app_nodes * zones / (zones - 1))
    writes = peak * write_share
    primary_cores = writes * DB_WRITE_MS / 1000
    shard_box = instance("gp.2xlarge")
    shards = 2 ** math.ceil(math.log2(max(1.0, primary_cores / (shard_box.vcpus * TARGET_UTILISATION))))
    # Per shard: the replicas divide the reads, and each of them applies every order of the shard.
    read_cores = peak * (1 - write_share) * miss_rate * DB_READ_MS / 1000 / shards
    apply_cores = writes * DB_APPLY_MS / 1000 / shards
    replicas_per_shard = max(2, math.ceil(read_cores / (shard_box.vcpus * TARGET_UTILISATION - apply_cores)))
    orders_per_day = daily_requests * write_share
    return {
        "daily_requests": daily_requests,
        "average_per_s": round(avg, 0),
        "peak_per_s": round(peak, 0),
        "orders_per_day": orders_per_day,
        "order_storage_gb_per_day": round(orders_per_day * order_kb / 1024 / 1024, 1),
        "order_storage_tb_per_year_3_copies": round(orders_per_day * order_kb * 365 * 3 / 1024**3, 1),
        "catalogue_gb": round(products * product_kb / 1024 / 1024, 1),
        "peak_bandwidth_gbps": round(peak * wire_kb * 1024 * 8 / 1e9, 2),
        "app_nodes_at_peak": app_nodes,
        "app_nodes_survive_one_zone": app_nodes_zones,
        "app_usd_per_month": round(app_nodes_zones * node.usd_per_month, 0),
        "primary_cores_for_writes": round(primary_cores, 1),
        "shards": shards,
        "replicas_per_shard": replicas_per_shard,
        "db_boxes": shards * (2 + replicas_per_shard),
        "db_usd_per_month": round(shards * (2 + replicas_per_shard) * shard_box.usd_per_month, 0),
        "biggest_single_box_per_s": round(app_capacity(PRICE_TABLE[-1], write_share=write_share), 0),
    }
