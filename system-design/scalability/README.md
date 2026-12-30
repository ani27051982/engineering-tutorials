# Scalability

Author: Animesh Kumar Dubey

Fourteen lessons on growing a service and keeping it up under load. They cover the
choices made before the traffic arrives (scale up or out, keep servers stateless or
pin users to them, size the connection pools, split the data), the ones made while
it grows (auto-scaling, rebalancing partitions) and the ones that matter when it is
too much (measuring the tail, shedding load, degrading gracefully). Two more
limit what one failure can reach: cells split the whole product, and a separate control
plane may fail while the customers are served. One decides which customers share
a server and which get their own, and one brings back a system that stays down
after the cause is gone. The last one plans servers for a language model: few of them,
slow to start, and each request costs something else. Each lesson measures the effect in a load test, so the
answer to "how many servers?" comes with the arithmetic behind it.

Back to [the system-design index](../README.md).

## Lessons

| Lesson | Language | Summary |
|---|---|---|
| [Vertical vs horizontal scaling](vertical-vs-horizontal/README.md) | Python 3.12 | Where a bigger machine stops helping (USL and Amdahl), what more machines cost, and when each is cheaper |
| [Stateless services](stateless-services/README.md) | Node.js 22 | Moving sessions, carts, uploads, cron jobs and caches out of the server so any instance can serve any request |
| [Sticky sessions](sticky-sessions/README.md) | Go | Pinning a user to a server by IP, cookie or hash, and what that costs in balance, failover and draining |
| [Auto-scaling](auto-scaling/README.md) | Python 3.12 | Scaling policies, the right metric, stabilisation windows, predictive scaling and safe scale-in, against a live service |
| [Partitioning and rebalancing](partitioning-rebalancing/README.md) | Rust | Eight placement schemes, range splits, a fenced online move, hot keys and throttled rebalancing |
| [Connection pooling](connection-pooling/README.md) | Java 21 | Sizing a pool, timeouts, leaks and lifetimes, and many instances against one database's connection limit |
| [Latency percentiles and capacity planning](latency-percentiles-capacity-planning/README.md) | Python 3.12 | Measuring the tail correctly, merging histograms, tail at scale, queueing models and SLO burn-rate alerts |
| [Load shedding](load-shedding/README.md) | Go | Refusing work early and fairly when overloaded, so the requests that are accepted still succeed |
| [Graceful degradation](graceful-degradation/README.md) | Java 21 | Serving a useful page when dependencies fail: fallbacks, deadline budgets, breakers and brownout levels |
| [Cell-based architecture](cell-based-architecture/README.md) | Go | A complete copy of the product per group of customers: a thin router with a map that may be old, live moves with a fence and a journal, a tested cell size, and releases cell by cell |
| [Control plane and data plane](control-plane-data-plane/README.md) | Java 21 | Serving customers while the admin system is down: one signed settings file of fixed size, written in full every few seconds, agents that check it and save it before they use it, cold starts without a control plane, and what constant work costs |
| [Tenant placement](tenant-placement/README.md) | Node.js 22 | Which customer lives on which server: shared, own or mixed, sized by a high percentile, packed by four resources, protected by a fair queue and a cap, and moved or split while they write when they outgrow their place |
| [Metastable failures](metastable-failures/README.md) | Python 3.12 | Outages that go on after their cause is gone: three loops (retries, a cold cache, work for people who have left), the load below which a system always comes back, which fix breaks which loop, and the recovery in the right order, by hand and by a guard |
| [Model-serving capacity](model-serving-capacity/README.md) | Python 3.12 | Serving a language model on few servers that start slowly: limits counted in tokens, a batch that anybody may join at every step, a server chosen by queue, free memory and cached beginning, how many servers to keep in reserve, answers that go on when their server dies, and a capacity plan on paper checked by simulation |

Every lesson has the same three images in `docs/` (`architecture.png`,
`algorithms.png` and `scaling.png`) and serves its metrics at `GET /metrics`. Metastable
failures and Model-serving capacity also have `deployment.png` (how it would run in the cloud) and `lld.png` (the
classes and the calls inside).

## Suggested order

1. **Vertical vs horizontal scaling**: the first decision, made with a measured curve.
2. **Stateless services**: what has to change before a service can scale out.
3. **Sticky sessions**: the alternative when some state stays on the server.
4. **Connection pooling**: the shared resource that breaks first when instances multiply.
5. **Partitioning and rebalancing**: scaling the data, not only the servers.
6. **Auto-scaling**: adding and removing instances as the load changes.
7. **Latency percentiles and capacity planning**: measuring the tail and sizing for it.
8. **Load shedding**: staying up when the load is more than the capacity.
9. **Graceful degradation**: staying useful when parts of the system are down.
10. **Cell-based architecture**: making sure that a failure reaches only a few customers.
11. **Control plane and data plane**: letting the system that changes things fail without the one that serves.
12. **Tenant placement**: deciding which customers share a server, and moving the one who has outgrown it.
13. **Metastable failures**: getting back up when the cause is gone and the system keeps itself down.
14. **Model-serving capacity**: planning for servers that start slowly and requests whose cost nobody knows before they end.

## How to run

Each lesson is a folder on its own. From the repository root:

```bash
cd system-design/scalability/stateless-services     # or any other lesson folder
make test          # unit, integration and regression tests
make load-test     # the load test with its numbers
make run-all       # every demo, or start the server, check it answers and stop it
```

Each lesson's README has a **How to run** section with its own commands, and
[../README.md](../README.md#running-the-tests) lists the toolchain each language needs.

## Related core lessons

* [Load balancing](../load-balancing/README.md): spreading requests over the instances
  these lessons add.
* [Consistent hashing](../consistent-hashing/README.md) and [Sharding](../sharding/README.md):
  the placement schemes behind sticky routing and partitioning.
* [Rate limiting](../rate-limiting/README.md): the per-client side of load shedding.
* [Distributed cache](../distributed-cache/README.md) and [Chat app](../chat-app/README.md):
  shared state and long-lived connections at scale.
