"""Example 5: cache stampede protection with single-flight (request coalescing).

The problem: a hot key expires (or the cache restarts) and, in the few
milliseconds before anyone has refilled it, every concurrent request misses
and runs the same expensive query. 1,000 requests per second on a key whose
query takes 200 ms means about 200 identical queries hitting the database at
once, exactly when it can least afford it. This is also called the
"thundering herd" or "dog-piling".

The fix shown here: per key, let one caller (the leader) do the work while
everyone else who asks for the same key in the meantime waits for and shares
the leader's result. Go's ``golang.org/x/sync/singleflight`` popularised the
name; CDNs call it request collapsing.

Other mitigations, compared in the README: TTL jitter (see
:mod:`caching.ttl`), serving stale data while one caller refreshes, and
probabilistic early refresh (XFetch).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Callable, Hashable
from dataclasses import dataclass, field
from typing import Any

from caching.ttl import TTLCache

_MISSING = object()


@dataclass
class _Call:
    """One in-flight computation that followers can wait on."""

    done: threading.Event = field(default_factory=threading.Event)
    value: Any = None
    error: BaseException | None = None
    waiters: int = 0


class SingleFlight:
    """Run at most one call per key at a time; concurrent callers share its result.

    Unlike a lock per key, followers do not run the function again after the
    leader finishes: they take the leader's value (or its exception).
    """

    def __init__(self) -> None:
        """Create an empty group."""
        self._lock = threading.Lock()
        self._calls: dict[Hashable, _Call] = {}
        self.executions = 0  # how many times a function actually ran

    def do(self, key: Hashable, fn: Callable[[], Any]) -> tuple[Any, bool]:
        """Run ``fn`` for ``key`` unless a call is already running; then share it.

        Returns ``(value, shared)``. ``shared`` is False for the leader that
        ran ``fn`` and True for every follower. If ``fn`` raises, the leader
        and every follower of that call get the same exception.
        """
        with self._lock:
            call = self._calls.get(key)
            if call is not None:
                call.waiters += 1
                leader = False
            else:
                call = _Call()
                self._calls[key] = call
                self.executions += 1
                leader = True

        if not leader:
            call.done.wait()
            if call.error is not None:
                raise call.error
            return call.value, True

        try:
            call.value = fn()
        except BaseException as exc:  # noqa: BLE001 - re-raised below, also to followers
            call.error = exc
            raise
        finally:
            # Order matters: forget the call first, then wake the followers.
            # If the key stayed registered after a failure, every later caller
            # would join a finished call and get its stale error forever; see
            # test_single_flight_releases_waiters_when_loader_raises.
            with self._lock:
                if self._calls.get(key) is call:  # not after forget(): that is somebody else's call
                    del self._calls[key]
            call.done.set()
        return call.value, False

    def forget(self, key: Hashable) -> None:
        """Let the next caller for ``key`` start a new call instead of joining the running one.

        Callers that already wait still get the running call's result.
        """
        with self._lock:
            self._calls.pop(key, None)

    def pending_waiters(self, key: Hashable) -> int:
        """Followers currently blocked on ``key`` (0 when no call is running)."""
        with self._lock:
            call = self._calls.get(key)
            return call.waiters if call else 0

    def in_flight(self, key: Hashable) -> bool:
        """True while a leader is running the function for ``key``."""
        with self._lock:
            return key in self._calls


class CoalescingLoader:
    """A TTL cache whose misses are coalesced through :class:`SingleFlight`.

    However many threads miss on the same key at the same time, the loader
    (usually a database query) runs once.

    After a write, call :meth:`invalidate` rather than ``cache.delete``. A load
    that began before the write may still be on its way back with the old row;
    a plain delete would let it fill the cache with that row, and would let new
    callers join it. So every load holds a token, an invalidation cancels the
    token, and a load without a token returns its value but does not cache it.
    This is the lease of :mod:`caching.consistency`, inside one process.
    """

    def __init__(
        self,
        cache: TTLCache,
        loader: Callable[[Hashable], Any],
        flight: SingleFlight | None = None,
    ) -> None:
        """Combine a cache, the function that loads a missing key, and a flight group."""
        self.cache = cache
        self.loader = loader
        self.flight = flight or SingleFlight()
        self._tokens: dict[Hashable, object] = {}  # one per load that may still fill the cache
        self._tokens_lock = threading.Lock()

    def invalidate(self, key: Hashable) -> None:
        """Drop the cached value and cut off every load that began before now."""
        with self._tokens_lock:
            self._tokens.pop(key, None)
            self.flight.forget(key)
            self.cache.delete(key)

    def get(self, key: Hashable) -> Any:
        """Return the cached value or load it once for all concurrent callers."""
        return self.get_with_source(key)[0]

    def get_with_source(self, key: Hashable) -> tuple[Any, str]:
        """Like :meth:`get`, also saying where the value came from.

        The source is ``"hit"`` (cache), ``"load"`` (this caller ran the
        loader as leader) or ``"shared"`` (this caller waited for another
        caller's load). The HTTP service puts it in logs and metrics.
        """
        source = "load"
        value = self.cache.get(key, _MISSING)
        if value is not _MISSING:
            return value, "hit"

        def load() -> Any:
            # Double-check: between our miss and becoming leader, a previous
            # leader may have filled the cache and left. Without this check a
            # late arrival would run a second, needless query. ``peek``: this
            # lookup was already counted as a miss above.
            nonlocal source
            cached = self.cache.peek(key, _MISSING)
            if cached is not _MISSING:
                source = "hit"
                return cached
            token = object()
            with self._tokens_lock:
                self._tokens[key] = token
            try:
                loaded = self.loader(key)
                with self._tokens_lock:
                    if loaded is not None and self._tokens.get(key) is token:
                        self.cache.put(key, loaded)
            finally:
                with self._tokens_lock:
                    if self._tokens.get(key) is token:
                        del self._tokens[key]
            return loaded

        value, shared = self.flight.do(key, load)
        return value, ("shared" if shared else source)
