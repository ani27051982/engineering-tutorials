# Service Discovery

Package `microservices.servicediscovery` (`service_discovery.py`) · tests: `tests/unit/test_servicediscovery.py`, `tests/integration/test_bff_discovery_composition.py`, `tests/regression/test_fixture_servicediscovery.py`.

## What it is
Services find each other's *current* network addresses at run time instead of reading them from configuration. Every running instance registers with a **service registry** and keeps sending heartbeats; an instance that stops (crash, network split, scale-in) simply stops heartbeating and drops out after a time to live (TTL). This lesson shows **client-side discovery**: the caller asks the registry for the healthy instances and balances the load itself (round robin). In *server-side* discovery a load balancer or the platform (for example a Kubernetes `Service`) does the lookup and the caller sees one address.

## How it works
- `register(service, instance_id, address)` adds an instance; registering the same (service, instance id) again replaces the address and counts as a heartbeat. Blank arguments fail with `ValueError`.
- `heartbeat(service, instance_id)` sets the last heartbeat to now. An unknown instance fails with `UnknownInstanceError`. An instance that has **already expired** is removed and the heartbeat fails the same way: it must register again, because a late heartbeat must not revive an instance that clients already gave up on.
- An instance is healthy while `now - last_heartbeat_ms < ttl_ms`; at exactly the TTL it is expired. Expired instances are never returned, even before `evict_expired()` removes them.
- `healthy_instances(service)` returns the healthy instances sorted by instance id. No instance at all: `UnknownServiceError`. Instances, but none healthy: `NoHealthyInstanceError`. Telling the two apart helps operators: a typo in a service name is not an outage. That holds only until `evict_expired()` or a late heartbeat has removed the last expired instance; from then on a full outage looks like an unknown service too.
- `DiscoveryClient.next_instance(service)` keeps one round-robin counter per service and picks `healthy[counter % len(healthy)]`. Taking the modulo against the *current* list keeps the index valid while instances come and go; a failed lookup does not move the counter.
- Time comes from an injected `clock` callable returning milliseconds, so tests never sleep.

## When to use it
- Instances come and go (autoscaling, rolling deploys, crashes) and addresses are not stable.
- A service runs several instances and callers should spread load across them.
- Your platform does not already give you server-side discovery (then prefer that).

## Trade-offs
| Pro | Con |
|---|---|
| No hard-coded addresses; new instances get traffic as soon as they register | The registry is critical infrastructure and must itself be highly available |
| Dead instances disappear by themselves after the TTL | Up to one TTL of staleness: a client can still pick an instance that just died (combine with retry and a circuit breaker) |
| Client-side balancing needs no extra network hop | Every client (in every language) needs discovery and balancing logic |

## API
| Member | Meaning |
|---|---|
| `ServiceRegistry(ttl_ms, clock)` | `ttl_ms >= 1`; `clock()` returns milliseconds; thread-safe |
| `register`, `heartbeat`, `deregister -> bool`, `evict_expired -> int` | see above |
| `healthy_instances(service) -> list[ServiceInstance]` | sorted by instance id |
| `ServiceInstance(service, instance_id, address, last_heartbeat_ms)` | frozen dataclass |
| `DiscoveryClient(registry)`, `next_instance(service)` | round robin per service |
| `UnknownServiceError`, `NoHealthyInstanceError`, `UnknownInstanceError` | subclasses of `LookupError` |

## Usage
```python
from microservices.servicediscovery import DiscoveryClient, NoHealthyInstanceError, ServiceRegistry

now = [0]
registry = ServiceRegistry(ttl_ms=10_000, clock=lambda: now[0])
registry.register("orders", "o-1", "10.0.0.1:8080")
registry.register("orders", "o-2", "10.0.0.2:8080")
client = DiscoveryClient(registry)
assert client.next_instance("orders").address == "10.0.0.1:8080"
assert client.next_instance("orders").address == "10.0.0.2:8080"
now[0] = 10_000  # nobody sent a heartbeat
try:
    registry.healthy_instances("orders")
except NoHealthyInstanceError:
    pass
```

## Common mistakes
- Keeping a stored index into the instance list: after an instance leaves it points past the end. Use the counter modulo the current list.
- Letting a late heartbeat revive an expired instance.
- Returning expired instances until a background eviction job happens to run.
- Caching lookups forever in the client, so new instances never get traffic.
- Forgetting to deregister on graceful shutdown (callers then wait a whole TTL for nothing).

## How to run

The `main()` at the end of [service_discovery.py](service_discovery.py) is a
runnable demo (register instances, round-robin over the healthy ones, and watch
leases expire); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.servicediscovery.service_discovery
```
