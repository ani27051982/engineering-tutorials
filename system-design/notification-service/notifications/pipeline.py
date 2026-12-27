"""The delivery tier at scale: partitions, lanes, worker pools, provider routing, receipts.

:class:`~notifications.service.NotificationService` decides and queues; this
module is what runs behind the queue when there are millions of deliveries.
It is event driven on an :class:`EventLoop` (a virtual clock in
milliseconds), so the load test can push a million-user campaign through it
in seconds and get the same numbers on every machine, and so tests can make a
provider fail at an exact moment.

Shape (see the "Going deeper" section of the README for the picture):

* **Pools.** One worker pool per channel (SMS, push). Each pool has ``P``
  partitions per lane, a :class:`~notifications.partitioning.ConsumerGroup`
  that assigns partitions to its workers, and workers with a fixed number of
  in-flight slots (async calls). A naive deployment shares one pool between
  every channel (``shared_pool``), so an SMS outage can stall push.
* **Lanes.** Transactional and bulk work sit in separate partition queues;
  a worker always takes transactional work first and lets bulk hold at most
  ``bulk_worker_share`` of its slots. With ``lanes=False`` everything is one
  FIFO, which is how a campaign ends up in front of an OTP.
* **Ordering.** Partitions are :class:`~notifications.partitioning.KeyedQueue`:
  one user's messages run one at a time, in order; a retrying message blocks
  only its own user.
* **Routing.** Each channel has a :class:`~notifications.providers.ProviderRouter`
  with breakers, concurrency limits (bulk capped at ``bulk_provider_share``)
  and Retry-After cool-downs. A definite failure fails over at once; after an
  ambiguous one (read timeout) the job goes back to the same provider with
  the same key, and if that fails too it waits out the reconcile window for a
  receipt before it fails over (see :mod:`notifications.receipts`).
* **Exactly-once effect.** Every attempt carries the job's dedup key and is
  logged before the call; providers drop repeated keys; receipts arrive as
  callbacks, late, duplicated and out of order.

Provider behaviour (latency, rate limits, outages, timeouts, duplicates of
callbacks) is modelled by :class:`ProviderModel`. Everything else is the
real code of this folder. The HTTP server does not run this pipeline: it uses
the simple worker in :mod:`notifications.service`. Partitions are assigned to
workers once, at the start; no worker joins or leaves during a run.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import itertools
import math
import random
from collections.abc import Callable
from dataclasses import dataclass, field

from notifications.campaigns import BULK, TRANSACTIONAL, AimdRate, Campaign, CampaignFanout, TokenBucket
from notifications.delivery import RetryPolicy
from notifications.metrics import Histogram
from notifications.partitioning import ConsumerGroup, KeyedQueue, partition_for
from notifications.providers import CircuitBreaker, ProviderRouter, ProviderState
from notifications.receipts import ProviderDedup, ReceiptTracker

#: Latency buckets in milliseconds for the simulation's histograms.
LATENCY_BUCKETS_MS = (10, 25, 50, 100, 150, 250, 500, 1_000, 2_500, 5_000, 10_000, 30_000, 60_000)


class EventLoop:
    """A discrete-event scheduler: callbacks run in time order on a virtual clock (ms)."""

    def __init__(self) -> None:
        """Time starts at 0."""
        self.now = 0.0
        self._heap: list[tuple[float, int, Callable, tuple]] = []
        self._seq = itertools.count()
        self.events = 0

    def now_ms(self) -> float:
        """The virtual time, so the loop can serve as a clock."""
        return self.now

    def at(self, t: float, fn: Callable, *args) -> None:
        """Run ``fn(*args)`` at time ``t`` (never in the past)."""
        heapq.heappush(self._heap, (max(t, self.now), next(self._seq), fn, args))

    def run(self, until: float = math.inf) -> None:
        """Run events up to ``until`` (all of them by default)."""
        while self._heap and self._heap[0][0] <= until:
            t, _, fn, args = heapq.heappop(self._heap)
            self.now = t
            self.events += 1
            fn(*args)


@dataclass
class CallResult:
    """What a provider call returned, and what really happened at the provider."""

    duration_ms: float
    outcome: str  # ok | error | throttled | ambiguous
    message_id: str | None = None
    reached_user: bool = False  # the user got a (new) message from this call
    retry_after_ms: float = 0.0


@dataclass
class ProviderModel:
    """A modelled remote provider: latency, rate limit (429), errors, outages, read timeouts, dedup.

    ``outages`` is a list of ``(start_ms, end_ms, kind)``: ``refuse`` fails in
    a few ms (connection refused, 503), ``connect_timeout`` makes the caller
    wait ``connect_timeout_ms`` first. Both are *definite*: the provider never
    got the message. ``ambiguous_rate`` is the share of read timeouts: the
    caller waits ``read_timeout_ms`` and cannot tell whether the message went
    out (half of them did, in this model).
    """

    name: str
    base_ms: float
    per_recipient_ms: float = 0.0
    jitter_ms: float = 20.0
    rate_per_s: float | None = None
    error_rate: float = 0.0
    ambiguous_rate: float = 0.0
    outages: tuple[tuple[float, float, str], ...] = ()
    connect_timeout_ms: float = 500.0
    read_timeout_ms: float = 2_000.0
    honours_dedup: bool = True
    seed: int = 1
    calls: int = field(default=0, init=False)
    _rng: random.Random = field(init=False, repr=False)
    _bucket: TokenBucket | None = field(init=False, repr=False)
    _dedup: ProviderDedup = field(init=False, repr=False)
    _ids: itertools.count = field(init=False, repr=False)

    def __post_init__(self) -> None:
        self._rng = random.Random(self.seed)
        # A one-second window: up to rate_per_s calls in any second, then 429.
        self._bucket = TokenBucket(self.rate_per_s, self.rate_per_s) if self.rate_per_s else None
        self._dedup = ProviderDedup()
        self._ids = itertools.count(1)

    def call(self, key: str, recipients: int, now: float) -> CallResult:
        """One API call for ``recipients`` recipients under idempotency ``key``."""
        self.calls += 1
        for start, end, kind in self.outages:
            if start <= now < end:
                return CallResult(5.0 if kind == "refuse" else self.connect_timeout_ms, "error")
        if self._bucket is not None and not self._bucket.take(1, now):
            wait = self._bucket.wait_ms(1, now)
            # Retry-After is whole seconds on the wire.
            return CallResult(3.0, "throttled", retry_after_ms=max(1_000.0, math.ceil(wait / 1_000) * 1_000))
        rng = self._rng
        if self.error_rate and rng.random() < self.error_rate:
            return CallResult(self.base_ms / 2, "error")
        latency = self.base_ms + self.per_recipient_ms * recipients + rng.expovariate(1 / self.jitter_ms)
        ambiguous = self.ambiguous_rate > 0 and rng.random() < self.ambiguous_rate
        if ambiguous and rng.random() < 0.5:
            return CallResult(self.read_timeout_ms, "ambiguous")  # the request never got through
        existing = self._dedup.check(key, now) if self.honours_dedup else None
        if existing is not None:
            msg_id, reached = existing, False  # a repeat: same id, nothing new for the user
        else:
            msg_id, reached = f"{self.name}-{next(self._ids)}", True
            self._dedup.remember(key, msg_id, now)
        if ambiguous:
            return CallResult(self.read_timeout_ms, "ambiguous", msg_id, reached)
        return CallResult(latency, "ok", msg_id, reached)


@dataclass(frozen=True)
class ProviderSpec:
    """A provider of a channel: its model plus how the router treats it."""

    model: ProviderModel
    weight: float = 1.0
    max_in_flight: int = 64


@dataclass(frozen=True)
class PoolSpec:
    """A worker pool: the channels it serves, its partitions and workers."""

    channels: tuple[str, ...]
    partitions: int = 16
    workers: int = 4
    slots: int = 32


@dataclass(frozen=True)
class PipelineConfig:
    """The design choices the load test compares."""

    name: str
    lanes: bool = True
    ordered: bool = True
    bulk_worker_share: float = 0.5
    bulk_provider_share: float = 0.5
    breakers: bool = True
    failover: bool = True
    dedup_keys: bool = True
    reconcile_ms: float = 5_000.0
    max_attempts: int = 8
    retry_base_ms: int = 500
    retry_cap_ms: int = 16_000
    crash_rate: float = 0.0
    visibility_timeout_ms: float = 5_000.0
    breaker_open_ms: float = 10_000.0
    breaker_probes: int = 1
    campaign_rate: float | None = 20_000.0  # recipients per second; None = as fast as the scan
    aimd: bool = True
    bulk_backlog: int | None = 64  # pause fan-out while this many campaign batches wait
    scan_rate: float = 100_000.0  # audience read speed of the fan-out (recipients per second)
    receipt_duplicate_rate: float = 0.05
    window_ms: float = 2_000.0
    seed: int = 1


@dataclass
class Job:
    """One delivery: a message to one user, or one campaign batch."""

    job_id: str
    kind: str  # otp | order | campaign
    channel: str
    lane: str
    key: str  # partition and ordering key: the user id, or the batch's dedup key
    dedup_key: str
    created_at: float
    recipients: int = 1
    seq: int = 0
    attempts: int = 0
    backoffs: int = 0
    throttled: int = 0
    tried: set[str] = field(default_factory=set)
    pending: tuple[str, float] | None = None  # (provider, since): an attempt whose result is unknown
    last_attempt: tuple[str, float] | None = None  # the attempt log, written before each call


@dataclass
class _Worker:
    name: str
    pool: str
    slots: int
    bulk_slots: int
    partitions: list[int] = field(default_factory=list)
    in_flight: int = 0
    bulk_in_flight: int = 0
    rr: dict[str, int] = field(default_factory=lambda: {TRANSACTIONAL: 0, BULK: 0})
    wake_at: float = math.inf


class DeliveryPipeline:
    """Partitioned, laned, multi-provider delivery on an event loop."""

    def __init__(self, loop: EventLoop, config: PipelineConfig, pools: dict[str, PoolSpec],
                 providers: dict[str, list[ProviderSpec]], tracker: ReceiptTracker | None = None) -> None:
        """Build pools, partitions, consumer groups and routers."""
        self.loop = loop
        self.cfg = config
        self.tracker = tracker if tracker is not None else ReceiptTracker()
        self.retry = RetryPolicy(max_attempts=config.max_attempts, base_delay_ms=config.retry_base_ms,
                                 max_delay_ms=config.retry_cap_ms, jitter_percent=20, seed=config.seed)
        self._rng = random.Random(config.seed * 7919 + 1)
        self._ids = itertools.count(1)
        self.pool_of: dict[str, str] = {}
        self.queues: dict[str, dict[str, list[KeyedQueue]]] = {}
        self.groups: dict[str, ConsumerGroup] = {}
        self.workers: dict[str, list[_Worker]] = {}
        self._owner: dict[tuple[str, int], _Worker] = {}
        for pname, spec in pools.items():
            for ch in spec.channels:
                self.pool_of[ch] = pname
            self.queues[pname] = {lane: [KeyedQueue(config.ordered) for _ in range(spec.partitions)]
                                  for lane in (TRANSACTIONAL, BULK)}
            group = self.groups[pname] = ConsumerGroup(spec.partitions)
            names = [f"{pname}-w{i}" for i in range(spec.workers)]
            group.rebalance(names)
            bulk_slots = max(1, int(spec.slots * config.bulk_worker_share)) if config.lanes else spec.slots
            ws = [_Worker(n, pname, spec.slots, bulk_slots, group.partitions_of(n)) for n in names]
            self.workers[pname] = ws
            for w in ws:
                for p in w.partitions:
                    self._owner[(pname, p)] = w
        self.models: dict[str, ProviderModel] = {}
        self.routers: dict[str, ProviderRouter] = {}
        for ch, specs in providers.items():
            used = specs if config.failover else specs[:1]
            states = []
            for s in used:
                self.models[s.model.name] = s.model
                breaker = (CircuitBreaker(open_ms=config.breaker_open_ms, half_open_probes=config.breaker_probes)
                           if config.breakers else None)
                states.append(ProviderState(s.model.name, s.weight, s.max_in_flight,
                                            config.bulk_provider_share if config.lanes else 1.0, breaker))
            self.routers[ch] = ProviderRouter(states)
        self._waiting: dict[str, dict[str, _Worker]] = {ch: {} for ch in providers}
        self._router_wake: dict[str, float] = {}
        # Results.
        self.latency = {k: Histogram(f"{k}_latency_ms", f"{k} accept to provider acceptance (ms)",
                                     LATENCY_BUCKETS_MS, window=None) for k in ("otp", "order")}
        self.inbox: dict[str, int] = {}  # dedup key -> times a user saw it
        self._recipients_of: dict[str, int] = {}
        self.calls: dict[str, dict[str, int]] = {}
        self.counts = {"submitted": 0, "done": 0, "dead_lettered": 0, "reconciled": 0, "crashes": 0,
                       "failovers": 0, "ordering_violations": 0, "recipients_sent": 0, "throttled": 0}
        self.dead_by_kind: dict[str, int] = {}
        self.windows: dict[int, dict[str, float]] = {}
        self._last_seq: dict[str, int] = {}
        self.campaign: dict | None = None

    # -- submitting --------------------------------------------------------------------
    def submit(self, kind: str, channel: str, key: str, lane: str = TRANSACTIONAL, recipients: int = 1,
               dedup_key: str | None = None, seq: int = 0) -> Job:
        """Queue one delivery now; it lands in the partition of ``key``."""
        now = self.loop.now
        jid = f"j{next(self._ids)}"
        job = Job(jid, kind, channel, lane, key, dedup_key or f"{jid}:{channel}", now, recipients, seq)
        self.counts["submitted"] += 1
        self._enqueue(job, now)
        return job

    def _queue_of(self, job: Job) -> tuple[KeyedQueue, _Worker]:
        pname = self.pool_of[job.channel]
        lane = job.lane if self.cfg.lanes else TRANSACTIONAL
        p = partition_for(job.key, len(self.queues[pname][lane]))
        return self.queues[pname][lane][p], self._owner[(pname, p)]

    def _enqueue(self, job: Job, now: float) -> None:
        q, worker = self._queue_of(job)
        q.push(job.key, job, now)
        self._pump(worker)

    # -- workers -----------------------------------------------------------------------
    def _take(self, w: _Worker, lane: str, now: float):
        queues = self.queues[w.pool][lane]
        n = len(w.partitions)
        start = w.rr[lane]
        for i in range(n):
            idx = (start + i) % n
            q = queues[w.partitions[idx]]
            got = q.pop(now)
            if got is not None:
                w.rr[lane] = (idx + 1) % n
                return q, got[0], got[1]
        return None

    def _pump(self, w: _Worker) -> None:
        now = self.loop.now
        while w.in_flight < w.slots:
            got = self._take(w, TRANSACTIONAL, now)
            lane = TRANSACTIONAL
            if got is None and self.cfg.lanes and w.bulk_in_flight < w.bulk_slots:
                got = self._take(w, BULK, now)
                lane = BULK
            if got is None:
                break
            q, key, job = got
            if not self._dispatch(w, q, key, job, lane, now):
                break
        self._schedule_wake(w, now)

    def _schedule_wake(self, w: _Worker, now: float) -> None:
        t = math.inf
        for lane in (TRANSACTIONAL, BULK):
            queues = self.queues[w.pool][lane]
            for p in w.partitions:
                r = queues[p].next_ready_at()
                if r is not None and now < r < t:
                    t = r
        if t < math.inf and (t < w.wake_at or w.wake_at <= now):
            w.wake_at = t
            self.loop.at(t, self._wake, w, t)

    def _wake(self, w: _Worker, t: float) -> None:
        if w.wake_at == t:
            w.wake_at = math.inf
        self._pump(w)

    def _wait_for_provider(self, w: _Worker, channel: str, now: float) -> None:
        self._waiting[channel][w.name] = w
        t = self.routers[channel].next_change_at(now)
        if t is not None and self._router_wake.get(channel, -1.0) != t:
            self._router_wake[channel] = t
            self.loop.at(t, self._wake_waiting, channel)

    def _wake_waiting(self, channel: str) -> None:
        waiting = self._waiting[channel]
        self._waiting[channel] = {}
        for w in waiting.values():
            self._pump(w)

    # -- one attempt -------------------------------------------------------------------
    def _dispatch(self, w: _Worker, q: KeyedQueue, key: str, job: Job, lane: str, now: float) -> bool:
        """Start one provider call for ``job``; False if no provider can take it now (job put back)."""
        bulk = lane == BULK and self.cfg.lanes
        router = self.routers[job.channel]
        name = None
        if job.pending is not None:
            provider, since = job.pending
            if self.tracker.reached_user(job.dedup_key):
                # A receipt proves the earlier attempt got through: finish without sending again.
                self.counts["reconciled"] += 1
                self._finish(q, key, job, now)
                return True
            # It failed again after the timeout (it is in ``tried``): leave it alone, a receipt may still come.
            gave_up = provider in job.tried
            if provider in router.providers and not gave_up:
                name = router.acquire(now, bulk, only=provider)
            if name is None:
                # Compare against the deadline itself, never ``now - since < window``: with floats the
                # two can disagree, and a retry "at the deadline" that is not after ``now`` spins forever.
                deadline = since + self.cfg.reconcile_ms
                if now < deadline:
                    # Wait for a receipt (or for the provider to come back) before failing over.
                    nxt = router.next_change_at(now)
                    t = min(deadline, nxt if nxt is not None else math.inf, now + 500.0)
                    q.retry(key, t)
                    return True
                job.pending = None  # no receipt within the window: it did not get through
                if len(router.providers) > 1:
                    self.counts["failovers"] += 1
        if name is None:
            name = router.acquire(now, bulk, exclude=frozenset(job.tried))
            if name is None and job.tried:
                # Every provider not yet tried is unavailable (breaker open, cooling, full): back off,
                # then start over with all of them. Waiting here would stall the worker's other jobs.
                job.tried.clear()
                job.backoffs += 1
                q.retry(key, now + self.retry.delay_ms(job.backoffs))
                return True
            if name is None:
                q.release(key)
                self._wait_for_provider(w, job.channel, now)
                return False
        w.in_flight += 1
        if bulk:
            w.bulk_in_flight += 1
        job.attempts += 1
        # The attempt log is written before the call: after a crash the retry knows where it went.
        job.last_attempt = (name, now)
        sent_key = job.dedup_key if self.cfg.dedup_keys else f"{job.dedup_key}#{job.attempts}"
        res = self.models[name].call(sent_key, job.recipients, now)
        self.loop.at(now + res.duration_ms, self._complete, w, q, key, job, bulk, name, res)
        return True

    def _complete(self, w: _Worker, q: KeyedQueue, key: str, job: Job, bulk: bool, name: str,
                  res: CallResult) -> None:
        now = self.loop.now
        cfg = self.cfg
        w.in_flight -= 1
        if bulk:
            w.bulk_in_flight -= 1
        router = self.routers[job.channel]
        router.release(name, now, res.outcome, bulk, res.retry_after_ms, started=job.last_attempt[1])
        stats = self.calls.setdefault(name, {"ok": 0, "error": 0, "throttled": 0, "ambiguous": 0})
        stats[res.outcome] += 1
        win = self._window(now)
        win[f"{name}:{res.outcome}"] = win.get(f"{name}:{res.outcome}", 0) + 1
        if res.reached_user:
            self.inbox[job.dedup_key] = self.inbox.get(job.dedup_key, 0) + 1
            self._recipients_of[job.dedup_key] = job.recipients
            self._schedule_receipts(name, res.message_id, job, now)
        if res.outcome == "ok":
            if cfg.crash_rate and self._rng.random() < cfg.crash_rate:
                # The worker dies after the provider accepted, before it acknowledged the job.
                # The queue hands the job out again after the visibility timeout.
                self.counts["crashes"] += 1
                if cfg.dedup_keys:
                    job.pending = job.last_attempt  # read back from the attempt log on redelivery
                q.retry(key, now + cfg.visibility_timeout_ms)
            else:
                job.pending = None
                self.tracker.register_send(job.dedup_key, name, res.message_id, now)
                self._finish(q, key, job, now)
        elif res.outcome == "throttled":
            self.counts["throttled"] += 1
            job.throttled += 1
            job.attempts -= 1  # a 429 is the provider pacing us, not a failed attempt
            if bulk and self.campaign is not None and self.campaign["aimd"] is not None:
                self.campaign["aimd"].on_throttled(now)
            q.retry(key, now)
        elif res.outcome == "error":
            # Definite: this call reached nobody. An earlier ambiguous attempt (pending) stays unresolved.
            job.tried.add(name)
            if job.attempts >= cfg.max_attempts:
                self._dead_letter(q, key, job)
            elif len(job.tried) < len(router.providers):
                if job.pending is None:
                    self.counts["failovers"] += 1
                q.retry(key, now)  # with a timeout still unresolved, _dispatch waits for the receipt first
            else:
                job.tried.clear()
                job.backoffs += 1
                q.retry(key, now + self.retry.delay_ms(job.backoffs))
        else:  # ambiguous: retry the same provider, or reconcile, before failing over
            if cfg.dedup_keys:
                if job.pending is not None and len(router.providers) > 1:
                    job.tried.add(name)  # the second timeout in a row: wait for a receipt, then go elsewhere
                job.pending = (name, now)
            else:
                job.tried.add(name)
            if job.attempts >= cfg.max_attempts:
                self._dead_letter(q, key, job)
            else:
                job.backoffs += 1
                q.retry(key, now + self.retry.delay_ms(job.backoffs))
        self._pump(w)
        if self._waiting[job.channel]:
            self._wake_waiting(job.channel)

    def _schedule_receipts(self, provider: str, msg_id: str, job: Job, now: float) -> None:
        """Provider callbacks: "sent" then "delivered", arriving late, sometimes reversed or twice."""
        rng = self._rng
        statuses = [("delivered", now + 100.0 + rng.uniform(100.0, 1_500.0))]
        if job.kind != "campaign":
            statuses.insert(0, ("sent", now + 100.0))
        for status, event_at in statuses:
            arrivals = [event_at + rng.uniform(0.0, 2_500.0)]
            if rng.random() < self.cfg.receipt_duplicate_rate:
                arrivals.append(arrivals[0] + rng.uniform(0.0, 2_000.0))
            for t in arrivals:
                self.loop.at(t, self.tracker.on_callback, provider, msg_id, status, event_at,
                             f"{msg_id}:{status}", job.dedup_key)

    def _finish(self, q: KeyedQueue, key: str, job: Job, now: float) -> None:
        q.ack(key)
        self.counts["done"] += 1
        if job.kind in self.latency:
            self.latency[job.kind].observe(now - job.created_at)
        if job.kind == "order":
            if job.seq < self._last_seq.get(job.key, -1):
                self.counts["ordering_violations"] += 1
            self._last_seq[job.key] = max(job.seq, self._last_seq.get(job.key, -1))
        self.counts["recipients_sent"] += job.recipients
        win = self._window(now)
        win["recipients"] = win.get("recipients", 0) + job.recipients
        win[f"{job.kind}_done"] = win.get(f"{job.kind}_done", 0) + 1
        if job.kind == "campaign":
            self._campaign_progress(job, now)

    def _dead_letter(self, q: KeyedQueue, key: str, job: Job) -> None:
        q.ack(key)  # removed from the partition, parked for an operator
        self.counts["dead_lettered"] += 1
        self.dead_by_kind[job.kind] = self.dead_by_kind.get(job.kind, 0) + 1
        if job.kind == "campaign":
            self._campaign_progress(job, self.loop.now, failed=True)

    def _window(self, now: float) -> dict[str, float]:
        idx = int(now // self.cfg.window_ms)
        win = self.windows.get(idx)
        if win is None:
            win = self.windows[idx] = {}
        return win

    # -- campaigns ---------------------------------------------------------------------
    def start_campaign(self, campaign: Campaign, at: float) -> None:
        """Fan ``campaign`` out from time ``at`` with the configured throttle and backpressure."""
        cfg = self.cfg
        rate = cfg.campaign_rate
        aimd = AimdRate(rate, rate / 8, rate / 10) if (rate and cfg.aimd) else None
        bucket = TokenBucket(rate, campaign.batch_size, at) if rate else None
        self.campaign = {"campaign": campaign, "fanout": CampaignFanout(campaign), "bucket": bucket, "aimd": aimd,
                         "started_at": at, "finished_at": None, "batches_done": 0, "batches_failed": 0,
                         "queued": 0, "paused": False, "rate_samples": []}
        self.loop.at(at, self._fanout_step)

    def _fanout_step(self) -> None:
        c = self.campaign
        now = self.loop.now
        fan: CampaignFanout = c["fanout"]
        if fan.done():
            return
        if self.cfg.bulk_backlog is not None and c["queued"] >= self.cfg.bulk_backlog:
            c["paused"] = True  # backpressure: resumed when a batch completes
            return
        bucket: TokenBucket | None = c["bucket"]
        if bucket is not None:
            if c["aimd"] is not None:
                bucket.set_rate(c["aimd"].tick(now), now)
            size = c["campaign"].batch_size
            wait = bucket.wait_ms(size, now)
            if wait > 0:
                self.loop.at(now + wait, self._fanout_step)
                return
            bucket.take(size, now)
            c["rate_samples"].append((now, bucket.rate))
        batch = fan.next_batch()
        self.submit("campaign", c["campaign"].channel, batch.dedup_key, BULK, batch.recipients, batch.dedup_key)
        fan.commit()
        c["queued"] += 1
        scan_ms = c["campaign"].batch_size * 1_000 / self.cfg.scan_rate
        self.loop.at(now + scan_ms, self._fanout_step)

    def _campaign_progress(self, job: Job, now: float, failed: bool = False) -> None:
        c = self.campaign
        c["queued"] -= 1
        c["batches_failed" if failed else "batches_done"] += 1
        if c["batches_done"] + c["batches_failed"] == c["campaign"].batches:
            c["finished_at"] = now
        if c["paused"]:
            c["paused"] = False
            self.loop.at(now, self._fanout_step)

    # -- results -----------------------------------------------------------------------
    def duplicates(self) -> int:
        """Recipients who saw a message more than once (user-visible duplicates)."""
        return sum((n - 1) * self._recipients_of[k] for k, n in self.inbox.items() if n > 1)

    def provider_summary(self) -> dict:
        """Calls and failure share per provider, breaker openings included."""
        out = {}
        for ch, router in self.routers.items():
            for name, st in router.providers.items():
                c = self.calls.get(name, {"ok": 0, "error": 0, "throttled": 0, "ambiguous": 0})
                total = sum(c.values())
                opens = 0 if st.breaker is None else sum(1 for _, s in st.breaker.transitions if s == "open")
                out[name] = {"channel": ch, "calls": total, **c,
                             "error_rate": round((c["error"] + c["ambiguous"]) / total, 4) if total else 0.0,
                             "breaker_opens": opens}
        return out
