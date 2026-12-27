"""The composition root: the one place that knows every adapter, and picks them by config.

``build(Config(...))`` wires the core to its adapters:

==============  ==========================================  ==================================
port            adapters                                     config
==============  ==========================================  ==================================
repository      in-memory, sqlite3; 1 shard or N shards     ``store``, ``shards``, ``sqlite_dir``
payments        anti-corruption layer + legacy switch, fake  ``payments``, ``payment_timeout_ms``
notifier        in-memory inbox, JSON lines                  ``notifier``, ``jsonl_path``
clock, ids      system clock or fake clock, counters         passed in by the caller
==============  ==========================================  ==================================

Every driven port is wrapped by :mod:`bank.adapters.instrument` so its
latency is measured per port and adapter. :meth:`Config.from_env` reads
``BANK_STORE``, ``BANK_SHARDS``... so the same ``make run`` can serve from
memory or from sqlite without touching a line of the core:

    BANK_STORE=sqlite BANK_SHARDS=4 BANK_SQLITE_DIR=/tmp/bank make run

``BANK_SHARDS`` is the number of shards a **new** folder gets. A folder with
data knows its own shard count and slot table, also after a shard was added.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import os
import tempfile
import threading
from collections.abc import Callable, Mapping
from dataclasses import dataclass, field, fields
from typing import Any

from bank.adapters.instrument import PortObserver, timed_port, timed_uow_factory
from bank.adapters.legacy_switch import LegacySwitch
from bank.adapters.memory import MemoryBackend
from bank.adapters.notifiers import JsonlNotifier, RecordingNotifier
from bank.adapters.payments import CircuitBreaker, FakePaymentGateway, LegacyPaymentGateway
from bank.adapters.sqlite_store import SqliteBackend
from bank.adapters.store import Store, open_backends
from bank.clock import SystemClock, run_ids
from bank.domain.model import Outcome
from bank.domain.service import BankService
from bank.metrics import Registry

_BREAKER_STATE = {"closed": 0, "half_open": 1, "open": 2}


@dataclass(frozen=True)
class Config:
    """Which adapter sits behind each port. Every field can come from a ``BANK_<FIELD>`` variable."""

    store: str = "memory"
    shards: int = 1
    slots: int = 64
    sqlite_dir: str | None = None
    atomic_cross_shard: bool = True
    notifier: str = "memory"
    jsonl_path: str | None = None
    payments: str = "legacy"
    payment_timeout_ms: float = 1_000.0
    breaker: bool = True
    breaker_open_ms: float = 5_000.0
    legacy_base_ms: float = 40.0
    legacy_tail_ms: float = 20.0
    legacy_slow_prob: float = 0.0
    legacy_slow_ms: float = 3_000.0
    query_before_retry: bool = True
    seed: int = 7

    @classmethod
    def from_env(cls, env: Mapping[str, str] | None = None, defaults: Mapping[str, Any] | None = None,
                 **overrides: Any) -> Config:
        """Read ``BANK_STORE``, ``BANK_SHARDS``, ... (unknown values raise ValueError).

        ``defaults`` replace the class defaults and lose against a variable; ``overrides`` win against it.
        """
        env = os.environ if env is None else env
        values: dict[str, Any] = dict(defaults or {})
        for f in fields(cls):
            raw = env.get(f"BANK_{f.name.upper()}")
            if raw is None:
                continue
            if f.type in ("bool", bool):
                values[f.name] = raw.lower() in ("1", "true", "yes", "on")
            elif f.type in ("int", int):
                values[f.name] = int(raw)
            elif f.type in ("float", float):
                values[f.name] = float(raw)
            else:
                values[f.name] = raw
        values.update(overrides)
        config = cls(**values)
        config.check()
        return config

    def check(self) -> None:
        """Refuse a configuration that names an unknown adapter."""
        if self.store not in ("memory", "sqlite"):
            raise ValueError(f"store must be memory or sqlite, not {self.store!r}")
        if self.notifier not in ("memory", "jsonl"):
            raise ValueError(f"notifier must be memory or jsonl, not {self.notifier!r}")
        if self.payments not in ("legacy", "fake"):
            raise ValueError(f"payments must be legacy or fake, not {self.payments!r}")
        if self.shards < 1:
            raise ValueError("shards must be at least 1")

    def describe(self) -> str:
        """One line for logs and the demo."""
        store = f"{self.store} x{self.shards}" if self.shards > 1 else self.store
        pay = (f"legacy switch via ACL (timeout {self.payment_timeout_ms:.0f} ms, breaker "
               f"{'on' if self.breaker else 'off'})" if self.payments == "legacy" else "fake")
        return f"repository {store}, payments {pay}, notifier {self.notifier}"


@dataclass
class App:
    """Everything ``build`` made, so drivers, tests and the load test can reach the adapters."""

    config: Config
    service: BankService
    store: Store
    notifier: Any
    payments: Any
    switch: LegacySwitch | None
    breaker: CircuitBreaker | None
    registry: Registry
    observer: PortObserver
    clock: Any
    adapters: dict[str, str] = field(default_factory=dict)
    new_backend: Callable[[int], Any] | None = None
    _adding: Any = field(default_factory=threading.Lock)

    def record(self, command: str, outcome: Outcome | None, error: str | None = None, lost: int = 0) -> None:
        """Count a command's result (used by every driving adapter).

        ``lost``: attempts thrown away by a command that gave up (``TooMuchContention.attempts``).
        """
        result = error or ("replayed" if outcome.replayed else outcome.kind)
        self.registry.get("bank_commands_total").inc(command=command, result=result)
        if outcome is not None:
            lost = outcome.attempts - 1
            if outcome.replayed:
                self.registry.get("bank_idempotent_replays_total").inc()
        if lost > 0:
            self.registry.get("bank_optimistic_retries_total").inc(lost)

    def add_shard(self):
        """Rebalance: add one empty shard of the same kind and move it its share of slots."""
        with self._adding:
            backend = self.new_backend(len(self.store.backends))
            try:
                return self.store.add_shard(backend)
            except BaseException:
                if backend not in self.store.backends:
                    backend.close()
                raise

    def close(self) -> None:
        """Close databases and files."""
        self.store.close()
        if isinstance(self.notifier, JsonlNotifier):
            self.notifier.close()


def build(config: Config, clock: Any = None, ids: Any = None, registry: Registry | None = None,
          now: Callable[[], float] | None = None, sleep_ms: Callable[[float], None] | None = None,
          wrap_backend: Callable[[Any], Any] | None = None, window: int | None = 10_000,
          store_factory: Callable[..., Store] = Store) -> App:
    """Wire a :class:`BankService` to the adapters ``config`` names.

    ``clock`` defaults to the system clock and ``ids`` to ids with a per-run
    prefix, so a restart on the same files never reuses one; ``now`` (seconds) is the time
    source for port latencies; ``sleep_ms`` is how the fake legacy switch
    spends time; ``wrap_backend`` lets the simulation put a latency model
    around each storage shard and ``store_factory`` a queueing model around commits.
    """
    config.check()
    clock = clock or SystemClock()
    ids = ids or run_ids()
    registry = registry or Registry()
    sleep_ms = sleep_ms or getattr(clock, "sleep_ms")
    wrap = wrap_backend or (lambda b: b)
    observer = PortObserver(registry, now=now, window=window) if now else PortObserver(registry, window=window)

    sqlite_dir = config.sqlite_dir

    def new_backend(i: int):
        if config.store == "memory":
            return wrap(MemoryBackend(f"memory-{i}"))
        path = ":memory:" if sqlite_dir is None else os.path.join(sqlite_dir, f"shard-{i}.db")
        return wrap(SqliteBackend(path, f"sqlite-{i}"))

    if sqlite_dir is not None:
        os.makedirs(sqlite_dir, exist_ok=True)
    store = store_factory(open_backends(new_backend, config.shards), slots=config.slots,
                          atomic=config.atomic_cross_shard)

    switch = breaker = None
    if config.payments == "legacy":
        switch = LegacySwitch(sleep_ms, config.legacy_base_ms, config.legacy_tail_ms, config.legacy_slow_prob,
                              config.legacy_slow_ms, seed=config.seed)
        breaker = CircuitBreaker(clock, open_ms=config.breaker_open_ms) if config.breaker else None
        payments = LegacyPaymentGateway(switch, config.payment_timeout_ms, breaker, config.query_before_retry, clock)
    else:
        payments = FakePaymentGateway()

    if config.notifier == "memory":
        notifier = RecordingNotifier()
    else:
        notifier = JsonlNotifier(config.jsonl_path or os.path.join(tempfile.gettempdir(), "bank-notifications.jsonl"))

    adapters = {"repository": store.name, "payments": payments.kind, "notifier": notifier.kind}
    service = BankService(
        timed_uow_factory(store, adapters["repository"], observer),
        timed_port(payments, "payments", adapters["payments"], observer, {"pay_out"}),
        timed_port(notifier, "notifier", adapters["notifier"], observer, {"send"}),
        # A resumed payout makes two calls (STAT, PAY), each up to the timeout; the third timeout is the margin.
        clock, ids, retry_pending_after_ms=max(2_000.0, 3 * config.payment_timeout_ms))
    app = App(config, service, store, notifier, payments, switch, breaker, registry, observer, clock, adapters,
              new_backend)
    _register_metrics(app)
    return app


def _oldest_event_age_s(app: App) -> float:
    oldest = app.store.read_all(lambda b: b.pending_events(1))
    return max(0.0, (app.clock.now_ms() - min(e.created_ms for e in oldest)) / 1000) if oldest else 0.0


def _register_metrics(app: App) -> None:
    r, store = app.registry, app.store
    r.counter("bank_commands_total", "commands handled by result (completed, rejected, pending, replayed, error code)",
              ("command", "result"))
    r.counter("bank_idempotent_replays_total", "answers served from a stored command record")
    r.counter("bank_optimistic_retries_total", "command attempts thrown away after a version conflict")
    r.gauge("bank_outbox_pending", "committed events not yet notified",
            fn=lambda: len(store.read_all(lambda b: b.pending_events(1_000_000))))
    r.gauge("bank_outbox_oldest_age_seconds", "age of the oldest event not yet notified (0 when there is none)",
            fn=lambda: _oldest_event_age_s(app))
    r.gauge("bank_payouts_pending", "payouts debited but without a definitive answer from the payment port",
            fn=lambda: len(store.read_all(lambda b: b.pending_payouts(1_000_000))))
    r.gauge("bank_shard_accounts", "accounts held by each shard", ("shard",),
            fn=lambda: {(str(i),): n for i, n in enumerate(store.accounts_per_shard())})
    if app.breaker is not None:
        b = app.breaker
        r.gauge("payments_breaker_state", "circuit breaker around the payment port: 0 closed, 1 half open, 2 open",
                fn=lambda: _BREAKER_STATE[b.state])
        r.counter("payments_breaker_rejected_total", "payment calls refused at once by the open breaker",
                  fn=lambda: b.rejected)
