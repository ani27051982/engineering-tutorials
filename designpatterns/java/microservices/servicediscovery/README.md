# Service Discovery

Package `microservices.servicediscovery` · tests: `tests/unit/microservices/servicediscovery/`, plus the integration and regression suites (`servicediscovery.json`).

## How to run

`ServiceRegistry.java` has a `main` that runs this lesson on a small example and prints one line per step: instances register, a client spreads calls round robin over the healthy ones, an instance that stops sending heartbeats expires after the TTL and is skipped, and a service with no healthy instance throws.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.servicediscovery.ServiceRegistry
# or without make:
mvn -q compile && java -cp target/classes microservices.servicediscovery.ServiceRegistry
```

## What it is
Services find each other's *current* network addresses at run time instead of reading them from configuration. Every running instance registers with a **service registry** and keeps sending heartbeats; an instance that stops (crash, network split, scale-in) simply stops heartbeating and drops out after a time to live (TTL). This lesson shows **client-side discovery**: the caller asks the registry for the healthy instances and balances the load itself (round robin). In *server-side* discovery a load balancer or platform (for example a Kubernetes `Service`) does the lookup and the caller sees one address.

## How it works
- `register(service, instanceId, address)` adds an instance; registering the same `(service, instanceId)` again replaces the address and counts as a heartbeat. Blank arguments throw `IllegalArgumentException`.
- `heartbeat(service, instanceId)` sets the last heartbeat to `now`. An unknown instance throws `UnknownInstanceException`. An instance that has **already expired** is removed and the heartbeat also throws: it must register again (a late heartbeat must not revive an instance that clients already gave up on).
- An instance is healthy while `now - lastHeartbeat < ttl`; at exactly `ttl` it is expired. Expired instances are never returned, even before `evictExpired()` removes them.
- `healthyInstances(service)` returns the healthy instances sorted by instance id. No instance at all: `UnknownServiceException`. Instances but none healthy: `NoHealthyInstanceException`.
- `DiscoveryClient.nextInstance(service)` keeps one round-robin counter per service and picks `healthy[counter % healthy.size()]`. Taking the modulo against the *current* list keeps the index valid while instances come and go; a failed lookup does not move the counter.
- Time comes from an injected `LongSupplier` clock in milliseconds, so tests never sleep.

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
| `ServiceRegistry(ttlMillis, clock)` | `ttlMillis >= 1`; `clock` is a `LongSupplier` of milliseconds |
| `register`, `heartbeat`, `boolean deregister`, `int evictExpired()` | see above; `deregister` is idempotent and returns whether something was removed |
| `List<ServiceInstance> healthyInstances(service)` | sorted by instance id |
| `ServiceInstance(service, instanceId, address, lastHeartbeatMillis)` | immutable record |
| `DiscoveryClient(registry)`, `ServiceInstance nextInstance(service)` | round robin per service |
| `UnknownServiceException`, `NoHealthyInstanceException`, `UnknownInstanceException` | unchecked |

## Usage
```java
AtomicLong now = new AtomicLong();
ServiceRegistry registry = new ServiceRegistry(10_000, now::get);
registry.register("orders", "o-1", "10.0.0.1:8080");
registry.register("orders", "o-2", "10.0.0.2:8080");
DiscoveryClient client = new DiscoveryClient(registry);
client.nextInstance("orders").address(); // 10.0.0.1:8080
client.nextInstance("orders").address(); // 10.0.0.2:8080
now.set(10_000);                         // nobody sent a heartbeat
registry.healthyInstances("orders");     // throws NoHealthyInstanceException
```

## Common mistakes
- Keeping a stored index into the instance list: after an instance leaves it points past the end. Use the counter modulo the current list.
- Letting a late heartbeat revive an expired instance.
- Returning expired instances until a background eviction job happens to run.
- Caching lookups forever in the client, so new instances never get traffic.
- Forgetting to deregister on graceful shutdown (callers then wait a whole TTL for nothing).
