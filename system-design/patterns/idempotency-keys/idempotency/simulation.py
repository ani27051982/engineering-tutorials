"""Discrete-event simulation on a virtual clock: retries, lost responses, crashes.

This drives the real :class:`~idempotency.service.TransferService` (claim,
local transactions, rail call, recovery worker, TTL) step by step on a
:class:`~idempotency.clock.FakeClock`, so every number is the same on every
machine. Only latencies are modelled:

* **Clients.** Transfers arrive as a Poisson process from 64 clients (one
  hot client sends ``hot_share`` of them). A client waits ``client_timeout_ms``
  for an answer, then retries with exponential backoff and full jitter
  (base 100 ms, cap 3 s, at most 10 attempts). A 409 or 503 is retried the
  same way. 2% of clients give up after their first failure and never
  retry (a process that died). ``offline_prob`` of transfers come from a
  client that loses its connection right after sending: it sees no answer
  and retries 1 to 15 minutes later (a phone that comes back online).
* **Network.** 1 to 2 ms each way; a request is lost with ``drop_request``
  and a response with ``drop_response`` (the server did the work, the client
  never hears).
* **Server.** Every claim and local transaction takes ``tx_ms`` on the
  client's shard, one at a time per shard (so a busy shard queues). The rail
  takes 40 ms plus an exponential tail (mean 20 ms); 1% of calls take
  1.5 s, longer than the server's 1 s rail timeout, which releases the key
  and answers 503. Before every step the request's process crashes with
  ``crash_prob``: the key stays in progress until its 2 s lease expires.
* **Recovery worker.** Every second it takes over keys whose lease expired
  and finishes them (at most 100 per run); every 10 s finished keys past their TTL are purged.

Measured: transfers asked for and finished, clients that gave up, **double
effects** (money moved more than once for one client intent, counted at the
rail), transfers left unfinished at the end (debited, and either never sent
or paid by the rail without our side recording it), replays, 409s,
attempts per transfer, the client-observed latency of a transfer from the
first attempt to the definitive answer (p50/p95/p99, online clients), the
busiest shard's utilisation, and the key storage per day at this rate.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import random
from dataclasses import asdict, dataclass, field

from idempotency.clock import FakeClock
from idempotency.cluster import Cluster
from idempotency.metrics import Histogram
from idempotency.model import IN_PROGRESS
from idempotency.rail import ExternalRail
from idempotency.service import Handle, LeaseLost, TransferService

DAY_MS = 86_400_000
FINAL = (201, 400, 402, 404, 422)


@dataclass(frozen=True)
class SimConfig:
    """One simulated configuration (every field is printed into the golden file)."""

    name: str
    use_keys: bool = True
    shards: int = 4
    rate_per_s: float = 500.0
    duration_s: float = 20.0
    tenants: int = 64
    hot_share: float = 0.10
    hot_split: int = 1
    ttl_ms: float = DAY_MS
    lease_ms: float = 2_000
    recovery_worker: bool = True
    worker_every_ms: float = 1_000
    worker_batch: int = 100
    purge_every_ms: float = 10_000
    crash_prob: float = 0.005
    drop_request: float = 0.01
    drop_response: float = 0.03
    rail_base_ms: float = 40
    rail_tail_mean_ms: float = 20
    rail_slow_prob: float = 0.01
    rail_slow_ms: float = 1_500
    rail_timeout_ms: float = 1_000
    client_timeout_ms: float = 800
    backoff_base_ms: float = 100
    backoff_cap_ms: float = 3_000
    max_attempts: int = 10
    abandon_prob: float = 0.02
    offline_prob: float = 0.005
    offline_min_ms: float = 60_000
    offline_max_ms: float = 900_000
    tx_ms: float = 0.25
    shed_queue_ms: float | None = None
    net_ms: float = 1.0
    seed: int = 42


@dataclass
class _Intent:
    index: int
    client: str
    key: str | None
    body: dict
    start: float
    offline: bool
    abandons: bool
    attempts: int = 0
    done: bool = False
    gave_up: bool = False
    status: int | None = None
    latency: float | None = None


@dataclass
class _Attempt:
    intent: _Intent
    number: int
    answered: bool = False
    timed_out: bool = False


@dataclass
class _Stats:
    attempts: int = 0
    lost_requests: int = 0
    lost_responses: int = 0
    crashes: int = 0
    timeouts: int = 0
    responses: dict = field(default_factory=dict)
    sent: dict = field(default_factory=dict)
    purged_keys: int = 0
    shed: int = 0
    purged_bytes: int = 0


class Simulation:
    """One run of one :class:`SimConfig`."""

    def __init__(self, cfg: SimConfig) -> None:
        """Build the cluster, the service and the seeded workload."""
        self.cfg = cfg
        self.rng = random.Random(cfg.seed)
        self.clock = FakeClock(0)
        self.cluster = Cluster(cfg.shards)
        self.rail = ExternalRail()
        self.svc = TransferService(self.cluster, self.rail, self.clock, ttl_ms=cfg.ttl_ms, lease_ms=cfg.lease_ms)
        self.heap: list = []
        self.seq = 0
        self.shard_free = [0.0] * cfg.shards
        self.shard_busy = [0.0] * cfg.shards
        self.stats = _Stats()
        self.last_answer = 0.0
        self.latency = Histogram("sim_latency_ms", "intent latency", window=None)
        self.intents = self._workload()
        self.last_arrival = self.intents[-1].start if self.intents else 0.0
        self.end = self.last_arrival + (cfg.offline_max_ms if cfg.offline_prob else 0) + 60_000

    # -- workload ----------------------------------------------------------------------
    def _workload(self) -> list[_Intent]:
        cfg, rng = self.cfg, random.Random(self.cfg.seed + 1)
        clients = [f"client-{i:03d}" for i in range(cfg.tenants)]
        owners = clients + [f"{clients[0]}.acct-{k}" for k in range(cfg.hot_split if cfg.hot_split > 1 else 0)]
        for c in owners:
            self.svc.put_account(c, "acc-main", 10**15)
            self.svc.put_account(c, "acc-empty", 0)
        intents, t, i = [], 0.0, 0
        while True:
            t += rng.expovariate(cfg.rate_per_s / 1000.0)
            if t > cfg.duration_s * 1000:
                break
            if rng.random() < cfg.hot_share:
                # The hot client, optionally split by account: its rows and keys are then scoped
                # (client, account) and spread over ``hot_split`` slots instead of one.
                client = clients[0] if cfg.hot_split == 1 else f"{clients[0]}.acct-{rng.randrange(cfg.hot_split)}"
            else:
                client = clients[1 + rng.randrange(cfg.tenants - 1)]
            r = rng.random()
            body = {
                "from_account": "acc-empty" if r < 0.01 else "acc-main",
                "to": f"blocked-{i}" if 0.01 <= r < 0.015 else f"ext-{i:06d}",
                "amount": 100 + rng.randrange(9_900),
                "currency": "USD",
                "reference": f"intent-{i:06d}",
            }
            intents.append(_Intent(i, client, f"key-{i:06d}" if cfg.use_keys else None, body, t,
                                   offline=rng.random() < cfg.offline_prob, abandons=rng.random() < cfg.abandon_prob))
            i += 1
        return intents

    # -- event loop ----------------------------------------------------------------------
    def at(self, t: float, fn, *args) -> None:
        """Schedule ``fn(now, *args)`` at virtual time ``t``."""
        self.seq += 1
        heapq.heappush(self.heap, (t, self.seq, fn, args))

    def run(self) -> dict:
        """Run until every event is done; return the measured numbers."""
        for intent in self.intents:
            self.at(intent.start, self._send, intent)
        if self.cfg.recovery_worker:
            self.at(self.cfg.worker_every_ms, self._worker)
        self.at(self.cfg.purge_every_ms, self._purge)
        while self.heap:
            t, _, fn, args = heapq.heappop(self.heap)
            self.clock.set(max(self.clock.now_ms(), t))
            fn(t, *args)
        return self._report()

    def _net(self) -> float:
        return self.cfg.net_ms * (1 + self.rng.random())

    def _reserve(self, client: str, now: float) -> tuple[float, float]:
        sid = self.cluster.shard_for(client).shard_id
        start = max(now, self.shard_free[sid])
        end = start + self.cfg.tx_ms
        self.shard_free[sid] = end
        self.shard_busy[sid] += self.cfg.tx_ms
        return start, end

    # -- client ----------------------------------------------------------------------------
    def _send(self, now: float, intent: _Intent) -> None:
        if intent.done:
            return
        intent.attempts += 1
        self.stats.attempts += 1
        attempt = _Attempt(intent, intent.attempts)
        self.at(now + self.cfg.client_timeout_ms, self._timeout, attempt)
        if self.rng.random() < self.cfg.drop_request:
            self.stats.lost_requests += 1
            return
        self.at(now + self._net(), self._arrive, attempt)

    def _timeout(self, now: float, attempt: _Attempt) -> None:
        if attempt.answered or attempt.intent.done:
            return
        attempt.timed_out = True
        self.stats.timeouts += 1
        self._retry(now, attempt.intent)

    def _receive(self, now: float, attempt: _Attempt, status: int) -> None:
        intent = attempt.intent
        if attempt.timed_out or intent.done:
            return  # the client stopped waiting for this attempt
        attempt.answered = True
        self.stats.responses[status] = self.stats.responses.get(status, 0) + 1
        if status in FINAL:
            intent.done, intent.status, intent.latency = True, status, now - intent.start
            if not intent.offline:
                self.last_answer = max(self.last_answer, now)
                self.latency.observe(intent.latency)
        else:
            self._retry(now, intent)

    def _retry(self, now: float, intent: _Intent) -> None:
        cfg = self.cfg
        if intent.abandons or intent.attempts >= cfg.max_attempts:
            intent.done, intent.gave_up = True, True
            return
        if intent.offline and intent.attempts == 1:
            delay = self.rng.uniform(cfg.offline_min_ms, cfg.offline_max_ms)
        else:
            delay = self.rng.uniform(0, min(cfg.backoff_cap_ms, cfg.backoff_base_ms * 2 ** (intent.attempts - 1)))
        self.at(now + delay, self._send, intent)

    def _respond(self, now: float, attempt: _Attempt | None, status: int) -> None:
        if attempt is None:
            return  # the recovery worker has nobody to answer
        self.stats.sent[status] = self.stats.sent.get(status, 0) + 1
        if (attempt.intent.offline and attempt.number == 1) or self.rng.random() < self.cfg.drop_response:
            self.stats.lost_responses += 1
            return
        self.at(now + self._net(), self._receive, attempt, status)

    # -- server ----------------------------------------------------------------------------
    def _arrive(self, now: float, attempt: _Attempt) -> None:
        if self.cfg.shed_queue_ms is not None:
            sid = self.cluster.shard_for(attempt.intent.client).shard_id
            if self.shard_free[sid] - now > self.cfg.shed_queue_ms:
                self.stats.shed += 1
                self._respond(now, attempt, 503)  # admission control: refuse before any work
                return
        start, end = self._reserve(attempt.intent.client, now)
        self.at(start, self._begin, attempt, end)

    def _begin(self, now: float, attempt: _Attempt, end: float) -> None:
        intent = attempt.intent
        begin = self.svc.begin(intent.client, intent.key, intent.body)
        if begin.handle is None:
            self._respond(end, attempt, begin.response.status)
        else:
            self.at(end, self._step, attempt, begin.handle)

    def _step(self, now: float, attempt: _Attempt | None, handle: Handle) -> None:
        if self.rng.random() < self.cfg.crash_prob:
            self.stats.crashes += 1
            return  # the process died: the key waits for its lease to expire
        step = self.svc.next_step(handle)
        if step == "done":
            self._respond(now, attempt, self.svc._final_or_conflict(handle).status)
        elif step == "local":
            start, end = self._reserve(handle.client_id, now)
            self.at(start, self._local, attempt, handle, end)
        else:
            try:
                result = self.svc.call_rail(handle)
            except LeaseLost:
                self._respond(now, attempt, 409)
                return
            cfg = self.cfg
            took = (cfg.rail_slow_ms if self.rng.random() < cfg.rail_slow_prob
                    else cfg.rail_base_ms + self.rng.expovariate(1 / cfg.rail_tail_mean_ms))
            if took > cfg.rail_timeout_ms:
                self.at(now + cfg.rail_timeout_ms, self._rail_timeout, attempt, handle)
            else:
                self.at(now + took, self._rail_back, attempt, handle, result)

    def _local(self, now: float, attempt: _Attempt | None, handle: Handle, end: float) -> None:
        try:
            response = self.svc.run_local(handle)
        except LeaseLost:
            self._respond(end, attempt, 409)
            return
        if response is not None:
            self._respond(end, attempt, response.status)
        else:
            self.at(end, self._step, attempt, handle)

    def _rail_back(self, now: float, attempt: _Attempt | None, handle: Handle, result) -> None:
        if self.rng.random() < self.cfg.crash_prob:
            self.stats.crashes += 1
            return  # died after the rail moved the money, before recording it
        start, end = self._reserve(handle.client_id, now)
        self.at(start, self._record, attempt, handle, result, end)

    def _record(self, now: float, attempt: _Attempt | None, handle: Handle, result, end: float) -> None:
        try:
            self.svc.record_rail(handle, result)
        except LeaseLost:
            self._respond(end, attempt, 409)
            return
        self.at(end, self._step, attempt, handle)

    def _rail_timeout(self, now: float, attempt: _Attempt | None, handle: Handle) -> None:
        self.svc.release(handle)
        self._respond(now, attempt, 503)

    def _worker(self, now: float) -> None:
        for handle in self.svc.take_over_stale(now, limit=self.cfg.worker_batch):
            self._step(now, None, handle)
        # Keep working after the end while anything is unfinished (an overloaded run drains late).
        if now + self.cfg.worker_every_ms <= self.end or any(s.in_progress_keys() for s in self.cluster.shards):
            self.at(now + self.cfg.worker_every_ms, self._worker)

    def _purge(self, now: float) -> None:
        for shard in self.cluster.shards:
            for rec in shard.rows("keys"):
                if rec.status != IN_PROGRESS and rec.expires_at <= now:
                    self.stats.purged_keys += 1
                    self.stats.purged_bytes += rec.size_bytes()
        self.svc.purge_expired()
        if now + self.cfg.purge_every_ms <= self.end:
            self.at(now + self.cfg.purge_every_ms, self._purge)

    # -- results -----------------------------------------------------------------------------
    def _report(self) -> dict:
        cfg = self.cfg
        reference = {}
        for shard in self.cluster.shards:
            for transfer in shard.rows("transfers"):
                reference[transfer.transfer_id] = transfer.reference
        moved: dict[str, int] = {}
        for transfer_id, _, _ in self.rail.movements:
            ref = reference[transfer_id]
            moved[ref] = moved.get(ref, 0) + 1
        double = sum(n - 1 for n in moved.values() if n > 1)
        stuck = stuck_paid = 0
        for shard in self.cluster.shards:
            for ident in shard.in_progress_keys():
                rec = shard.get("keys", ident)
                if rec is not None and rec.status == IN_PROGRESS and rec.transfer_id is not None:
                    stuck += 1
                    stuck_paid += self.rail.movements_for(rec.transfer_id) > 0
        keys = [rec for shard in self.cluster.shards for rec in shard.rows("keys") if rec.response is not None]
        count = len(keys) + self.stats.purged_keys
        total = sum(r.size_bytes() for r in keys) + self.stats.purged_bytes
        avg_bytes = total / count if count and cfg.use_keys else 0.0
        per_s = cfg.rate_per_s if cfg.use_keys else 0.0
        n = len(self.intents)
        window_ms = cfg.duration_s * 1000
        lat = self.latency.percentiles()
        svc = self.svc
        return {
            "config": asdict(cfg),
            "intents": n,
            "finished": sum(1 for i in self.intents if i.done and not i.gave_up),
            "gave_up": sum(1 for i in self.intents if i.gave_up),
            "error_rate": round(sum(1 for i in self.intents if i.gave_up) / n, 4) if n else 0.0,
            # finished transfers of online clients per second, over the arrival window or until the
            # last answer if that came later (an overloaded shard keeps working after arrivals stop)
            "throughput_per_s": round(sum(1 for i in self.intents if i.done and not i.gave_up and not i.offline)
                                      / (max(window_ms, self.last_answer) / 1000), 1),
            "double_effects": double,
            "payouts": len(self.rail.movements),
            "stuck_unfinished": stuck,
            "stuck_but_paid": stuck_paid,
            "attempts": self.stats.attempts,
            "attempts_per_intent": round(self.stats.attempts / n, 3) if n else 0.0,
            "replays": int(svc.m_replays.total()),
            "conflicts_409": int(svc.m_conflicts.value(reason="in_progress")),
            "responses_503": self.stats.sent.get(503, 0),
            "shed": self.stats.shed,
            "lost_requests": self.stats.lost_requests,
            "lost_responses": self.stats.lost_responses,
            "client_timeouts": self.stats.timeouts,
            "crashes": self.stats.crashes,
            "worker_takeovers": int(svc.m_takeovers.value(by="worker")),
            "request_takeovers": int(svc.m_takeovers.value(by="request")),
            "fenced_steps": int(svc.m_fenced.total()),
            "rail_deduped": self.rail.deduped,
            "keys_expired": int(svc.m_expired.total()),
            "latency_ms": {k: round(v, 1) for k, v in lat.items()},
            "busiest_shard_utilisation": round(max(self.shard_busy) / window_ms, 3),
            "shard_utilisation": [round(b / window_ms, 3) for b in self.shard_busy],
            "key_bytes_avg": round(avg_bytes, 1),
            "keys_per_day": int(per_s * 86_400),
            "key_storage_gb_per_day": round(per_s * 86_400 * avg_bytes / 1e9, 2),
            "key_storage_gb_held": round(per_s * min(cfg.ttl_ms, DAY_MS) / 1000 * avg_bytes / 1e9, 3),
        }


def correctness_configs() -> list[SimConfig]:
    """Table 1: the same workload and failures with and without keys, without the worker, short TTL."""
    return [
        SimConfig("no idempotency keys", use_keys=False),
        SimConfig("idempotency keys, TTL 24 h, recovery worker"),
        SimConfig("idempotency keys, no recovery worker", recovery_worker=False),
        SimConfig("idempotency keys, TTL 60 s (shorter than retries)", ttl_ms=60_000),
    ]


def partition_configs() -> list[SimConfig]:
    """Table 2: 1, 4 and 16 shards at 1,000 transfers/s with one client sending 15%, then that client split."""
    base = dict(rate_per_s=1_000.0, duration_s=10.0, hot_share=0.15, tx_ms=0.3, offline_prob=0.0)
    return [
        SimConfig("1 shard (overloaded)", shards=1, **base),
        SimConfig("1 shard, shed load when the queue passes 100 ms", shards=1, shed_queue_ms=100, **base),
        SimConfig("4 shards", shards=4, **base),
        SimConfig("16 shards", shards=16, **base),
        SimConfig("16 shards, hot client split by account (8)", shards=16, hot_split=8, **base),
    ]


def run_all() -> dict:
    """Both tables (what ``make load-test`` prints and the golden file pins)."""
    return {
        "correctness": [Simulation(c).run() for c in correctness_configs()],
        "partitioning": [Simulation(c).run() for c in partition_configs()],
    }
