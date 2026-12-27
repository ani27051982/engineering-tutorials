# Service Discovery (Go)

Package `servicediscovery` · tests: `servicediscovery_test.go` (unit), `tests/integration/bff_discovery_composition_test.go`, `tests/regression/communication_test.go`.

## What it is
Services find each other's *current* network addresses at run time instead of reading them from configuration. Every running instance registers with a **service registry** and keeps sending heartbeats; an instance that stops (crash, network split, scale-in) simply stops heartbeating and drops out after a time to live (TTL). This lesson shows **client-side discovery**: the caller asks the registry for the healthy instances and balances the load itself (round robin). In *server-side* discovery a load balancer or the platform (for example a Kubernetes `Service`) does the lookup and the caller sees one address.

## How it works
- `Register(service, instance_id, address)` adds an instance; registering the same (service, instance id) again replaces the address and counts as a heartbeat. Blank arguments fail with `ErrInvalidArgument`.
- `Heartbeat(service, instance_id)` sets the last heartbeat to now. An unknown instance fails with `ErrUnknownInstance`. An instance that has **already expired** is removed and the heartbeat fails the same way: it must register again, because a late heartbeat must not revive an instance that clients already gave up on.
- An instance is healthy while `now - LastHeartbeat < ttl`; at exactly the TTL it is expired. Expired instances are never returned, even before `EvictExpired()` removes them.
- `HealthyInstances(service)` returns the healthy instances sorted by instance id. No instance at all: `ErrUnknownService`. Instances, but none healthy: `ErrNoHealthyInstance`. Telling the two apart helps operators: a typo in a service name is not an outage. That holds only until `EvictExpired()` or a late heartbeat has removed the last expired instance; from then on a full outage looks like an unknown service too.
- `Client.NextInstance(service)` keeps one round-robin counter per service and picks `healthy[counter % len(healthy)]`. Taking the modulo against the *current* list keeps the index valid while instances come and go; a failed lookup does not move the counter.
- Time comes from an injected `now func() time.Time`, so tests never sleep.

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
| `NewRegistry(ttl time.Duration, now func() time.Time) (*Registry, error)` | `ttl >= 1ms`; safe for concurrent use |
| `Register`, `Heartbeat` (return `error`), `Deregister` (`bool`), `EvictExpired` (`int`) | see above |
| `HealthyInstances(service) ([]Instance, error)` | sorted by instance id |
| `Instance{Service, InstanceID, Address, LastHeartbeat}` | value type |
| `NewClient(registry) *Client`, `NextInstance(service) (Instance, error)` | round robin per service |
| `ErrUnknownService`, `ErrNoHealthyInstance`, `ErrUnknownInstance`, `ErrInvalidArgument` | sentinels; test with `errors.Is` |

## Usage
```go
clock := time.UnixMilli(0)
now := func() time.Time { return clock }
registry, _ := servicediscovery.NewRegistry(10*time.Second, now)
registry.Register("orders", "o-1", "10.0.0.1:8080")
registry.Register("orders", "o-2", "10.0.0.2:8080")
client := servicediscovery.NewClient(registry)
a, _ := client.NextInstance("orders") // 10.0.0.1:8080
b, _ := client.NextInstance("orders") // 10.0.0.2:8080
clock = clock.Add(10 * time.Second)   // nobody sent a heartbeat
_, err := registry.HealthyInstances("orders")
errors.Is(err, servicediscovery.ErrNoHealthyInstance) // true
```

## Common mistakes
- Keeping a stored index into the instance list: after an instance leaves it points past the end. Use the counter modulo the current list.
- Letting a late heartbeat revive an expired instance.
- Returning expired instances until a background eviction job happens to run.
- Caching lookups forever in the client, so new instances never get traffic.
- Forgetting to deregister on graceful shutdown (callers then wait a whole TTL for nothing).

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/servicediscovery/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
