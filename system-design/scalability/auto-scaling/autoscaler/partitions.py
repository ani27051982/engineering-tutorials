"""Scaling a partitioned consumer group: idle consumers above the partition count, rebalance pauses.

A queue worker that reads a partitioned log (Kafka, Kinesis, Event Hubs, a
sharded queue) scales differently from a request-serving fleet:

* **A partition has one owner** in the group, so at most ``partitions``
  consumers do work. A consumer above that count gets nothing: pure cost.
  KEDA's Kafka scaler, for example, by default does not scale past the
  partition count (its ``allowIdleConsumers`` option says otherwise).
* **Uneven counts waste capacity**: 12 partitions on 8 consumers gives 4
  consumers two partitions each, so a uniform load is limited by those four
  (6 consumers' worth of throughput from 8).
* **Every membership change is a rebalance.** With the classic *eager*
  protocol every consumer stops, gives up all its partitions and waits for
  the new assignment (``rebalance_s``); with *cooperative* (incremental)
  rebalancing only the partitions that move stop. An autoscaler that flaps
  turns each flap into two rebalances.

:class:`ConsumerGroup` keeps the assignment (round robin over sorted members)
and the pauses. :func:`simulate` runs a group on a fluid per-second model:
producers add messages to each partition's lag, each consumer splits its
capacity over its partitions that are not paused, and a lag-based scaler
(``desired = ceil(total lag / lag_per_consumer)``, the KEDA formula) runs every
``interval_s`` with a scale-down stabilisation window.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from dataclasses import dataclass


def assign(partitions: int, members: list[str]) -> dict[str, list[int]]:
    """Round robin: partition ``p`` goes to the ``p % n``-th member (members sorted)."""
    ordered = sorted(members)
    out: dict[str, list[int]] = {m: [] for m in ordered}
    if ordered:
        for p in range(partitions):
            out[ordered[p % len(ordered)]].append(p)
    return out


def throughput_table(partitions: int, consumers: list[int], capacity: float) -> list[dict]:
    """For a uniform load: what ``n`` consumers can sustain on ``partitions`` partitions."""
    rows = []
    for n in consumers:
        a = assign(partitions, [f"c{i:02d}" for i in range(n)])
        busiest = max(len(v) for v in a.values())
        idle = sum(1 for v in a.values() if not v)
        sustainable = partitions * capacity / busiest   # each partition gets at most capacity / busiest
        rows.append({"consumers": n, "busiest_owns": busiest, "idle": idle,
                     "sustainable_msgs_per_s": round(sustainable, 1),
                     "efficiency": round(sustainable / (n * capacity), 3)})
    return rows


class ConsumerGroup:
    """Members, the assignment and the partitions paused by rebalances."""

    def __init__(self, partitions: int, protocol: str = "eager", rebalance_s: float = 5.0) -> None:
        if protocol not in ("eager", "cooperative"):
            raise ValueError("protocol is 'eager' or 'cooperative'")
        self.partitions, self.protocol, self.rebalance_s = partitions, protocol, rebalance_s
        self.members: list[str] = []
        self.owner: dict[int, str | None] = {p: None for p in range(partitions)}
        self.paused_until = [0.0] * partitions
        self.rebalances = 0
        self.moved_total = 0

    def set_members(self, members: list[str], now: float) -> int:
        """Change membership (a rebalance); returns how many partitions changed owner."""
        if sorted(members) == sorted(self.members):
            return 0
        self.members = sorted(members)
        new = {p: m for m, ps in assign(self.partitions, self.members).items() for p in ps}
        moved = [p for p in range(self.partitions) if new.get(p) != self.owner[p]]
        for p in range(self.partitions):
            if self.protocol == "eager" or p in moved:
                self.paused_until[p] = max(self.paused_until[p], now + self.rebalance_s)
            self.owner[p] = new.get(p)
        self.rebalances += 1
        self.moved_total += len(moved)
        return len(moved)

    def working(self, p: int, now: float) -> bool:
        return self.owner[p] is not None and now >= self.paused_until[p]


@dataclass
class GroupConfig:
    """One consumer-group run."""

    name: str
    partitions: int = 12
    capacity: float = 100.0            # messages per second per consumer
    base_rate: float = 600.0           # messages per second over all partitions
    burst_factor: float = 3.0
    burst: tuple[float, float] = (300.0, 900.0)
    hot_share: float = 0.0             # extra share of the traffic on partition 0 (key skew)
    protocol: str = "eager"
    rebalance_s: float = 5.0
    min_consumers: int = 2
    max_consumers: int = 12
    lag_per_consumer: float = 1000.0
    interval_s: float = 15.0
    down_window_s: float = 300.0
    boot_s: float = 30.0
    horizon_s: float = 1800.0
    initial: int = 6


def _rates(cfg: GroupConfig, t: float) -> list[float]:
    total = cfg.base_rate * (cfg.burst_factor if cfg.burst[0] <= t < cfg.burst[1] else 1.0)
    even = total * (1 - cfg.hot_share) / cfg.partitions
    out = [even] * cfg.partitions
    out[0] += total * cfg.hot_share
    return out


def simulate(cfg: GroupConfig) -> dict:
    """Run one group for ``horizon_s`` seconds (deterministic: no randomness at all)."""
    group = ConsumerGroup(cfg.partitions, cfg.protocol, cfg.rebalance_s)
    seq = 0
    names: list[str] = []
    for _ in range(cfg.initial):
        seq += 1
        names.append(f"c{seq:03d}")
    group.set_members(names, -cfg.rebalance_s)      # settled before t = 0
    group.rebalances, group.moved_total = 0, 0
    booting: list[tuple[float, str]] = []           # (joins at, name)
    desired = cfg.initial
    lag = [0.0] * cfg.partitions
    history: list[tuple[float, int]] = []
    consumer_s = idle_s = paused_s = processed = 0.0
    peak_lag, lag_s_over = 0.0, 0.0
    drained_at = None
    events = []
    next_run = cfg.interval_s
    t = 0.0
    while t < cfg.horizon_s:
        # producers
        for p, r in enumerate(_rates(cfg, t)):
            lag[p] += r
        # consumers: each splits its capacity over its working partitions (water-filling)
        owned: dict[str, list[int]] = {m: [] for m in group.members}
        for p in range(cfg.partitions):
            if group.owner[p] is not None:
                owned[group.owner[p]].append(p)
        for m, ps in owned.items():
            work = [p for p in ps if group.working(p, t) and lag[p] > 0]
            budget = cfg.capacity
            while work and budget > 1e-9:
                share = budget / len(work)
                nxt = []
                for p in work:
                    take = min(share, lag[p])
                    lag[p] -= take
                    budget -= take
                    processed += take
                    if lag[p] > 1e-9:
                        nxt.append(p)
                if len(nxt) == len(work):
                    break
                work = nxt
            if not ps:
                idle_s += 1
        paused_s += sum(1 for p in range(cfg.partitions) if group.owner[p] is not None and not group.working(p, t))
        consumer_s += len(group.members) + len(booting)
        total = sum(lag)
        peak_lag = max(peak_lag, total)
        if total > cfg.lag_per_consumer * 2:
            lag_s_over += 1
        if t >= cfg.burst[1] and drained_at is None and total <= cfg.lag_per_consumer:
            drained_at = t
        # boots finishing: join the group (a rebalance). Second t is already worked, so membership
        # changes, and their pauses, begin at t + 1
        joined = [n for at, n in booting if at <= t]
        if joined:
            booting = [(at, n) for at, n in booting if at > t]
            group.set_members(group.members + joined, t + 1.0)
        # the scaler
        if t >= next_run:
            next_run = t + cfg.interval_s
            rec = max(cfg.min_consumers, min(cfg.max_consumers, math.ceil(total / cfg.lag_per_consumer)))
            history.append((t, rec))
            history = [(ht, r) for ht, r in history if ht >= t - cfg.down_window_s]
            new = desired
            if new < rec:
                new = rec
            down = max(r for _, r in history)
            if new > down:
                new = down
            if new != desired:
                events.append({"t": t, "from": desired, "to": new})
                current = len(group.members) + len(booting)
                if new > current:
                    for _ in range(new - current):
                        seq += 1
                        booting.append((t + cfg.boot_s, f"c{seq:03d}"))
                elif new < current:
                    drop = current - new
                    cancel = min(drop, len(booting))     # cancel boots first
                    booting = booting[: len(booting) - cancel]
                    drop -= cancel
                    if drop:
                        leaving = sorted(group.members)[-drop:]
                        group.set_members([m for m in group.members if m not in leaving], t + 1.0)
                desired = new
        t += 1.0
    return {
        "name": cfg.name, "partitions": cfg.partitions, "protocol": cfg.protocol,
        "max_consumers": cfg.max_consumers, "down_window_s": cfg.down_window_s,
        "consumer_hours": round(consumer_s / 3600, 3), "idle_consumer_hours": round(idle_s / 3600, 3),
        "paused_partition_s": round(paused_s, 1), "rebalances": group.rebalances,
        "partitions_moved": group.moved_total, "peak_lag": round(peak_lag), "processed": round(processed),
        "lag_drained_after_burst_s": None if drained_at is None else round(drained_at - cfg.burst[1], 1),
        "scale_events": len(events),
    }
