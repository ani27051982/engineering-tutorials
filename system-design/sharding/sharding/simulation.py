"""Deterministic load test: the real routing code on a virtual clock.

``python3 -m sharding.simulation`` (part of ``make load-test``) replays a
modelled workload through real :class:`~sharding.query_router.QueryRouter`
objects, real :class:`~sharding.node.ShardNode` objects and, in two
configurations, a real :class:`~sharding.resharding.ReshardJob` that splits
a shard while traffic flows. Only *time* is modelled:

* requests arrive as a Poisson process (``rate`` per second);
* each node is a single FIFO server with exponential service times (mean
  ``service_s``, so one shard handles at most ``1 / service_s`` requests per
  second), plus a fixed network hop each way;
* a request whose total latency exceeds ``timeout_s`` counts as an error
  (the client gave up), even though the shard still did the work. Its latency
  is not in p50/p95/p99, which describe successful requests only;
* a router that hits a stale map pays one map fetch (``map_fetch_s``) and a
  second hop; a write that hits a frozen range during cutover either fails
  (``retry_frozen=False``) or comes back after a jittered backoff.

State changes happen when a request arrives, queueing delay is added on top:
a simplification that keeps the model small and exactly repeatable. The
numbers are written to ``tests/regression/golden/load_test.json`` and checked
by a regression test, so any change to routing, skew or resharding that
moves them shows up in review.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import random
from collections import Counter
from dataclasses import asdict, dataclass

from sharding.clock import VirtualClock
from sharding.cluster import Cluster
from sharding.metrics import percentile
from sharding.query_router import RequestFailed, RetryPolicy
from sharding.resharding import ReshardJob, plan_hot_split
from sharding.shard_map import slot_of
from sharding.skew import key_for, tenant_requests


@dataclass(frozen=True)
class SimConfig:
    """One load-test configuration."""

    name: str
    shards: int
    keys: str = "uniform"  # "uniform", "skewed" (celebrity tenant) or "salted" (celebrity salted)
    reshard: bool = False  # split shard s0 online during the run
    retry_frozen: bool = True
    rate: float = 10_000.0
    duration_s: float = 2.0
    write_ratio: float = 0.2
    service_s: float = 0.0004
    network_s: float = 0.0002
    map_fetch_s: float = 0.002
    timeout_s: float = 0.25
    routers: int = 4
    preload: int = 20_000
    users: int = 50_000
    seed: int = 42
    # resharding timeline (seconds of virtual time)
    reshard_start_s: float = 0.4
    batch_rows: int = 100
    batch_every_s: float = 0.005
    row_copy_s: float = 0.00002
    cutover_after_verify_s: float = 0.1
    freeze_s: float = 0.05
    cleanup_after_s: float = 0.3


#: The configurations printed by ``make load-test`` and stored in the golden file.
CONFIGS = (
    SimConfig("4 shards, uniform keys", 4),
    SimConfig("8 shards, uniform keys", 8),
    SimConfig("16 shards, uniform keys", 16),
    SimConfig("8 shards, celebrity tenant", 8, keys="skewed"),
    SimConfig("16 shards, celebrity tenant", 16, keys="skewed"),
    SimConfig("8 shards, celebrity salted x16", 8, keys="salted"),
    SimConfig("8 shards + online split, no retry", 8, reshard=True, retry_frozen=False),
    SimConfig("8 shards + online split, jittered retry", 8, reshard=True, retry_frozen=True),
)


class _KeySource:
    """Draws request keys for a configuration."""

    def __init__(self, cfg: SimConfig, rng: random.Random) -> None:
        self.cfg, self.rng = cfg, rng
        self._tenants: list[tuple[int, int]] = []
        if cfg.keys != "uniform":
            self._tenants = tenant_requests(int(cfg.rate * cfg.duration_s * 1.2) + cfg.preload, seed=cfg.seed)
        self._i = 0

    def next(self) -> str:
        if self.cfg.keys == "uniform":
            return f"u{self.rng.randrange(self.cfg.users)}"
        tenant, user = self._tenants[self._i % len(self._tenants)]
        self._i += 1
        strategy = "tenant_id" if self.cfg.keys == "skewed" else "tenant_id, celebrity salted"
        return key_for(strategy, tenant, user)


def run(cfg: SimConfig) -> dict[str, object]:
    """Run one configuration; returns its summary row."""
    clock = VirtualClock()
    names = [f"s{i}" for i in range(cfg.shards)]
    cluster = Cluster(names)
    arrivals, service, keys_rng, backoff_rng = (random.Random(cfg.seed + i) for i in range(4))
    keys = _KeySource(cfg, keys_rng)
    retry = RetryPolicy()
    routers = [cluster.router(name=f"r{i}", clock=clock, retry=RetryPolicy(max_attempts=1))
               for i in range(cfg.routers)]

    loader = cluster.router(name="loader", clock=clock)
    for i in range(cfg.preload):
        loader.put(keys.next(), i)

    busy: dict[str, float] = {}
    served: Counter = Counter()
    latencies: list[float] = []
    errors: Counter = Counter()
    frozen_retries = 0
    events: list[tuple[float, int, str, tuple]] = []
    seq = 0

    def push(when: float, kind: str, payload: tuple) -> None:
        nonlocal seq
        seq += 1
        heapq.heappush(events, (when, seq, kind, payload))

    def occupy(node: str, at: float, cost: float) -> float:
        start = max(at, busy.get(node, 0.0))
        busy[node] = start + cost
        return start + cost

    job: ReshardJob | None = None
    timeline: dict[str, float] = {}
    if cfg.reshard:
        push(cfg.reshard_start_s, "reshard", ("start",))
    push(arrivals.expovariate(cfg.rate), "request", (0, None, None, 0.0, 0))

    while events:
        now, _, kind, payload = heapq.heappop(events)
        clock.set(now)
        if kind == "reshard":
            step = payload[0]
            if step == "start":
                slot_counts = Counter(slot_of(k) for k in cluster.nodes["s0"].data)
                plan = plan_hot_split(cluster.shard_map, "s0", slot_counts)
                cluster.add_node(f"s{cfg.shards}")
                job = ReshardJob(cluster.map_service, cluster.nodes, plan.at, plan.hi, f"s{cfg.shards}",
                                 batch_size=cfg.batch_rows, job_id="sim-split")
                job.start()
                timeline["start"] = now
                push(now + cfg.batch_every_s, "reshard", ("copy",))
            elif step == "copy":
                rows = job.copy_batch()
                cost = rows * cfg.row_copy_s
                occupy(job.source_name, now, cost)
                occupy(job.target_name, now, cost)
                push(now + cfg.batch_every_s, "reshard", ("verify",) if job.backfill_done else ("copy",))
            elif step == "verify":
                report = job.verify()
                cost = (report.source_keys + report.target_keys) * cfg.row_copy_s / 4
                occupy(job.source_name, now, cost)
                occupy(job.target_name, now, cost)
                timeline["verified"] = now
                push(now + cfg.cutover_after_verify_s, "reshard", ("freeze",))
            elif step == "freeze":
                job.begin_cutover()
                timeline["freeze"] = now
                push(now + cfg.freeze_s, "reshard", ("cutover",))
            elif step == "cutover":
                job.finish_cutover()
                timeline["cutover"] = now
                push(now + cfg.cleanup_after_s, "reshard", ("cleanup",))
            elif step == "cleanup":
                job.cleanup()
                timeline["cleanup"] = now
            continue

        index, key, is_write, born, attempt = payload
        if key is None:  # a fresh arrival: draw it and schedule the next one
            key = keys.next()
            is_write = service.random() < cfg.write_ratio
            born = now
            nxt = now + arrivals.expovariate(cfg.rate)
            if nxt < cfg.duration_s:
                push(nxt, "request", (index + 1, None, None, 0.0, 0))
        router = routers[index % len(routers)]
        failure = None
        try:
            if is_write:
                router.put(key, index, request_id=f"req-{index}", op_id=f"req-{index}")
            else:
                router.get(key, request_id=f"req-{index}")
        except RequestFailed as err:
            failure = err.reason
        t = now
        for hop in router.last_hops:
            if hop == "map":
                t += cfg.map_fetch_s
                continue
            served[hop] += 1
            t = occupy(hop, t + cfg.network_s, service.expovariate(1 / cfg.service_s)) + cfg.network_s
        if failure == "frozen" and cfg.retry_frozen and attempt + 1 < retry.max_attempts:
            frozen_retries += 1
            push(t + retry.backoff(attempt + 1, backoff_rng), "request", (index, key, is_write, born, attempt + 1))
            continue
        if failure is not None:
            errors[failure] += 1
        elif t - born > cfg.timeout_s:
            errors["timeout"] += 1
        else:
            latencies.append(t - born)

    total = len(latencies) + sum(errors.values())
    shard_qps = {s: n / cfg.duration_s for s, n in served.items()}
    mean_qps = sum(shard_qps.values()) / len(shard_qps)
    redirects = sum(cluster.metrics.get("sharding_wrong_shard_total").value(router=r.name) for r in routers)
    row = {
        "name": cfg.name, "shards": cfg.shards + (1 if cfg.reshard else 0), "keys": cfg.keys,
        "requests": total, "ok": len(latencies), "errors": sum(errors.values()),
        "error_rate_pct": round(100 * sum(errors.values()) / total, 3),
        "errors_by_reason": dict(sorted(errors.items())),
        "throughput_rps": round(len(latencies) / cfg.duration_s, 1),
        "p50_ms": round(1000 * percentile(latencies, 50), 3),
        "p95_ms": round(1000 * percentile(latencies, 95), 3),
        "p99_ms": round(1000 * percentile(latencies, 99), 3),
        "max_shard_qps": round(max(shard_qps.values()), 1),
        "mean_shard_qps": round(mean_qps, 1),
        "max_over_mean": round(max(shard_qps.values()) / mean_qps, 2),
        "frozen_retries": frozen_retries,
        "wrong_shard_redirects": int(redirects),
    }
    if job is not None:
        row["reshard"] = {**job.summary(), "timeline_s": {k: round(v, 4) for k, v in timeline.items()}}
    return row


def run_all(configs=CONFIGS) -> list[dict[str, object]]:
    """Every configuration, in order."""
    return [run(cfg) for cfg in configs]


def format_table(rows: list[dict[str, object]]) -> str:
    """Markdown table for the terminal and the README."""
    lines = ["| configuration | ok req/s | errors | p50 ms | p95 ms | p99 ms | busiest shard req/s | busiest / mean | cutover retries | stale-map redirects |",
             "|---|---|---|---|---|---|---|---|---|---|"]
    for r in rows:
        errs = f"{r['errors']} ({r['error_rate_pct']:.2f}%)"
        lines.append(f"| {r['name']} | {r['throughput_rps']:.0f} | {errs} | {r['p50_ms']:.2f} | {r['p95_ms']:.2f} | "
                     f"{r['p99_ms']:.2f} | {r['max_shard_qps']:.0f} | {r['max_over_mean']:.2f} | "
                     f"{r['frozen_retries']} | {r['wrong_shard_redirects']} |")
    return "\n".join(lines)


def describe() -> str:
    """The model's fixed parameters, printed above the table."""
    cfg = asdict(CONFIGS[0])
    return (f"Virtual clock, {cfg['rate']:.0f} req/s Poisson for {cfg['duration_s']:.0f} s, "
            f"{int(cfg['write_ratio'] * 100)}% writes, {cfg['service_s'] * 1000:.1f} ms mean service time "
            f"(a shard saturates at {1 / cfg['service_s']:.0f} req/s), timeout {cfg['timeout_s'] * 1000:.0f} ms, "
            f"{cfg['routers']} routers with cached maps. Percentiles are over successful requests.")


if __name__ == "__main__":  # pragma: no cover - manual report
    print(describe())
    print(format_table(run_all()))
