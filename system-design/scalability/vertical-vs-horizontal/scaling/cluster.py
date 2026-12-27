"""A whole deployment on a virtual clock: load balancer, app nodes with caches, database shards.

A :class:`Setup` describes one way of running the catalogue: one big box, or
N small replicas behind a load balancer; round-robin or consistent-hash
routing; one database primary, read replicas, or shards. :func:`run`
drives it with a stream of requests (Poisson arrivals, 10% orders, product
ids from a Zipf distribution) and returns, per load step, throughput, error
rate, p50/p95/p99 latency, cache hit rate and the utilisation of every tier.

It runs in three passes, which is exact for FIFO stations without feedback:

1. **Routing**, in arrival order: the real :mod:`scaling.routing` code picks
   the app node, the node's real :class:`~scaling.cache.LocalCache` decides
   hit or miss (so hit rates are measured, not assumed), an order invalidates
   the cached copies (on every node with round robin: the coordination
   cost), and the real :class:`~scaling.routing.SlotRouter` picks the
   database shard. Failed nodes, health-check delay and one client retry
   are handled here too.
2. **App nodes**: each node is ``cores`` servers in front of one FIFO queue;
   a request's service time is its CPU cost times the USL slowdown of
   example 1 at that core count (global lock or striped locks). A request
   still queued after its deadline is dropped (the client gave up).
3. **Databases**: primaries first (orders, and cache-miss reads when there are
   no replicas), then replicas (cache-miss reads, plus applying every write
   of their primary as background work). An answer that comes back to a node
   that has crashed in the meantime is an error for the client.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import functools
import heapq
import random
from collections import defaultdict
from dataclasses import dataclass, field

from scaling.cache import LocalCache
from scaling.clock import FakeClock
from scaling.cores import CoreModel, fitted, slowdown, zipf_cumulative
from scaling.metrics import Histogram
from scaling.routing import ConsistentHashRing, RoundRobin, SlotRouter


@dataclass(frozen=True)
class Setup:
    """One deployment of the catalogue."""

    name: str
    app_nodes: int = 1
    app_cores: int = 16
    stripes: int = 64  # 1 = one global lock
    cache_items: int = 40_000  # per node
    routing: str = "round_robin"  # or "consistent_hash"
    shards: int = 1
    db_cores: int = 8  # per shard primary
    replicas: int = 0  # per shard
    replica_cores: int = 8
    usd_per_month: float = 0.0

    @property
    def vertical(self) -> bool:
        """One app box (scale up), as opposed to replicas behind a load balancer."""
        return self.app_nodes == 1


@dataclass(frozen=True)
class Traffic:
    """The modelled workload and the client's patience."""

    write_share: float = 0.10
    products: int = 200_000
    zipf_s: float = 0.9
    ttl_ms: float = 30_000.0
    read_cpu_ms: float = 0.88  # one core, no contention (example 1)
    write_cpu_ms: float = 1.60
    db_read_ms: float = 0.5
    db_write_ms: float = 2.5
    replica_apply_ms: float = 0.5
    deadline_ms: float = 250.0
    retry_after_ms: float = 5.0
    slo_p99_ms: float = 25.0


@dataclass(frozen=True)
class Failure:
    """A crash of one app node at ``at_ms`` (relative to the start of the measured run)."""

    at_ms: float
    node: int = 0
    detect_ms: float = 1_000.0  # health checks: interval x failures before the node is pulled
    failover_ms: float = 2_000.0  # vertical only: the standby is promoted after this


@dataclass
class _Job:
    arrival: float
    write: bool
    node: str
    db: str | None
    step: int
    retried: bool = False
    retry_at: float | None = None  # when the retry reached a live node
    failed: bool = False  # never reached a live node
    node_done: float = 0.0
    done: float = 0.0
    dropped: bool = False


@dataclass
class _State:
    caches: dict[str, LocalCache] = field(default_factory=dict)
    lookups: list = field(default_factory=list)
    invalidations: int = 0
    writes: int = 0


def _arrivals(steps: list[tuple[float, float]], rng: random.Random, start: float) -> list[tuple[float, int]]:
    """Poisson arrivals: ``steps`` is [(rate per second, duration ms)]; returns (time, step index)."""
    out = []
    t = start
    for index, (rate, duration) in enumerate(steps):
        end = t + duration
        mean_gap = 1000.0 / rate
        while True:
            t += rng.expovariate(1.0) * mean_gap
            if t >= end:
                t = end
                break
            out.append((t, index))
    return out


def _fifo(jobs: list[tuple[float, float, float, int]], cores: int, deadline: float):
    """FIFO queue with ``cores`` servers. jobs: (arrival here, first arrival, service, id).

    Yields (id, start, finish) or (id, None, None) when the job waited past its deadline.
    """
    free = [0.0] * cores
    for here, first, service, jid in sorted(jobs):
        earliest = free[0]
        start = here if here > earliest else earliest
        if start - first > deadline:
            yield jid, None, None
            continue
        heapq.heapreplace(free, start + service)
        yield jid, start, start + service


@dataclass
class _Fleet:
    clock: FakeClock
    nodes: list[str]
    state: _State
    router: object
    pids: list[str]
    cum: tuple
    t0: float

    def draw(self, rng: random.Random) -> str:
        return self.pids[bisect.bisect_left(self.cum, rng.random() * self.cum[-1])]

    def route(self, setup: Setup, pid: str) -> str:
        return self.router.route(pid) if setup.routing == "consistent_hash" else self.router.route()


def _fleet(setup: Setup, traffic: Traffic, rng: random.Random, warmup_requests: int) -> _Fleet:
    """App nodes with caches in steady state, the load balancer's router, and the product catalogue."""
    cum = zipf_cumulative(traffic.products, traffic.zipf_s)
    pids = _product_ids(traffic.products)
    t0 = traffic.ttl_ms * 2  # the clock starts late enough to back-date the pre-warmed cache
    clock = FakeClock(0)
    nodes = [f"app-{i}" for i in range(setup.app_nodes)]
    state = _State()
    for n in nodes:
        state.caches[n] = LocalCache(setup.cache_items, traffic.ttl_ms, clock)
    router = ConsistentHashRing(nodes, vnodes=64) if setup.routing == "consistent_hash" else RoundRobin(nodes)
    fleet = _Fleet(clock, nodes, state, router, pids, cum, t0)

    # Pre-warm: each node holds the products it would hold in steady state, inserted one to two TTLs ago,
    # so they expire at spread-out times during the warm-up stream below.
    inserts = []
    room = {n: setup.cache_items for n in nodes}
    for rank, pid in enumerate(pids):
        if not any(room.values()):
            break
        for n in ([router.route(pid)] if setup.routing == "consistent_hash" else nodes):
            if room[n]:
                room[n] -= 1
                inserts.append((t0 - traffic.ttl_ms * (1 + rng.random()), rank, n, pid))
    for when, _, n, pid in sorted(inserts):
        clock.set(when)
        state.caches[n].put(pid, 1)
    # Then a stream of real traffic (reads fill, orders invalidate) brings the caches to steady state.
    gap = traffic.ttl_ms / max(1, warmup_requests)
    t = t0 - traffic.ttl_ms
    for _ in range(warmup_requests):
        t += gap
        clock.set(t)
        pid = fleet.draw(rng)
        node = fleet.route(setup, pid)
        if rng.random() < traffic.write_share:
            for n in ([node] if setup.routing == "consistent_hash" else nodes):
                state.caches[n].invalidate(pid)
        elif state.caches[node].get(pid) is None:
            state.caches[node].put(pid, 1)
    clock.set(t0)
    for cache in state.caches.values():  # count only what happens after the warm-up
        cache.hits = cache.misses = cache.invalidations = 0
    return fleet


@functools.lru_cache(maxsize=2)
def _product_ids(n: int) -> list[str]:
    return [f"p{i:06d}" for i in range(n)]


def cache_walk(setup: Setup, requests: int = 30_000, rate_per_s: float = 10_000.0, traffic: Traffic = Traffic(),
               seed: int = 3, warmup_requests: int = 40_000) -> dict:
    """Only the routing and caching of :func:`run` (no queues): hit rate and coordination per write."""
    rng = random.Random(seed)
    f = _fleet(setup, traffic, rng, warmup_requests)
    t = f.t0
    reads = misses = writes = invalidations = useful = 0
    for _ in range(requests):
        t += 1000.0 / rate_per_s
        f.clock.set(t)
        pid = f.draw(rng)
        node = f.route(setup, pid)
        if rng.random() < traffic.write_share:
            writes += 1
            for n in ([node] if setup.routing == "consistent_hash" else f.nodes):
                invalidations += 1
                useful += f.state.caches[n].invalidate(pid)
            continue
        reads += 1
        if f.state.caches[node].get(pid) is None:
            misses += 1
            f.state.caches[node].put(pid, 1)
    hot = f.pids[0]
    return {
        "nodes": setup.app_nodes,
        "routing": setup.routing,
        "cache_items_per_node": setup.cache_items,
        "hit_rate": round(1 - misses / reads, 4),
        "db_reads_per_1k_requests": round(1000 * misses / requests, 1),
        "invalidations_per_write": round(invalidations / writes, 2),
        "invalidations_that_found_a_copy": round(useful / invalidations, 3) if invalidations else 0.0,
        "copies_of_hottest_product": sum(1 for c in f.state.caches.values() if hot in c),
        "distinct_products_cached": len(set().union(*[set(c.keys()) for c in f.state.caches.values()])),
    }


def run(setup: Setup, steps: list[tuple[float, float]], traffic: Traffic = Traffic(), seed: int = 5,
        failure: Failure | None = None, warmup_requests: int = 80_000) -> list[dict]:
    """Drive ``setup`` through load ``steps`` [(requests/s, duration ms)]; one result dict per step."""
    rng = random.Random(seed)
    f = _fleet(setup, traffic, rng, warmup_requests)
    clock, nodes, state, router, t0 = f.clock, f.nodes, f.state, f.router, f.t0
    shards = SlotRouter([f"db-{i}" for i in range(setup.shards)], slots=1024)
    replica_rr = defaultdict(int)

    slow = slowdown(fitted(setup.stripes, CoreModel(write_share=traffic.write_share)), setup.app_cores)
    jobs: list[_Job] = []
    dead: str | None = None
    pulled = False
    standby = "app-standby"
    for t, step in _arrivals(steps, rng, t0):
        clock.set(t)
        pid = f.draw(rng)
        write = rng.random() < traffic.write_share
        node = f.route(setup, pid)
        job = _Job(t, write, node, None, step)
        if failure is not None:
            fail_at = t0 + failure.at_ms
            if t >= fail_at and dead is None:
                dead = nodes[failure.node]
            if setup.vertical and dead is not None:
                if t < fail_at + failure.failover_ms:
                    job.failed = True  # the box is gone; the retry 5 ms later fails too
                    job.retried = True
                    jobs.append(job)
                    continue
                if standby not in state.caches:
                    state.caches[standby] = LocalCache(setup.cache_items, traffic.ttl_ms, clock)  # starts cold
                node = job.node = standby
            elif dead is not None:
                if not pulled and t >= fail_at + failure.detect_ms:
                    router.remove_node(dead)
                    pulled = True
                    node = job.node = f.route(setup, pid)
                if not pulled and node == dead:
                    # Connection refused: the client retries once on the next node.
                    job.retried = True
                    if setup.routing == "consistent_hash":
                        node = router.successors(pid, 2)[-1]
                    else:
                        node = router.route()
                        if node == dead:
                            node = router.route()
                    job.node = node
                    job.retry_at = t + traffic.retry_after_ms
        cache = state.caches[node]
        shard = shards.route(pid)
        if write:
            state.writes += 1
            # Invalidate every cached copy: all nodes with round robin, only the owner with hashing.
            targets = [node] if setup.routing == "consistent_hash" else list(router.nodes)
            for n in targets:
                state.caches[n].invalidate(pid)
                state.invalidations += 1
            job.db = f"{shard}-primary"
        else:
            hit = cache.get(pid) is not None
            state.lookups.append((step, hit))
            if not hit:
                cache.put(pid, 1)
                if setup.replicas:
                    replica_rr[shard] += 1
                    job.db = f"{shard}-replica-{replica_rr[shard] % setup.replicas}"
                else:
                    job.db = f"{shard}-primary"
        jobs.append(job)

    # Pass 2: app nodes.
    per_node = defaultdict(list)
    for jid, job in enumerate(jobs):
        if job.failed:
            continue
        here = job.retry_at if job.retry_at is not None else job.arrival
        base = traffic.write_cpu_ms if job.write else traffic.read_cpu_ms
        service = base * slow * (0.5 + rng.random())
        per_node[job.node].append((here, job.arrival, service, jid))
    bounds = []
    edge = t0
    for _, duration in steps:
        bounds.append((edge, edge + duration))
        edge += duration
    busy = defaultdict(float)  # (station, step) -> busy ms inside that step's time window

    def account(station: str, start: float, finish: float) -> None:
        for index, (lo, hi) in enumerate(bounds):
            overlap = min(finish, hi) - max(start, lo)
            if overlap > 0:
                busy[(station, index)] += overlap
    crashed = nodes[failure.node] if failure is not None else None

    def cut_off(job: _Job) -> bool:
        """The app node died while the job waited for the database: nobody is left to send the answer."""
        return job.node == crashed and job.done > t0 + failure.at_ms
    for node, node_jobs in per_node.items():
        for jid, start, finish in _fifo(node_jobs, setup.app_cores, traffic.deadline_ms):
            job = jobs[jid]
            if start is None:
                job.dropped = True
                continue
            if node == crashed and finish > t0 + failure.at_ms:
                job.failed = True  # in flight or queued on the node when it died: connection reset
                account(node, start, min(finish, t0 + failure.at_ms))
                continue
            job.node_done = job.done = finish
            account(node, start, finish)

    # Pass 3: primaries, then replicas (which also apply every write of their primary).
    per_db = defaultdict(list)
    for jid, job in enumerate(jobs):
        if job.failed or job.dropped or job.db is None:
            continue
        cost = traffic.db_write_ms if job.write else traffic.db_read_ms
        per_db[job.db].append((job.node_done, job.arrival, cost * (0.5 + rng.random()), jid))
    applies = defaultdict(list)
    for db in sorted(d for d in per_db if d.endswith("-primary")):
        for jid, start, finish in _fifo(per_db[db], setup.db_cores, traffic.deadline_ms):
            job = jobs[jid]
            if start is None:
                job.dropped = True
                continue
            job.done = finish
            job.failed = cut_off(job)
            account(db, start, finish)
            if setup.replicas:
                for r in range(setup.replicas):
                    applies[f"{db[:-len('-primary')]}-replica-{r}"].append((finish, finish, traffic.replica_apply_ms,
                                                                            -1 - jid))
    for db in sorted(set(per_db) | set(applies)):
        if db.endswith("-primary"):
            continue
        for jid, start, finish in _fifo(per_db.get(db, []) + applies.get(db, []), setup.replica_cores,
                                        traffic.deadline_ms * 1000):
            account(db, start, finish)
            if jid < 0:  # background apply of a write
                continue
            job = jobs[jid]
            if finish - job.arrival > traffic.deadline_ms:
                job.dropped = True
                continue
            job.done = finish
            job.failed = cut_off(job)

    return _summarise(setup, steps, bounds, jobs, state, busy)


def _summarise(setup: Setup, steps, bounds, jobs: list[_Job], state: _State, busy) -> list[dict]:
    out = []
    by_step = defaultdict(list)
    for job in jobs:
        by_step[job.step].append(job)
    hits = defaultdict(lambda: [0, 0])
    for step, hit in state.lookups:
        hits[step][0] += hit
        hits[step][1] += 1
    tiers = {"app": setup.app_cores, "db primary": setup.db_cores, "db replica": setup.replica_cores}

    def tier(name: str) -> str:
        if name.startswith("app"):
            return "app"
        return "db primary" if name.endswith("-primary") else "db replica"

    completed = defaultdict(int)  # answered in time, counted in the step in which they finished
    for job in jobs:
        if not (job.failed or job.dropped):
            for index, (lo, hi) in enumerate(bounds):
                if lo <= job.done < hi:
                    completed[index] += 1
                    break
    for index, (rate, duration) in enumerate(steps):
        step_jobs = by_step.get(index, [])
        lat = Histogram("lat", "latency", window=None)
        errors = 0
        for job in step_jobs:
            if job.failed or job.dropped:
                errors += 1
            else:
                lat.observe(job.done - job.arrival)
        util: dict[str, float] = {}
        app_sum, app_n = 0.0, 0
        for (name, step), ms in busy.items():
            if step == index:
                t = tier(name)
                u = ms / (tiers[t] * duration)
                util[t] = max(util.get(t, 0.0), u)
                if t == "app":
                    app_sum += u
                    app_n += 1
        h, n = hits.get(index, [0, 0])
        out.append({
            "offered_per_s": rate,
            "throughput_per_s": round(completed[index] / (duration / 1000.0), 1),
            "app_mean_utilisation": round(app_sum / app_n, 3) if app_n else 0.0,
            "error_rate": round(errors / len(step_jobs), 4) if step_jobs else 0.0,
            "latency_ms": {k: round(v, 2) for k, v in lat.percentiles().items()},
            "cache_hit_rate": round(h / n, 4) if n else 0.0,
            "retried": sum(1 for j in step_jobs if j.retried),
            "utilisation": {k: round(v, 3) for k, v in sorted(util.items())},
            "bottleneck": max(util, key=util.get) if util else None,
        })
    out_meta = {"invalidations_per_write": round(state.invalidations / state.writes, 2) if state.writes else 0.0}
    for row in out:
        row.update(out_meta)
    return out
