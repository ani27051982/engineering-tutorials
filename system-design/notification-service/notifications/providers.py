"""Several providers per channel: health-based routing, circuit breakers, failover and 429s.

Example 5 retries one provider per channel. Real deployments keep two or
more per channel (two SMS gateways, a second email provider, FCM and a
direct APNs connection) because every provider has outages, regional carrier
problems and rate limits. This module decides, for each attempt, *which*
provider gets it:

* :class:`CircuitBreaker` (closed, open, half-open). It watches the last
  ``window`` calls; when at least ``min_calls`` were made and the failure
  share reaches ``failure_ratio`` it *opens*: calls are refused at once for
  ``open_ms`` instead of each one waiting for a connect timeout. Then it
  lets ``half_open_probes`` trial calls through; if they all succeed it
  closes, if one fails it opens again. A slow call that began before the
  last change of state says nothing about the provider now, so its result
  is ignored.
* :class:`ProviderRouter` keeps a health score per provider (an EWMA of
  successes), a per-provider **concurrency limit** (in-flight calls, the
  usual limit of an HTTP/2 connection pool or the provider contract), a
  share of that limit that bulk traffic may use (so a campaign can never
  take the last slot an OTP needs), and a ``Retry-After`` cool-down. It
  picks among the providers that are allowed right now with a smooth
  weighted round-robin on ``weight x health``: the cheaper primary takes most
  traffic while healthy, and the share drains away from a provider that
  starts failing even before its breaker opens.
* **429 Too Many Requests** is not a failure of the provider: it is healthy
  and asks us to slow down. The router marks it *cooling* until
  ``Retry-After`` has passed and routes elsewhere; the breaker is not
  charged, so throttling never opens a breaker.
* :class:`RoutedProvider` puts several providers behind the one ``send``
  interface of :class:`~notifications.channels.FakeProvider`, so
  :class:`~notifications.service.NotificationService` gets failover without
  any change: a definite failure on one provider is retried on the next one
  inside the same attempt. After a read timeout it does not go on to the
  next provider: the retry returns to the same one.

Failover is only safe when the failed attempt *definitely* did not reach the
user (connection refused, a 5xx before acceptance, a 429). A read timeout is
ambiguous: the provider may have sent the message. The pipeline
(:mod:`notifications.pipeline`) and :class:`RoutedProvider` handle that case
by retrying on the same provider with the same dedup key; if that fails too
they wait out a window before failing over. The pipeline also looks for a
delivery receipt in that time (see :mod:`notifications.receipts`);
RoutedProvider does not see receipts, so it only waits.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import threading
from collections import deque
from dataclasses import dataclass, field

from notifications.channels import Channel, FakeProvider, Message, ProviderError
from notifications.clock import Clock

CLOSED, OPEN, HALF_OPEN = "closed", "open", "half_open"
#: Numeric breaker state for a gauge: 0 closed, 1 half-open, 2 open.
STATE_VALUE = {CLOSED: 0, HALF_OPEN: 1, OPEN: 2}


class ProviderRateLimited(ProviderError):
    """HTTP 429 from a provider, with the ``Retry-After`` it asked for (milliseconds).

    :class:`RoutedProvider` also raises it when no provider may be called right now, with the time
    until one may. Either way nothing was sent and nobody failed, so it does not use up an attempt.
    """

    def __init__(self, message: str, retry_after_ms: int) -> None:
        """A transient error that also says how long to stay away."""
        super().__init__(message, permanent=False)
        self.retry_after_ms = retry_after_ms


class CircuitBreaker:
    """Failure-rate breaker over a sliding window of calls, on an injected time."""

    def __init__(self, failure_ratio: float = 0.5, window: int = 20, min_calls: int = 10,
                 open_ms: float = 5_000, half_open_probes: int = 3) -> None:
        """Open when ``failure_ratio`` of the last ``window`` calls (at least ``min_calls``) failed."""
        if not 0 < failure_ratio <= 1 or min_calls < 1 or window < min_calls or half_open_probes < 1:
            raise ValueError("invalid breaker settings")
        self.failure_ratio = failure_ratio
        self.window = window
        self.min_calls = min_calls
        self.open_ms = open_ms
        self.half_open_probes = half_open_probes
        self._calls: deque[bool] = deque(maxlen=window)  # True = failure
        self._state = CLOSED
        self._opened_at = 0.0
        self._since = -math.inf  # when the current state began
        self._probes_in_flight = 0
        self._probe_successes = 0
        self.transitions: list[tuple[float, str]] = []  # (time, new state), for logs and the load test
        self.rejected = 0

    def state(self, now: float) -> str:
        """Current state; an open breaker becomes half-open once ``open_ms`` has passed."""
        if self._state == OPEN and now >= self._opened_at + self.open_ms:
            self._move(HALF_OPEN, now)
            self._probes_in_flight = 0
            self._probe_successes = 0
        return self._state

    def would_allow(self, now: float) -> bool:
        """True if a call may go out now (no side effects)."""
        s = self.state(now)
        return s == CLOSED or (s == HALF_OPEN and self._probes_in_flight < self.half_open_probes)

    def allow(self, now: float) -> bool:
        """Ask to make a call; in half-open this takes one of the probe slots."""
        if not self.would_allow(now):
            self.rejected += 1
            return False
        self._since = min(self._since, now)  # if the clock has stepped back, this call still belongs to this state
        if self._state == HALF_OPEN:
            self._probes_in_flight += 1
        return True

    def _outdated(self, started: float | None) -> bool:
        """True for a call that began before the current state: its result is old news, not a probe."""
        return started is not None and started < self._since

    def record_success(self, now: float, started: float | None = None) -> None:
        """A call that was allowed (at ``started``, if given) succeeded."""
        if self._outdated(started):
            return
        if self._state == HALF_OPEN:
            self._probes_in_flight -= 1
            self._probe_successes += 1
            if self._probe_successes >= self.half_open_probes:
                self._calls.clear()
                self._move(CLOSED, now)
            return
        self._calls.append(False)

    def record_failure(self, now: float, started: float | None = None) -> None:
        """A call that was allowed (at ``started``, if given) failed (5xx, refused, timed out; not a 429)."""
        if self._outdated(started):
            return
        if self._state == HALF_OPEN:
            self._probes_in_flight -= 1
            self._trip(now)
            return
        if self._state == OPEN:
            return  # a call that started before the breaker opened
        self._calls.append(True)
        if len(self._calls) >= self.min_calls and sum(self._calls) / len(self._calls) >= self.failure_ratio:
            self._trip(now)

    def retry_at(self, now: float) -> float | None:
        """When an open breaker will let a probe through, or None if it is not open."""
        return self._opened_at + self.open_ms if self.state(now) == OPEN else None

    def _trip(self, now: float) -> None:
        self._opened_at = now
        self._calls.clear()
        self._move(OPEN, now)

    def _move(self, state: str, now: float) -> None:
        if state != self._state:
            self._state = state
            self._since = now
            self.transitions.append((now, state))


@dataclass
class ProviderState:
    """Routing state of one provider."""

    name: str
    weight: float = 1.0
    max_in_flight: int = 32
    bulk_share: float = 1.0  # share of max_in_flight bulk traffic may use
    breaker: CircuitBreaker | None = None
    health: float = 1.0  # EWMA of success (1) and failure (0)
    in_flight: int = 0
    bulk_in_flight: int = 0
    cooling_until: float = 0.0
    current: float = 0.0  # smooth weighted round-robin state
    calls: int = 0
    failures: int = 0
    throttled: int = 0
    rejected_full: int = 0
    stats: dict = field(default_factory=dict)

    def bulk_limit(self) -> int:
        """In-flight calls bulk traffic may hold (at least one)."""
        return max(1, int(self.max_in_flight * self.bulk_share))


class ProviderRouter:
    """Picks a provider per attempt: breaker, cool-down and concurrency first, then weight x health."""

    def __init__(self, providers: list[ProviderState], health_alpha: float = 0.1, min_health: float = 0.05) -> None:
        """``providers`` in preference order (ties in the round-robin go to the earlier one)."""
        if not providers or len({p.name for p in providers}) != len(providers):
            raise ValueError("providers need unique names")
        self.providers = {p.name: p for p in providers}
        self._order = [p.name for p in providers]
        self.health_alpha = health_alpha
        self.min_health = min_health

    def available(self, name: str, now: float, bulk: bool = False) -> bool:
        """True if ``name`` may take one more call now (no side effects)."""
        p = self.providers[name]
        if p.cooling_until > now or p.in_flight >= p.max_in_flight:
            return False
        if bulk and p.bulk_in_flight >= p.bulk_limit():
            return False
        return p.breaker is None or p.breaker.would_allow(now)

    def acquire(self, now: float, bulk: bool = False, only: str | None = None,
                exclude: frozenset[str] = frozenset()) -> str | None:
        """Reserve a slot on the best provider (or on ``only``); None if none can take a call now."""
        names = [only] if only is not None else [n for n in self._order if n not in exclude]
        ready = [n for n in names if self.available(n, now, bulk)]
        if not ready:
            for n in names:
                p = self.providers[n]
                if p.in_flight >= p.max_in_flight or (bulk and p.bulk_in_flight >= p.bulk_limit()):
                    p.rejected_full += 1
            return None
        # Smooth weighted round-robin (nginx): add each effective weight, pick the largest,
        # subtract the total from the winner. Deterministic and evenly interleaved.
        eff = {n: self.providers[n].weight * max(self.min_health, self.providers[n].health) for n in ready}
        total = sum(eff.values())
        for n in ready:
            self.providers[n].current += eff[n]
        best = max(ready, key=lambda n: (self.providers[n].current, -self._order.index(n)))
        self.providers[best].current -= total
        p = self.providers[best]
        if p.breaker is not None and not p.breaker.allow(now):
            return None  # cannot happen after available(); kept for safety
        p.in_flight += 1
        p.calls += 1
        if bulk:
            p.bulk_in_flight += 1
        return best

    def release(self, name: str, now: float, outcome: str, bulk: bool = False,
                retry_after_ms: float = 0.0, started: float | None = None) -> None:
        """Return the slot and learn from the outcome: ``ok``, ``error``, ``ambiguous`` or ``throttled``.

        ``started`` is when the call began; the breaker uses it to tell a probe from an old, slow call.
        """
        p = self.providers[name]
        p.in_flight -= 1
        if bulk:
            p.bulk_in_flight -= 1
        a = self.health_alpha
        if outcome == "ok":
            p.health += a * (1.0 - p.health)
            if p.breaker is not None:
                p.breaker.record_success(now, started)
        elif outcome in ("error", "ambiguous"):
            p.failures += 1
            p.health -= a * p.health
            if p.breaker is not None:
                p.breaker.record_failure(now, started)
        elif outcome == "throttled":
            # Healthy but asking us to slow down: cool off, never charge the breaker.
            p.throttled += 1
            p.cooling_until = max(p.cooling_until, now + retry_after_ms)
            if p.breaker is not None and p.breaker.state(now) == HALF_OPEN:
                p.breaker.record_success(now, started)  # the probe reached a live provider
        else:
            raise ValueError(f"unknown outcome {outcome!r}")

    def next_change_at(self, now: float) -> float | None:
        """Earliest future time a provider leaves its cool-down or its breaker half-opens."""
        times = []
        for p in self.providers.values():
            if p.cooling_until > now:
                times.append(p.cooling_until)
            if p.breaker is not None:
                t = p.breaker.retry_at(now)
                if t is not None:
                    times.append(t)
        return min(times) if times else None

    def snapshot(self, now: float) -> dict:
        """Per provider: state, health, in-flight and counters (JSON-friendly)."""
        return {n: {
            "breaker": p.breaker.state(now) if p.breaker is not None else "none",
            "health": round(p.health, 3),
            "in_flight": p.in_flight,
            "calls": p.calls,
            "failures": p.failures,
            "throttled": p.throttled,
        } for n, p in self.providers.items()}


class ScriptedProvider(FakeProvider):
    """A :class:`FakeProvider` that can also answer 429 with a ``Retry-After``."""

    def __init__(self, channel: Channel, clock: Clock, name: str = "") -> None:
        """Like FakeProvider, with a name for routing."""
        super().__init__(channel, clock)
        self.name = name or channel.value
        self._throttle_next = 0
        self._retry_after_ms = 1_000

    def throttle_next(self, n: int, retry_after_ms: int = 1_000) -> None:
        """Make the next ``n`` attempts answer 429 with ``retry_after_ms``."""
        with self._lock:
            self._throttle_next += n
            self._retry_after_ms = retry_after_ms

    def send(self, message: Message) -> str:
        """429 first if scripted, otherwise the FakeProvider behaviour."""
        with self._lock:
            if self._throttle_next:
                self._throttle_next -= 1
                self.attempts += 1
                raise ProviderRateLimited(f"{self.name}: 429 Too Many Requests", self._retry_after_ms)
        return super().send(message)


class RoutedProvider:
    """Several providers for one channel behind the single ``send`` interface the service expects.

    Thread-safe. The lock covers the routing decision and the bookkeeping, never the call itself, so
    ``max_in_flight`` calls can run at the same time and one slow call does not hold up the others.
    """

    #: How long an unresolved timeout is remembered. A job that comes back later may use any provider.
    FORGET_MS = 60_000

    def __init__(self, channel: Channel, providers: list[ScriptedProvider], router: ProviderRouter,
                 clock: Clock, reconcile_ms: int = 5_000) -> None:
        """``providers`` by name must match the router's; ``reconcile_ms`` is the wait before failing over a timeout."""
        self.channel = channel
        self.clock = clock
        self.router = router
        self.reconcile_ms = reconcile_ms
        self.by_name = {p.name: p for p in providers}
        if set(self.by_name) != set(router.providers):
            raise ValueError("router and providers disagree")
        self.routed: dict[str, int] = dict.fromkeys(self.by_name, 0)
        self.last_provider: str | None = None  # who accepted the last message (for tests and logs)
        # Message key -> (provider, time of its last timeout, it failed again since), oldest first.
        self._timeouts: dict[tuple[str, Channel], tuple[str, int, bool]] = {}
        self._lock = threading.Lock()

    @property
    def sent(self) -> list[dict]:
        """Every message any of the providers accepted."""
        return [s for p in self.by_name.values() for s in p.sent]

    @property
    def attempts(self) -> int:
        """Calls made to any of the providers."""
        return sum(p.attempts for p in self.by_name.values())

    def breaker_states(self) -> dict[str, str]:
        """State of every breaker, read under the lock (reading can turn open into half-open)."""
        with self._lock:
            now = self.clock.now_ms()
            return {n: p.breaker.state(now) for n, p in self.router.providers.items() if p.breaker is not None}

    def send(self, message: Message) -> str:
        """Try providers in routing order until one accepts; return its message id.

        Fails over on definite errors only (5xx before acceptance, 429). A permanent error (invalid
        number) is raised at once, and so is an ambiguous one (a read timeout, or any exception that
        is not a :class:`ProviderError`): the provider may have sent the message, and the next one
        does not know its key. The caller's retry then goes back to the same provider; if that fails
        too, the message waits ``reconcile_ms`` and goes to another one.
        """
        key = (message.notification_id, message.channel)
        tried: set[str] = set()
        errors: list[str] = []
        failed = False
        while True:
            with self._lock:
                started = self.clock.now_ms()
                same, deadline = self._after_timeout(key, tried, started)
                name = self.router.acquire(started, only=same, exclude=frozenset(tried))
                change = self.router.next_change_at(started)
            if name is None:
                break
            tried.add(name)
            try:
                message_id = self.by_name[name].send(message)
            except ProviderRateLimited as err:
                self._release(name, started, "throttled", err.retry_after_ms)
                if same is not None:  # still unresolved, so no failover yet
                    left = max(0, deadline - self.clock.now_ms())
                    raise ProviderRateLimited(str(err), min(err.retry_after_ms, left)) from err
                errors.append(str(err))
            except ProviderError as err:
                if err.permanent:  # an invalid number is invalid on every gateway
                    self._release(name, started, "ok")
                    self._resolved(key)
                    raise
                self._release(name, started, "ambiguous" if err.ambiguous else "error")
                if err.ambiguous or same is not None:
                    self._unresolved(key, name, err.ambiguous, again=same is not None)
                    raise
                failed = True
                errors.append(f"{name}: {err}")
            except Exception:
                self._release(name, started, "ambiguous")
                self._unresolved(key, name, True, again=same is not None)
                raise
            else:
                self._release(name, started, "ok")
                self._resolved(key)
                with self._lock:
                    self.routed[name] += 1
                    self.last_provider = name
                return message_id
        text = "no provider accepted: " + ("; ".join(errors) or "all unavailable")
        if failed:
            raise ProviderError(text)
        until = min((t for t in (deadline, change) if t is not None), default=started)
        raise ProviderRateLimited(text, max(0, math.ceil(until - started)))

    def _release(self, name: str, started: int, outcome: str, retry_after_ms: float = 0.0) -> None:
        with self._lock:
            self.router.release(name, self.clock.now_ms(), outcome, retry_after_ms=retry_after_ms, started=started)

    def _after_timeout(self, key: tuple[str, Channel], tried: set[str], now: int) -> tuple[str | None, int | None]:
        """``(the only provider this message may use, end of its window)``, or ``(None, None)`` for any provider."""
        while self._timeouts:
            oldest, (_, at, _) = next(iter(self._timeouts.items()))
            if now - at < self.FORGET_MS:
                break
            del self._timeouts[oldest]
        if key not in self._timeouts or len(self.by_name) == 1:
            return None, None  # nothing unresolved, or no other provider to keep the message from
        name, at, again = self._timeouts[key]
        deadline = at + self.reconcile_ms
        if now < deadline:
            if again:
                raise ProviderRateLimited(f"{name} timed out: waiting before another provider is tried", deadline - now)
            return name, deadline
        if again or not self.router.available(name, now):
            del self._timeouts[key]  # the window is over: fail over to the others
            tried.add(name)
            return None, None
        return name, deadline

    def _unresolved(self, key: tuple[str, Channel], name: str, timed_out: bool, again: bool) -> None:
        with self._lock:
            old = self._timeouts.pop(key, None)
            at = self.clock.now_ms() if timed_out or old is None else old[1]
            self._timeouts[key] = (name, at, again)

    def _resolved(self, key: tuple[str, Channel]) -> None:
        with self._lock:
            self._timeouts.pop(key, None)
