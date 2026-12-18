"""Timing every driven port from the outside, so a slow adapter shows up by name.

The core does not measure anything (it may not even import ``time``). At the
composition root each driven port is wrapped in a proxy that times its
calls and records them in ``port_call_duration_seconds{port, adapter}`` and
``port_calls_total{port, adapter, operation, outcome}``:

* ``repository``: reads that reach the store (``get``, ``entries``,
  ``pending``) and every ``commit``. Buffered writes (``add``, ``save``)
  touch nothing and are not timed, or they would drown the p50.
* ``payments``: every ``pay_out`` (outcome ``ok``, ``payment_declined``,
  ``payment_unavailable``).
* ``notifier``: every ``send``.

A call slower than ``slow_ms`` writes one JSON log line with the request id
of the HTTP request or batch line that caused it (a context variable set by
the driving adapter), so a slow p99 can be followed to one request.

The time source is injected: ``time.perf_counter`` for real runs, the
virtual clock in the simulation, so the same code produces the per-port
p50/p95/p99 tables of ``make load-test``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import contextvars
import logging
import time
from collections.abc import Callable
from typing import Any

from bank.domain.errors import DomainError
from bank.metrics import Registry, log_event

LOGGER = logging.getLogger("bank.ports")

#: The request id of the driving request being served (set by the HTTP and CLI adapters).
REQUEST_ID: contextvars.ContextVar[str | None] = contextvars.ContextVar("request_id", default=None)

REPOSITORY_OPS = frozenset({"get", "entries", "pending"})


class PortObserver:
    """Records one observation per port call."""

    def __init__(self, registry: Registry, now: Callable[[], float] = time.perf_counter, slow_ms: float = 250.0,
                 window: int | None = 10_000) -> None:
        """``now`` returns seconds; calls slower than ``slow_ms`` are logged."""
        self.now = now
        self.slow_s = slow_ms / 1000
        self.latency = registry.histogram("port_call_duration_seconds",
                                          "time spent in a driven port, by port and adapter",
                                          ("port", "adapter"), window=window)
        self.calls = registry.counter("port_calls_total", "driven port calls by operation and outcome",
                                      ("port", "adapter", "operation", "outcome"))

    def call(self, port: str, adapter: str, operation: str, fn: Callable, *args, **kwargs) -> Any:
        """Run ``fn`` and record its duration and outcome."""
        started = self.now()
        outcome = "ok"
        try:
            return fn(*args, **kwargs)
        except DomainError as err:
            outcome = err.code
            raise
        except Exception:
            outcome = "error"
            raise
        finally:
            took = self.now() - started
            self.latency.observe(took, port=port, adapter=adapter)
            self.calls.inc(port=port, adapter=adapter, operation=operation, outcome=outcome)
            if took > self.slow_s:
                log_event(LOGGER, "slow_port_call", REQUEST_ID.get(), port=port, adapter=adapter,
                          operation=operation, outcome=outcome, duration_ms=round(took * 1000, 3))


class _Timed:
    """Proxy that times the listed methods of ``target`` and passes everything else through."""

    def __init__(self, target: Any, port: str, adapter: str, observer: PortObserver, ops: frozenset[str]) -> None:
        self._target, self._port, self._adapter, self._observer, self._ops = target, port, adapter, observer, ops

    def __getattr__(self, name: str) -> Any:
        attr = getattr(self._target, name)
        if name not in self._ops:
            return attr

        def timed(*args, **kwargs):
            return self._observer.call(self._port, self._adapter, name, attr, *args, **kwargs)

        return timed


class TimedUnitOfWork:
    """A unit of work whose repositories and commit are timed under port ``repository``."""

    def __init__(self, inner: Any, adapter: str, observer: PortObserver) -> None:
        self._inner, self._adapter, self._observer = inner, adapter, observer
        self.accounts = _Timed(inner.accounts, "repository", adapter, observer, REPOSITORY_OPS)
        self.payouts = _Timed(inner.payouts, "repository", adapter, observer, REPOSITORY_OPS)
        self.commands = _Timed(inner.commands, "repository", adapter, observer, REPOSITORY_OPS)
        self.outbox = _Timed(inner.outbox, "repository", adapter, observer, REPOSITORY_OPS)

    def __enter__(self) -> TimedUnitOfWork:
        self._inner.__enter__()
        return self

    def __exit__(self, *exc: object) -> None:
        self._inner.__exit__(*exc)

    def commit(self) -> None:
        self._observer.call("repository", self._adapter, "commit", self._inner.commit)


def timed_uow_factory(factory: Callable[[], Any], adapter: str, observer: PortObserver) -> Callable[[], Any]:
    """Wrap a unit-of-work factory so every unit of work it opens is timed."""
    return lambda: TimedUnitOfWork(factory(), adapter, observer)


def timed_port(target: Any, port: str, adapter: str, observer: PortObserver, ops: set[str]) -> Any:
    """Wrap a driven port (payments, notifier) so the listed methods are timed."""
    return _Timed(target, port, adapter, observer, frozenset(ops))
