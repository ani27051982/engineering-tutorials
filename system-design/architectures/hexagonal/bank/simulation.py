"""Discrete-event simulation on a virtual clock that drives the real core and the real adapters.

Nothing here reimplements the bank. Every request calls the real
:class:`~bank.domain.service.BankService`, built by the real composition root
(:func:`bank.bootstrap.build`), on the real in-memory or sqlite3 store, through
the real anti-corruption layer to the fake legacy switch. Only **time** is
modelled, so every number is the same on every machine:

* **Order of events.** Everything happens in the order of the virtual clock.
  A payout really blocks inside the payment port, so it runs on a thread of
  its own that stands still until the clock has reached the end of the call;
  exactly one thread runs at any time. The breaker therefore learns of a
  timeout when it happens, not when the request arrives. Reads and commits
  of one request run in one go, so optimistic conflicts are not modelled.
* **Arrivals.** A Poisson process at ``rate_per_s``: ``1 - payout_share -
  read_share`` transfers, ``payout_share`` payouts, ``read_share`` balance
  reads. ``hot_share`` of transfers debit one of ``hot_accounts`` busy
  accounts (merchants, payroll), the rest pick uniformly from ``accounts``.
* **Workers.** A request needs one of ``workers`` server threads for its
  whole life, including the time it waits on a slow port. When all are busy
  it queues (FIFO). This is how a hanging payment API starves transfers.
* **Repository.** A read costs ``read_ms``. A commit holds its shard for
  ``commit_ms``; a commit over two shards holds both at once for
  ``commit_ms + two_pc_ms`` (the extra prepare round). A busy shard queues
  the commit. Adding a shard holds every shard while rows are copied
  (``copy_ms_per_row``), as :meth:`Store.add_shard` really does.
* **Payment port.** The legacy switch takes ``legacy_base_ms`` plus an
  exponential tail; ``legacy_slow_prob`` of calls take ``legacy_slow_ms``
  (processed, but past the timeout); during ``outage`` it hangs for
  ``outage_hang_ms``. The ACL's timeout and breaker are the real ones.
* **Background.** The outbox relay runs every ``notify_every_ms``
  (``notifier_ms`` per notification); the payout resumer every
  ``resume_every_ms``, one payout after the other, for payouts whose claim
  has run out. They have their own threads and do not take request workers.

Measured per configuration: throughput, rejections, payouts still pending,
**double payouts** at the switch, whether money is conserved, request
latency p50/p95/p99 (overall, transfers, payouts), time spent queued for a
worker, p50/p99 **per port** (repository, payments, notifier), the busiest
shard's utilisation and the share of transfers that crossed shards.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import heapq
import itertools
import random
import threading
from collections import deque
from collections.abc import Callable
from dataclasses import asdict, dataclass, replace
from typing import Any

from bank.adapters.store import Store
from bank.bootstrap import Config, build
from bank.clock import SequentialIds
from bank.domain.commands import OpenAccount, RequestPayout, TransferMoney
from bank.domain.model import PENDING, SUCCEEDED
from bank.metrics import nearest_rank

READ_MS = {"memory": 0.002, "sqlite": 0.05}
COMMIT_MS = {"memory": 0.02, "sqlite": 1.2}


@dataclass(frozen=True)
class SimConfig:
    """One simulated configuration (every field is written into the golden file)."""

    name: str
    store: str = "sqlite"
    shards: int = 4
    rate_per_s: float = 1_000.0
    duration_s: float = 5.0
    accounts: int = 2_000
    hot_accounts: int = 10
    hot_share: float = 0.2
    payout_share: float = 0.10
    read_share: float = 0.05
    workers: int = 64
    net_ms: float = 0.5
    two_pc_ms: float = 0.5
    copy_ms_per_row: float = 0.01
    legacy_base_ms: float = 40.0
    legacy_tail_ms: float = 20.0
    legacy_slow_prob: float = 0.0
    legacy_slow_ms: float = 3_000.0
    outage: tuple[float, float] | None = None
    outage_hang_ms: float = 30_000.0
    payment_timeout_ms: float = 1_000.0
    breaker: bool = True
    breaker_open_ms: float = 2_000.0
    query_before_retry: bool = True
    add_shard_at_s: float | None = None
    notify_every_ms: float = 100.0
    notifier_ms: float = 1.0
    resume_every_ms: float = 1_000.0
    resume_limit: int = 200
    drain_limit_s: float = 300.0
    seed: int = 42


class SimClock:
    """The virtual clock. ``cursor`` is "now" for the request being executed; sleeping moves it."""

    def __init__(self) -> None:
        self.cursor = 0.0

    def now_ms(self) -> float:
        return self.cursor

    def sleep_ms(self, ms: float) -> None:
        self.cursor += max(0.0, ms)


class ShardTime:
    """Busy intervals per shard; a commit takes the earliest gap where all its shards are free."""

    def __init__(self) -> None:
        self.starts: dict[int, list[float]] = {}
        self.ends: dict[int, list[float]] = {}
        self.busy: dict[int, float] = {}

    def _earliest(self, shard: int, t: float, dur: float) -> float:
        starts, ends = self.starts.setdefault(shard, []), self.ends.setdefault(shard, [])
        s = t
        for j in range(bisect.bisect_right(ends, t), len(starts)):
            if starts[j] >= s + dur:
                break
            s = max(s, ends[j])
        return s

    def reserve(self, shards: list[int], t: float, dur: float) -> float:
        """Book ``dur`` ms on every shard in ``shards`` at the earliest common gap at or after ``t``."""
        start = t
        while True:
            later = max(self._earliest(s, start, dur) for s in shards)
            if later == start:
                break
            start = later
        for s in shards:
            self._insert(s, start, start + dur)
            self.busy[s] = self.busy.get(s, 0.0) + dur
        return start

    def _insert(self, shard: int, a: float, b: float) -> None:
        starts, ends = self.starts[shard], self.ends[shard]
        i = bisect.bisect_left(starts, a)
        starts.insert(i, a)
        ends.insert(i, b)
        # merge with neighbours that touch, so the lists stay short under load
        j = max(0, i - 1)
        while j + 1 < len(starts):
            if ends[j] >= starts[j + 1] - 1e-9:
                ends[j] = max(ends[j], ends[j + 1])
                del starts[j + 1], ends[j + 1]
            elif j >= i:
                break
            else:
                j += 1


class ModelledStore(Store):
    """The real :class:`Store`, plus the time its commits and rebalances take on the virtual clock."""

    sim: Simulation

    def commit(self, ops) -> None:
        shards = sorted({self.router.shard_of(op.route) for op in ops})
        cfg = self.sim.cfg
        dur = COMMIT_MS[self.kind] + (cfg.two_pc_ms if len(shards) > 1 else 0.0)
        clock = self.sim.clock
        clock.cursor = self.sim.shard_time.reserve(shards, clock.cursor, dur) + dur
        super().commit(ops)

    def add_shard(self, backend):
        report = super().add_shard(backend)
        clock = self.sim.clock
        dur = report.rows_moved * self.sim.cfg.copy_ms_per_row
        clock.cursor = self.sim.shard_time.reserve(list(range(len(self.backends))), clock.cursor, dur) + dur
        return report


class _ReadCost:
    """A backend whose reads advance the virtual clock by ``read_ms``."""

    _READS = frozenset({"get_account", "entries", "get_command", "get_payout", "pending_payouts", "pending_events"})

    def __init__(self, inner: Any, sim: Simulation) -> None:
        self._inner, self._sim = inner, sim

    def __getattr__(self, name: str) -> Any:
        attr = getattr(self._inner, name)
        if name not in self._READS:
            return attr

        def read(*args, **kwargs):
            self._sim.clock.cursor += READ_MS[self._inner.kind]
            return attr(*args, **kwargs)

        return read


class _NotifierCost:
    def __init__(self, inner: Any, sim: Simulation) -> None:
        self._inner, self._sim = inner, sim

    def send(self, notification) -> None:
        self._sim.clock.cursor += self._sim.cfg.notifier_ms
        self._inner.send(notification)


class _PaymentsInOrder:
    """The payment port, called only when everything that happens before that moment has happened."""

    def __init__(self, inner: Any, sim: Simulation) -> None:
        self._inner, self._sim = inner, sim

    def pay_out(self, request) -> Any:
        self._sim.sleep_ms(0.0)
        return self._inner.pay_out(request)


class _Task:
    """Real blocking code on a thread that runs only between :meth:`step` and its next ``pause``."""

    def __init__(self, sim: Simulation, fn: Callable[[], None]) -> None:
        self._sim, self._fn = sim, fn
        self._go, self._stopped = threading.Semaphore(0), threading.Semaphore(0)
        self._error: BaseException | None = None
        threading.Thread(target=self._run, daemon=True).start()

    def _run(self) -> None:
        self._go.acquire()
        try:
            self._fn()
        except BaseException as err:  # noqa: BLE001 - raised again in the scheduler's thread
            self._error = err
        self._stopped.release()

    def step(self) -> None:
        """Let the code run until it pauses or ends."""
        self._sim.task = self
        self._go.release()
        self._stopped.acquire()
        self._sim.task = None
        if self._error is not None:
            raise self._error

    def pause(self) -> None:
        """Called by the code itself: stand still until the next step."""
        self._stopped.release()
        self._go.acquire()


class Simulation:
    """One run of one configuration."""

    def __init__(self, cfg: SimConfig) -> None:
        self.cfg = cfg
        self.clock = SimClock()
        self.shard_time = ShardTime()
        self.rng = random.Random(cfg.seed)
        self.task: _Task | None = None
        self._events: list[tuple[float, int, Callable[[], None]]] = []
        self._seq = itertools.count()
        config = Config(store=cfg.store, shards=cfg.shards, payments="legacy",
                        payment_timeout_ms=cfg.payment_timeout_ms, breaker=cfg.breaker,
                        breaker_open_ms=cfg.breaker_open_ms, legacy_base_ms=cfg.legacy_base_ms,
                        legacy_tail_ms=cfg.legacy_tail_ms,
                        legacy_slow_prob=cfg.legacy_slow_prob, legacy_slow_ms=cfg.legacy_slow_ms,
                        query_before_retry=cfg.query_before_retry, seed=cfg.seed)

        def factory(backends, **kw):
            store = ModelledStore(backends, **kw)
            store.sim = self
            return store

        self.app = build(config, clock=self.clock, ids=SequentialIds(), now=lambda: self.clock.cursor / 1000,
                         sleep_ms=self.sleep_ms, wrap_backend=lambda b: _ReadCost(b, self),
                         window=None, store_factory=factory)
        self.app.service.notifier._target = _NotifierCost(self.app.notifier, self)
        self.app.service.payments._target = _PaymentsInOrder(self.app.payments, self)
        switch_call = self.app.switch.call

        def call(line: str, timeout_ms: float) -> str:
            self._set_outage(self.clock.cursor)
            return switch_call(line, timeout_ms)

        self.app.switch.call = call

    def at(self, t: float, fn: Callable[[], None]) -> None:
        """Run ``fn`` when the virtual clock reaches ``t`` (in the order asked for, if several share a time)."""
        heapq.heappush(self._events, (t, next(self._seq), fn))

    def sleep_ms(self, ms: float) -> None:
        """Wait inside the payment port: everything else that happens until then happens first."""
        self.at(self.clock.cursor + ms, self.task.step)
        self.task.pause()

    def run(self) -> dict[str, Any]:
        cfg, rng, svc, clock = self.cfg, self.rng, self.app.service, self.clock
        accounts = [f"a{i:05d}" for i in range(cfg.accounts)]
        initial = 10**9
        for a in accounts:
            svc.open_account(OpenAccount(a, a, "USD", initial))
        svc.dispatch_notifications(limit=10 * cfg.accounts)
        self.shard_time = ShardTime()  # setup is not part of the measured run
        hot = accounts[: cfg.hot_accounts]

        lat: dict[str, list[float]] = {"all": [], "transfer": [], "payout": [], "read": []}
        queued: list[float] = []
        counts = {"requests": 0, "transfers": 0, "payouts": 0, "reads": 0, "rejected": 0, "cross_shard": 0,
                  "errors": 0, "answered_in_window": 0}
        horizon = cfg.duration_s * 1000
        waiting: deque[tuple] = deque()
        state: dict[str, Any] = {"free": cfg.workers, "rebalanced": None, "pending_at_end": 0, "drained": None}

        def arrive(n: int, t: float) -> None:
            r = rng.random()
            kind = "payout" if r < cfg.payout_share else "read" if r < cfg.payout_share + cfg.read_share else "transfer"
            if kind == "transfer":
                src = rng.choice(hot) if rng.random() < cfg.hot_share else rng.choice(accounts)
                dst = rng.choice(accounts)
                while dst == src:
                    dst = rng.choice(accounts)
                amount = rng.randint(1, 10_000)
            else:
                src, dst, amount = rng.choice(accounts), None, rng.randint(1, 10_000)
            counts["requests"] += 1
            self.at(t + cfg.net_ms, lambda: enter((n, t, kind, src, dst, amount)))
            following = t + rng.expovariate(cfg.rate_per_s / 1000)
            if following < horizon:
                self.at(following, lambda: arrive(n + 1, following))

        def enter(job: tuple) -> None:
            if state["free"]:
                start(job)
            else:
                waiting.append(job)

        def start(job: tuple) -> None:
            """Give the job a worker. Only a payout can block, so only a payout needs a thread."""
            state["free"] -= 1
            queued.append(clock.cursor - job[1] - cfg.net_ms)
            if job[2] == "payout":
                _Task(self, lambda: serve(*job)).step()
            else:
                serve(*job)

        def serve(n: int, t: float, kind: str, src: str, dst: str | None, amount: int) -> None:
            try:
                if kind == "transfer":
                    counts["transfers"] += 1
                    counts["cross_shard"] += self.app.store.shard_of(src) != self.app.store.shard_of(dst)
                    o = svc.transfer(TransferMoney(src, dst, amount, "USD", f"t{n}"))
                elif kind == "payout":
                    counts["payouts"] += 1
                    o = svc.payout(RequestPayout(src, f"ben-{n % 50}", amount, "USD", f"p{n}"))
                else:
                    counts["reads"] += 1
                    svc.get_account(src)
                    o = None
                counts["rejected"] += bool(o and o.kind == "rejected")
            except Exception:  # noqa: BLE001 - counted, the run goes on
                counts["errors"] += 1
            end = clock.cursor
            counts["answered_in_window"] += end + cfg.net_ms <= horizon
            latency = end + cfg.net_ms - t
            lat["all"].append(latency)
            lat[kind].append(latency)
            self.at(end, leave)

        def leave() -> None:
            state["free"] += 1
            if waiting:
                start(waiting.popleft())
            note_drained()

        def note_drained() -> None:
            """After the last arrival: when is every request answered and no payout pending any more?"""
            if (state["drained"] is None and clock.cursor >= horizon and state["free"] == cfg.workers
                    and not self._pending()):
                state["drained"] = round((clock.cursor - horizon) / 1000, 1)

        def notify(t: float) -> None:
            svc.dispatch_notifications(limit=1_000)
            if t + cfg.notify_every_ms < horizon:
                self.at(t + cfg.notify_every_ms, lambda: notify(t + cfg.notify_every_ms))

        def resume(t: float) -> None:
            svc.resume_payouts(limit=cfg.resume_limit)
            following = max(t + cfg.resume_every_ms, clock.cursor)
            note_drained()
            if state["drained"] is None and following <= horizon + cfg.drain_limit_s * 1000:
                self.at(following, _Task(self, lambda: resume(following)).step)

        def add_shard() -> None:
            state["rebalanced"] = self.app.add_shard()

        def last_arrival_time() -> None:
            state["pending_at_end"] = self._pending()
            note_drained()

        first = rng.expovariate(cfg.rate_per_s / 1000)
        self.at(first, lambda: arrive(1, first))
        self.at(cfg.notify_every_ms, lambda: notify(cfg.notify_every_ms))
        self.at(cfg.resume_every_ms, _Task(self, lambda: resume(cfg.resume_every_ms)).step)
        if cfg.add_shard_at_s is not None:
            self.at(cfg.add_shard_at_s * 1000, add_shard)
        self.at(horizon, last_arrival_time)
        while self._events:
            clock.cursor, _, event = heapq.heappop(self._events)
            event()
        svc.dispatch_notifications(limit=10**9)
        report = self._report(counts, lat, queued, initial, state["rebalanced"])
        report["payouts_pending_at_end"] = state["pending_at_end"]
        report["payouts_drained_after_s"] = state["drained"]
        self.app.close()
        return report

    def _pending(self) -> int:
        return len(self.app.store.read_all(lambda b: b.pending_payouts(10**9)))

    def _set_outage(self, at_ms: float) -> None:
        out = self.cfg.outage
        hanging = out is not None and out[0] * 1000 <= at_ms < out[1] * 1000
        self.app.switch.hang_ms = self.cfg.outage_hang_ms if hanging else None

    def _report(self, counts, lat, queued, initial, rebalanced) -> dict[str, Any]:
        cfg, app = self.cfg, self.app
        paid = app.store.read_all(_all_payouts)
        in_flight = sum(p.amount for p in paid if p.status in (PENDING, SUCCEEDED))
        balances = sum(a.balance for a in app.store.all_accounts())
        refs = app.switch.paid_refs()
        hist = app.registry.get("port_call_duration_seconds")
        ports = {}
        for labels in hist.label_sets():
            ports[labels["port"]] = {"adapter": labels["adapter"],
                                     "p50_ms": round(hist.quantile(0.5, **labels) * 1000, 2),
                                     "p99_ms": round(hist.quantile(0.99, **labels) * 1000, 2),
                                     "calls": hist.count(**labels)}

        def pct(xs):
            return {k: round(nearest_rank(xs, q), 1) for k, q in (("p50", 0.5), ("p95", 0.95), ("p99", 0.99))}

        busy = self.shard_time.busy
        duration_ms = cfg.duration_s * 1000
        return {
            "config": {k: v for k, v in asdict(cfg).items()},
            "requests": counts["requests"],
            "offered_per_s": round(counts["requests"] / cfg.duration_s, 1),
            "throughput_per_s": round(counts["answered_in_window"] / cfg.duration_s, 1),
            "transfers": counts["transfers"], "payouts": counts["payouts"], "reads": counts["reads"],
            "rejected": counts["rejected"], "errors": counts["errors"],
            "cross_shard_share": round(counts["cross_shard"] / max(1, counts["transfers"]), 3),
            "payouts_pending_at_end": 0,
            "payouts_drained_after_s": 0.0,
            "payouts_stuck": self._pending(),
            "double_payouts": len(refs) - len(set(refs)),
            "switch_calls": dict(sorted(app.switch.calls.items())),
            "breaker_rejected": app.breaker.rejected if app.breaker else 0,
            "breaker_transitions": [[round(t / 1000, 2), old, new] for t, old, new in
                                    (app.breaker.transitions if app.breaker else [])],
            "money_conserved": balances + in_flight == initial * cfg.accounts,
            "latency_ms": pct(lat["all"]),
            "transfer_latency_ms": pct(lat["transfer"]),
            "payout_latency_ms": pct(lat["payout"]),
            "queued_for_worker_ms": pct(queued),
            "ports": dict(sorted(ports.items())),
            "busiest_shard_load": round(max(busy.values(), default=0.0) / duration_ms, 3),
            "rebalance": None if rebalanced is None else {"slots_moved": rebalanced.slots_moved,
                                                          "accounts_moved": rebalanced.accounts_moved,
                                                          "rows_moved": rebalanced.rows_moved},
        }


def _all_payouts(backend: Any) -> list:
    """Every payout row of one shard (to check that money is conserved)."""
    inner = getattr(backend, "_inner", backend)
    if inner.kind == "memory":
        return list(inner.payouts.values())
    from bank.adapters.sqlite_store import _PAYOUT_COLS, _payout
    return [_payout(r) for r in inner.conn.execute(f"SELECT {_PAYOUT_COLS} FROM payouts")]


PARTITIONING = [
    SimConfig("memory, 1 node", store="memory", shards=1),
    SimConfig("sqlite, 1 shard", shards=1),
    SimConfig("sqlite, 4 shards", shards=4),
    SimConfig("sqlite, 16 shards", shards=16),
    SimConfig("sqlite, 4 shards, add a 5th at 2.5 s", shards=4, add_shard_at_s=2.5),
]

_ACL = SimConfig("acl", store="memory", shards=1, rate_per_s=400.0, duration_s=10.0, payout_share=0.25,
                 legacy_slow_prob=0.01, outage=(3.0, 6.0))
ANTI_CORRUPTION = [
    replace(_ACL, name="no timeout (30 s), no breaker", payment_timeout_ms=30_000.0, breaker=False),
    replace(_ACL, name="timeout 1 s, no breaker", breaker=False),
    replace(_ACL, name="timeout 1 s, breaker"),
    replace(_ACL, name="timeout 1 s, breaker, no status query on resume", query_before_retry=False),
]


def run(cfg: SimConfig) -> dict[str, Any]:
    """Simulate one configuration."""
    return Simulation(cfg).run()


def run_all() -> dict[str, list[dict[str, Any]]]:
    """Both tables of ``make load-test`` (also ``tests/regression/golden/load_simulation.json``)."""
    return {"partitioning": [run(c) for c in PARTITIONING], "anti_corruption": [run(c) for c in ANTI_CORRUPTION]}
