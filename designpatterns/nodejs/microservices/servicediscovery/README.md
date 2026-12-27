# Service Discovery (Node.js)

Module `microservices/servicediscovery/service-discovery.js` · tests: `tests/unit/servicediscovery.test.js`, `tests/integration/bff-discovery-composition.test.js`, `tests/regression/servicediscovery.test.js`.

## What it is
Services find each other's *current* network addresses at run time instead of reading them from configuration. Every running instance registers with a **service registry** and keeps sending heartbeats; an instance that stops (crash, network split, scale-in) simply stops heartbeating and drops out after a time to live (TTL). This lesson shows **client-side discovery**: the caller asks the registry for the healthy instances and balances the load itself (round robin). In *server-side* discovery a load balancer or the platform (for example a Kubernetes `Service`) does the lookup and the caller sees one address.

## How it works
- `register(service, instance_id, address)` adds an instance; registering the same (service, instance id) again replaces the address and counts as a heartbeat. Blank arguments fail with `TypeError`.
- `heartbeat(service, instance_id)` sets the last heartbeat to now. An unknown instance fails with `UnknownInstanceError`. An instance that has **already expired** is removed and the heartbeat fails the same way: it must register again, because a late heartbeat must not revive an instance that clients already gave up on.
- An instance is healthy while `now - lastHeartbeatMs < ttlMs`; at exactly the TTL it is expired. Expired instances are never returned, even before `evictExpired()` removes them.
- `healthyInstances(service)` returns the healthy instances sorted by instance id. No instance at all: `UnknownServiceError`. Instances, but none healthy: `NoHealthyInstanceError`. Telling the two apart helps operators: a typo in a service name is not an outage. That holds only until `evictExpired()` or a late heartbeat has removed the last expired instance; from then on a full outage looks like an unknown service too.
- `DiscoveryClient.nextInstance(service)` keeps one round-robin counter per service and picks `healthy[counter % len(healthy)]`. Taking the modulo against the *current* list keeps the index valid while instances come and go; a failed lookup does not move the counter.
- Time comes from an injected `now()` function returning milliseconds, so tests never sleep.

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
| `new ServiceRegistry({ ttlMs, now })` | `ttlMs` a positive integer; `now()` returns milliseconds (default `Date.now`) |
| `register`, `heartbeat`, `deregister()` → boolean, `evictExpired()` → number | see above |
| `healthyInstances(service)` | `{service, instanceId, address, lastHeartbeatMs}` objects sorted by instance id |
| `new DiscoveryClient(registry)`, `nextInstance(service)` | round robin per service |
| `UnknownServiceError`, `NoHealthyInstanceError`, `UnknownInstanceError` | error classes |

## Usage
```js
import { DiscoveryClient, ServiceRegistry } from './service-discovery.js';

let now = 0;
const registry = new ServiceRegistry({ ttlMs: 10_000, now: () => now });
registry.register('orders', 'o-1', '10.0.0.1:8080');
registry.register('orders', 'o-2', '10.0.0.2:8080');
const client = new DiscoveryClient(registry);
client.nextInstance('orders').address; // '10.0.0.1:8080'
client.nextInstance('orders').address; // '10.0.0.2:8080'
now = 10_000;                          // nobody sent a heartbeat
registry.healthyInstances('orders');   // throws NoHealthyInstanceError
```

## Common mistakes
- Keeping a stored index into the instance list: after an instance leaves it points past the end. Use the counter modulo the current list.
- Letting a late heartbeat revive an expired instance.
- Returning expired instances until a background eviction job happens to run.
- Caching lookups forever in the client, so new instances never get traffic.
- Forgetting to deregister on graceful shutdown (callers then wait a whole TTL for nothing).

## How to run

`service-discovery.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/servicediscovery/service-discovery.js
```
