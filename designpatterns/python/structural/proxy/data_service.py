"""Proxy: stand-ins that control access to a slow data service.

Both proxies implement the same ``DataService`` interface as the real service,
so callers cannot tell them apart:

* ``CachingProxy`` remembers answers for ``ttl_ms`` milliseconds and only calls
  the backend on a miss or after expiry.
* ``AccessControlProxy`` checks the caller's role before forwarding.

Proxies stack: ``AccessControlProxy(CachingProxy(SlowDataService(...)))``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Protocol


class DataService(Protocol):
    """Subject interface shared by the real service and its proxies."""

    def fetch(self, key: str) -> str:
        """Return the value stored under ``key`` (raise ``KeyError`` if absent)."""
        ...


class SlowDataService:
    """Real subject: an expensive lookup. Counts calls so tests can see cache hits.

    The latency is simulated through an injected ``sleeper`` so tests stay fast.
    """

    def __init__(
        self,
        data: dict[str, str],
        latency_ms: int = 200,
        sleeper: Callable[[int], None] | None = None,
    ) -> None:
        """Serve ``data``; each fetch "costs" ``latency_ms`` via ``sleeper``."""
        self._data = dict(data)
        self._latency_ms = latency_ms
        self._sleeper = sleeper or (lambda _ms: None)
        #: Number of times :meth:`fetch` reached the backend.
        self.calls = 0

    def fetch(self, key: str) -> str:
        """Return ``data[key]`` after the simulated latency.

        Raises:
            KeyError: if ``key`` is unknown.
        """
        self.calls += 1
        self._sleeper(self._latency_ms)
        return self._data[key]


class CachingProxy:
    """Caches successful fetches for ``ttl_ms`` milliseconds (injected clock).

    Errors are not cached: a missing key is asked again next time, because it
    may have been created in the meantime.

    Not thread-safe: the check and the update of the cache are separate steps.
    """

    def __init__(self, service: DataService, clock: Callable[[], int], ttl_ms: int) -> None:
        """Wrap ``service``; ``clock()`` returns the current time in milliseconds.

        Raises:
            ValueError: if ``ttl_ms`` is negative.
        """
        if ttl_ms < 0:
            raise ValueError("ttl_ms must not be negative")
        self._service = service
        self._clock = clock
        self._ttl_ms = ttl_ms
        self._cache: dict[str, tuple[str, int]] = {}  # key -> (value, stored_at_ms)
        self.hits = 0
        self.misses = 0

    def fetch(self, key: str) -> str:
        """Return a cached value if still fresh, otherwise fetch and cache it."""
        now = self._clock()
        entry = self._cache.get(key)
        # "<" not "<=": an entry exactly ttl_ms old is already stale.
        if entry is not None and now - entry[1] < self._ttl_ms:
            self.hits += 1
            return entry[0]
        self.misses += 1
        value = self._service.fetch(key)
        self._cache[key] = (value, now)
        return value

    def invalidate(self, key: str) -> None:
        """Drop ``key`` from the cache (no-op if absent)."""
        self._cache.pop(key, None)


class AccessControlProxy:
    """Forwards only when the caller's role is allowed."""

    def __init__(self, service: DataService, role: str, allowed_roles: set[str]) -> None:
        """Wrap ``service`` for a caller with ``role``."""
        self._service = service
        self._role = role
        self._allowed = frozenset(allowed_roles)

    def fetch(self, key: str) -> str:
        """Forward to the wrapped service if the role is allowed.

        Raises:
            PermissionError: if the role is not allowed (the backend is never called).
        """
        if self._role not in self._allowed:
            raise PermissionError(f"role {self._role!r} may not read {key!r}")
        return self._service.fetch(key)


def main() -> None:
    """Demo: a caching proxy with a fake clock, and an access-control proxy stacked on top.

    Run from ``designpatterns/python``::

        python3 -m structural.proxy.data_service
    """
    print("== Proxy (caching and access control) ==")
    # A list-backed clock and a sleeper that only records: no real time passes.
    now = [0]
    slept: list[int] = []
    backend = SlowDataService({"user:1": "Ana", "user:2": "Ben"}, latency_ms=200, sleeper=slept.append)
    cache = CachingProxy(backend, clock=lambda: now[0], ttl_ms=1_000)

    print(f"fetch('user:1') -> {cache.fetch('user:1')} (backend calls {backend.calls})")
    now[0] = 500
    print(f"fetch('user:1') at 500 ms -> {cache.fetch('user:1')} (backend calls {backend.calls}, cache hit)")
    now[0] = 1_000
    # Exactly ttl_ms old counts as stale, so this goes to the backend again.
    print(f"fetch('user:1') at 1000 ms -> {cache.fetch('user:1')} (backend calls {backend.calls}, expired)")
    print(f"hits={cache.hits} misses={cache.misses} simulated latency={sum(slept)} ms")
    try:
        cache.fetch("user:9")
    except KeyError as exc:
        print(f"fetch('user:9') -> error: KeyError {exc}")

    admin = AccessControlProxy(cache, role="admin", allowed_roles={"admin", "support"})
    guest = AccessControlProxy(cache, role="guest", allowed_roles={"admin", "support"})
    print(f"admin proxy fetch('user:2') -> {admin.fetch('user:2')}")
    calls_before = backend.calls
    try:
        guest.fetch("user:2")
    except PermissionError as exc:
        print(f"guest proxy fetch('user:2') -> error: {exc} (backend calls unchanged: {backend.calls == calls_before})")


if __name__ == "__main__":
    main()
