"""Service Discovery: find the network address of a healthy service instance.

In a microservice system instances come and go (deploys, autoscaling,
crashes), so callers cannot hard-code addresses. Instead:

* every instance **registers** with a :class:`ServiceRegistry` (service name,
  instance id, address) and then sends a **heartbeat** every few seconds;
* an instance whose last heartbeat is ``ttl_ms`` old or older is **expired**:
  it is no longer returned, and :meth:`ServiceRegistry.evict_expired` removes
  it. A crashed instance never deregisters, so the TTL is what removes it;
* a client-side :class:`DiscoveryClient` asks the registry for the healthy
  instances and spreads calls over them with **round robin**.

Behaviour matches ``fixtures/regression/servicediscovery.json``. Time comes
from an injected millisecond clock, so tests never sleep.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Callable
from dataclasses import dataclass


class UnknownServiceError(LookupError):
    """No instance of the service is registered at all."""


class NoHealthyInstanceError(LookupError):
    """The service has instances, but every one of them has expired."""


class UnknownInstanceError(LookupError):
    """A heartbeat named an instance that is not (or no longer) registered."""


@dataclass(frozen=True)
class ServiceInstance:
    """One running copy of a service, as the registry knows it."""

    service: str
    instance_id: str
    address: str
    last_heartbeat_ms: int


class ServiceRegistry:
    """Holds registrations and decides which instances are healthy.

    Thread-safe: real instances register and heartbeat concurrently.
    """

    def __init__(self, ttl_ms: int, clock: Callable[[], int]) -> None:
        """Create an empty registry.

        Args:
            ttl_ms: how long an instance stays healthy after its last heartbeat (>= 1).
            clock: returns the current time in milliseconds.

        Raises:
            ValueError: if ``ttl_ms < 1``.
        """
        if ttl_ms < 1:
            raise ValueError("ttl_ms must be >= 1")
        self._ttl = ttl_ms
        self._clock = clock
        self._instances: dict[tuple[str, str], ServiceInstance] = {}
        self._lock = threading.Lock()

    def _expired(self, instance: ServiceInstance, now: int) -> bool:
        # ">=": at exactly ttl_ms the instance is already gone. Pick one side
        # of the boundary and test it, or languages drift apart.
        return now - instance.last_heartbeat_ms >= self._ttl

    def register(self, service: str, instance_id: str, address: str) -> None:
        """Register an instance, or re-register it with a new address.

        Re-registering counts as a heartbeat, which is how an expired instance
        comes back.

        Raises:
            ValueError: if any argument is blank.
        """
        if not service.strip() or not instance_id.strip() or not address.strip():
            raise ValueError("service, instance_id and address must not be blank")
        with self._lock:
            self._instances[(service, instance_id)] = ServiceInstance(service, instance_id, address, self._clock())

    def heartbeat(self, service: str, instance_id: str) -> None:
        """Refresh an instance's lease.

        Raises:
            UnknownInstanceError: if the instance is not registered, or has
                already expired (it is removed and must register again; quietly
                reviving it would hide that callers were told it was gone).
        """
        with self._lock:
            key = (service, instance_id)
            instance = self._instances.get(key)
            now = self._clock()
            if instance is None:
                raise UnknownInstanceError(f"{service}/{instance_id} is not registered")
            if self._expired(instance, now):
                del self._instances[key]
                raise UnknownInstanceError(f"{service}/{instance_id} expired; register again")
            self._instances[key] = ServiceInstance(service, instance_id, instance.address, now)

    def deregister(self, service: str, instance_id: str) -> bool:
        """Remove an instance (graceful shutdown). Idempotent.

        Returns:
            ``True`` if it was registered, ``False`` otherwise.
        """
        with self._lock:
            return self._instances.pop((service, instance_id), None) is not None

    def evict_expired(self) -> int:
        """Remove every expired instance and return how many were removed."""
        with self._lock:
            now = self._clock()
            dead = [key for key, inst in self._instances.items() if self._expired(inst, now)]
            for key in dead:
                del self._instances[key]
            return len(dead)

    def healthy_instances(self, service: str) -> list[ServiceInstance]:
        """Return the healthy instances of ``service`` sorted by instance id.

        Sorting makes round robin deterministic and identical in every
        language, whatever order a hash map happens to iterate in.

        Raises:
            UnknownServiceError: if no instance of ``service`` is registered.
            NoHealthyInstanceError: if all of its instances have expired.
        """
        with self._lock:
            now = self._clock()
            known = [inst for (svc, _), inst in self._instances.items() if svc == service]
            if not known:
                raise UnknownServiceError(f"no instance of {service!r} is registered")
            healthy = sorted((i for i in known if not self._expired(i, now)), key=lambda i: i.instance_id)
            if not healthy:
                raise NoHealthyInstanceError(f"every instance of {service!r} has expired")
            return healthy


class DiscoveryClient:
    """Client-side load balancing: round robin over the healthy instances.

    One counter per service, so traffic to ``orders`` does not shift which
    ``users`` instance is picked next.
    """

    def __init__(self, registry: ServiceRegistry) -> None:
        """Create a client that reads from ``registry``."""
        self._registry = registry
        self._counters: dict[str, int] = {}
        self._lock = threading.Lock()

    def next_instance(self, service: str) -> ServiceInstance:
        """Pick the next healthy instance of ``service``.

        The index is ``counter % len(healthy)`` against the *current* healthy
        list, so it stays valid when instances expire or join. The counter only
        moves when an instance was returned.

        Raises:
            UnknownServiceError, NoHealthyInstanceError: from the registry.
        """
        healthy = self._registry.healthy_instances(service)
        with self._lock:
            n = self._counters.get(service, 0)
            self._counters[service] = n + 1
        return healthy[n % len(healthy)]


def main() -> None:
    """Demo: register instances, round-robin over the healthy ones, and watch leases expire.

    Time is a fake millisecond clock, so the expiry is deterministic.

    Run from ``designpatterns/python``::

        python3 -m microservices.servicediscovery.service_discovery
    """
    print("== Service Discovery ==")
    now = [0]
    registry = ServiceRegistry(ttl_ms=1_000, clock=lambda: now[0])
    client = DiscoveryClient(registry)
    registry.register("orders", "orders-1", "10.0.0.1:8080")
    registry.register("orders", "orders-2", "10.0.0.2:8080")
    picks = [client.next_instance("orders").address for _ in range(3)]
    print(f"register orders-1, orders-2; next_instance x3 -> {picks}")
    now[0] = 600
    registry.heartbeat("orders", "orders-1")
    now[0] = 1_200
    # orders-2 sent no heartbeat for 1200 ms (>= ttl), so it is no longer handed out.
    healthy = [i.instance_id for i in registry.healthy_instances("orders")]
    print(f"at 1200 ms (only orders-1 sent a heartbeat) -> healthy {healthy}")
    print(f"next_instance -> {client.next_instance('orders').instance_id}")
    print(f"evict_expired() -> removed {registry.evict_expired()}")
    print(f"deregister orders-1 -> {registry.deregister('orders', 'orders-1')}, again -> "
          f"{registry.deregister('orders', 'orders-1')} (idempotent)")
    try:
        client.next_instance("orders")
    except UnknownServiceError as exc:
        print(f"next_instance('orders') -> error: {exc}")
    registry.register("billing", "billing-1", "10.0.1.1:9090")
    now[0] = 5_000
    try:
        client.next_instance("billing")
    except NoHealthyInstanceError as exc:
        print(f"next_instance('billing') after its lease ran out -> error: {exc}")
    try:
        registry.heartbeat("billing", "billing-9")
    except UnknownInstanceError as exc:
        print(f"heartbeat('billing', 'billing-9') -> error: {exc}")


if __name__ == "__main__":
    main()
