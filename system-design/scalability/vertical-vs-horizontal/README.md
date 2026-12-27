# Vertical vs horizontal scaling

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/python--system-design-scalability-vertical-vs-horizontal.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/python.yml)

Author: Animesh Kumar Dubey

There is no basic version of this topic elsewhere in the repo. It builds on [load balancing](../../load-balancing/) (spreading requests over replicas) and [sharding](../../sharding/) (splitting the data); this lesson is the production-scale comparison of the two ways to grow one service.

## The problem

A product catalogue API serves `GET /products/{id}` (90% of requests, read-heavy) and `POST /orders` (10%, write-heavy: an order reserves stock for one or more products, all or nothing, and must never oversell). Traffic doubles. You can **scale up** (vertical: move to a box with more cores, memory, disk IOPS and network) or **scale out** (horizontal: run N copies behind a load balancer). Scaling up keeps one process, one cache and one database primary, so it is simple and strongly consistent, but it stops at the largest machine you can buy, gets more expensive per core near the top, and a crash takes out everything. Scaling out adds capacity a box at a time and a crash takes out 1/N, but now the shared database becomes the bottleneck, each node's cache sees only part of the traffic, writes must invalidate caches on other nodes, replicas serve stale reads and orders that span shards need coordination. This lesson runs one node of the catalogue for real, runs whole deployments of both kinds in a simulation with the same routing and cache code, and measures where each one stops: the core count where a global lock makes the box slower, the node count where round-robin caching stops helping, the cost at four loads, what a crash does, and which consistency you give up.

## When to use it and when not to

**Scale up first when**

- one box with a standby carries the peak at a reasonable price (below about 96 vCPU in the illustrative price table, where the price per core is still flat);
- the workload needs strong consistency or multi-row transactions that would otherwise cross shards (orders for several products, inventory, ledgers);
- the team is small: one box has one log, one cache and no rebalancing;
- the code scales with cores. Measure it first: example 1 shows a global lock that makes 32 cores slower than 8.

**Scale out when**

- the peak is beyond the largest box, or close to it (the price cliff, and no room for next year);
- one failure must not take out everything: N + 1 boxes lose 1/(N + 1) of capacity on a crash, one box loses all of it until the standby takes over;
- load varies a lot during the day (add and remove boxes instead of paying for the peak all day);
- the app tier is stateless or can be made so (see [stateless services](../stateless-services/)), and requests can be routed by key so each node caches its own part.

**Neither helps when** the bottleneck is a lock, a single hot row or one hot product. More cores make a contended lock worse, more boxes send the same hot product to the same shard. Fix the contention (striped locks, splitting the hot item) before buying hardware.

### Decision guide

| Question | If yes | If no |
|---|---|---|
| Does throughput keep rising with cores when you measure 1, 2, 4, 8, 16 cores and fit the USL? | Scaling up is an option | Fix the contention first (example 1: one global lock peaks at 8 cores, 64 striped locks scale to 32) |
| Is one box per tier plus its standby at least 10% cheaper than N + 1 small boxes with replicas? | Scale up (example 5: 2,000/s costs $420 a month against $586; true up to about 2,400/s) | Scale out (10,000/s: $1,567 against $2,803; 120,000/s: no single box). Up to about 20,000/s one 64 vCPU box still carries the load at 60%: a choice you pay for, to keep one primary and strong reads. (The cost model picks single boxes up to about 37,000/s, but for boxes above 32 vCPU it is [too hopeful](#1-one-box-more-cores-vertical_scalingjson)) |
| Must a single failure leave most capacity serving? | Scale out the app tier (N + 1) | A box plus standby gives about 4.3 nines if failover works |
| Is the database primary the bottleneck after scaling out? | Hash-route to raise the cache hit rate, then read replicas (reads), then shards (writes) | Keep one primary: it is the only place reads are always current |
| Must every read see the latest write? | Keep those reads on the primary, or pass the write's LSN (read your writes) | Eventual reads from replicas and caches are fine |
| Do most write transactions touch several keys? | Shard so they stay on one shard, or stay vertical for the database | Shard by the key |

`GET /plan?rps=<n>` answers the cost question (the second row) from the cost model ([`cost.py`](scaling/cost.py) `advise`).

## Requirements

**Functional**

- `GET /products/{id}` with a read policy: `eventual` (node cache, then any replica), `primary`, `read_your_writes` (the client sends the LSN of its last write) or `monotonic` (a session sticks to one replica).
- `PUT /products/{id}` creates a product or changes its price; a name or stock left out keeps its value, so a price edit cannot undo orders. `POST /orders` reserves stock for 1 to 50 items, all or nothing; 409 when any item is out of stock.
- `GET /plan?rps=<n>`: the vertical plan, the horizontal plan, the cost of each and the recommendation (`vertical`, `horizontal` or `shard the database`).
- `GET /health`, `GET /metrics` (Prometheus text), one JSON log line per answered request with its request id.

**Non-functional** (the SLO used to find each setup's knee, and the numbers the plans are sized for)

- p99 at most 25 ms and under 1% errors at the planned load; the client gives up after 250 ms.
- No order ever oversold, with one app node or many: the primary takes an order only if none of its products has changed since its stock was read (a conditional write).
- Stale reads bounded: replica lag (50 to 200 ms here) plus the node cache TTL; a `primary` read is never stale, and a `read_your_writes` read is never older than the LSN the client sends (its own last write; another client's later order may be missing).
- Survive the loss of one app node at peak: N + 1 sized at 60% target utilisation; in the large plan, survive one zone of three.
- Availability target 99.95% a month for the whole request path (load balancer, app tier, database).
- Illustrative sizes: 200,000 products in the simulation, 100 million in the capacity plan; 2 billion requests a day at 3x peak.

## Architecture

![Vertical vs horizontal scaling: on the left one app box (HTTP handler, node cache, catalog with 64 striped locks) in front of one database primary, with a standby box; on the right a load balancer routing by product id to N small app nodes with their own caches, in front of database shards each with a primary and a replica; the knee and monthly cost of six setups along the bottom](docs/architecture.png)

What runs and what is modelled: `make run` starts **one app node** (HTTP handler, node cache, striped locks) with one primary and two lagging replicas, all in the memory of one process, so a restart loses the data. The load balancer, the N nodes, health checks, standby, failover and shards exist in the simulation ([`cluster.py`](scaling/cluster.py)), which uses the real routers and the real cache, and in the cost and availability formulas. Orders across shards (two-phase commit) and splitting a hot product's stock are counted, not implemented. Several app nodes on one primary are run in the tests and in example 4.

```mermaid
flowchart LR
  subgraph UP["Scale up (vertical)"]
    C1[Clients] --> BOX["One box, 16 to 64 cores<br/>HTTP handler, node cache,<br/>catalog with 64 striped locks"]
    BOX -->|reads + writes| P1[("Database primary")]
    BOX -. failover .-> SB["Standby box (cold cache)"]
  end
  subgraph OUT["Scale out (horizontal)"]
    C2[Clients] --> LB["Load balancer<br/>consistent hash on product id"]
    LB --> N1["node 1: 4 cores + cache"]
    LB --> N2["node 2: 4 cores + cache"]
    LB --> N3["node N: 4 cores + cache"]
    N1 -->|orders| S1P[("shard 1 primary")]
    N2 -->|cache misses| S1R[("shard 1 replica")]
    N3 -->|orders| S2P[("shard 2 primary")]
    S1P -. async log, 50 to 200 ms .-> S1R
    S2P -. async log .-> S2R[("shard 2 replica")]
  end
```

An order followed by a read of the same product, with and without the LSN token:

```mermaid
sequenceDiagram
  participant C as Client
  participant A as App node
  participant P as Primary
  participant R as Replica (200 ms behind)
  C->>A: POST /orders {p1 x 2}
  Note over A: takes its own lock, the stripe of p1
  A->>P: read p1
  P-->>A: stock 5 (version LSN 17)
  A->>P: write stock 3 if p1 is still at LSN 17
  P-->>A: done, LSN 42 (refused if another node wrote p1 first: read and check again)
  A-->>C: 201, X-LSN: 42
  C->>A: GET /products/p1 (eventual)
  A->>R: read p1
  R-->>A: stock 5 (has applied up to LSN 41)
  A-->>C: 200 stock 5, X-LSN: 17 (stale)
  C->>A: GET /products/p1?consistency=read_your_writes, X-Min-LSN: 42
  A->>R: applied LSN >= 42? no
  A->>P: read p1
  A-->>C: 200 stock 3, X-Read-Source: primary
```

| Module | What it does |
|---|---|
| [`catalog.py`](scaling/catalog.py) | products, all-or-nothing orders with a conditional write under striped locks (sorted stripe order, so crossing orders cannot deadlock), cached reads |
| [`store.py`](scaling/store.py) | one primary and asynchronous replicas with LSNs; conditional writes; read policies; failover that loses unapplied writes |
| [`cache.py`](scaling/cache.py) | node-local LRU cache with a TTL |
| [`routing.py`](scaling/routing.py) | round robin, hash mod N, consistent hashing (virtual nodes), fixed slots; md5, never Python's salted `hash` |
| [`usl.py`](scaling/usl.py) | Amdahl's law and the Universal Scalability Law, and their least squares fits |
| [`cores.py`](scaling/cores.py) | a discrete-event model of one box with N cores, a global lock or striped locks, and cache-line coherence cost |
| [`machine.py`](scaling/machine.py), [`cost.py`](scaling/cost.py) | instance sizes (cores, memory, disk IOPS, network), which runs out first, the illustrative price table, vertical and horizontal plans, the capacity plan |
| [`availability.py`](scaling/availability.py) | nines of one box, a box plus standby, N + k behind a load balancer, parts in series |
| [`cluster.py`](scaling/cluster.py), [`simulation.py`](scaling/simulation.py) | a whole deployment on a virtual clock (routing, caches, app queues, database queues, crashes) and the ramps of six setups |
| [`http_api.py`](scaling/http_api.py), [`metrics.py`](scaling/metrics.py) | the HTTP service, request ids, JSON logs, `/metrics` |
| [`examples.py`](scaling/examples.py), [`demo.py`](scaling/demo.py), [`loadtest.py`](scaling/loadtest.py) | the five worked examples, `make run-all`, `make load-test` |

## How it works

![How it works: measured throughput against cores for a global lock, 64 striped locks and a flash sale with the USL fit and the Amdahl fit; cache hit rate per node against node count for round robin and hash routing; the share of keys that move from 4 to 5 nodes for hash mod N, consistent hashing with 1, 16 and 128 points and fixed slots; and the stale read share of four read policies 10, 100 and 300 ms after a write](docs/algorithms.png)

**1. How far one box goes: Amdahl and the USL.** Throughput on N cores is modelled by the Universal Scalability Law (Neil Gunther):

```
X(N) = lambda N / (1 + sigma (N - 1) + kappa N (N - 1))
```

`lambda` is one core's throughput, `sigma` the share of work that is serialised (contention: waiting for a lock), `kappa` the coherence cost (every pair of cores exchanging cache lines for the lock and shared data). With `kappa = 0` this is Amdahl's law, which only flattens out at `lambda / sigma`. With `kappa > 0` throughput **peaks** at `N* = sqrt((1 - sigma) / kappa)` and then falls: the retrograde region. [`usl.py`](scaling/usl.py) fits both by linear least squares on the transformed measurements `N / C(N) - 1 = sigma (N - 1) + kappa N (N - 1)`, where `C(N) = X(N) / X(1)`. Measure at 1, 2, 4, 8, 16 and 32 cores, fit, and read the peak off the fit before you buy the 64-core box. A fit with no peak is no promise for that box: example 1 shows one that is wrong from 64 cores on, so measure on the size you want to buy, too.

The "measurements" come from [`cores.py`](scaling/cores.py): a discrete-event model of one box. Each core runs requests closed-loop (no think time); a request spends 0.80 ms (read) or 1.20 ms (order) outside any lock and 0.08 ms or 0.40 ms inside its critical section; every critical section also grows by 4% per other core (the lock's cache line moving between cores). With one global lock every request queues for the same lock; with 64 stripes it only queues behind requests for products on the same stripe, plus 0.004 ms under one small shared lock for a statistics counter. The model is of a catalogue whose reads run under the lock too. The Python service of this lesson takes a stripe only for orders and product edits; its reads pass one short lock in the cache and one in the store, whatever the number of stripes.

**2. Striped locks.** `stripe_of(product) = CRC-32(product) mod 64`. An order for several products takes the stripes of all of them **in ascending stripe order** and releases them in reverse, so two orders for (x, y) and (y, x) cannot deadlock (`test_multi_product_orders_take_stripes_in_order`). Inside the stripes it reads stock on the primary, checks every item and writes every item, or raises `OutOfStock` and writes nothing.

The stripes live in the memory of one process, so they protect the stock only while there is one app node. With N nodes each has its own 64 locks: two nodes read stock 3, both accept an order for 2, and a unit is oversold. Routing by product id does not prevent it, because an order for (x, y) goes to x's node and one for (y, x) to y's. So the rule sits in the primary, the one place all nodes share: `write_if` ([`store.py`](scaling/store.py)) writes an order only if every product in it is still at the LSN the node read (in SQL: `UPDATE ... WHERE id = ? AND version = ?`, or `AND stock >= ?`). If another node came first, nothing is written, and the order reads and checks again. All products of an order share one log entry, so a replica or a failover never has half an order. The stripes stay: they keep the orders of one node from colliding on the primary.

**3. Scaling out the app tier, and its cache.** Each node has its own LRU cache with a TTL. With **round robin** every node sees every product, so every node caches the same hot set and the hit rate per node falls as nodes are added (each node sees 1/N of each product's reads, so entries expire before they are reused); a write must also invalidate the product on every node (N messages). With **consistent hashing on the product id** ([`routing.py`](scaling/routing.py), 64 virtual nodes per node in the simulation) each product has one home node: the hit rate stays where one big cache would be, and a write of one product invalidates one copy (an order for two products runs on the node of one of them; the other's node keeps its old entry until the TTL). The price: a hot product loads one node more than the others (busiest node 1.34x the mean at 8 nodes, 2.05x at 32), and when a node dies its products move to the next node on the ring, which starts cold for them.

**4. The shared database, then replicas, then shards.** Once the app tier is spread out, every cache miss and every order lands on one primary. Read replicas take the cache misses (each also spends 0.5 ms applying every write); orders still go to the primary because they must read current stock. More replicas share the reads but not the applies: each one applies every order, so a replica needs room for all of them before it serves its first read. When writes outgrow one primary, shard by product id with 1,024 fixed slots: adding a shard moves whole slots, about 1/(N + 1) of the data. An order for two products on different shards needs a coordinated commit: two-phase commit costs about 8 messages instead of 2.

**5. Read policies over replicas.** Every write gets a log sequence number (LSN). A replica applies the log after its lag. `eventual` reads any replica (or the node cache); `read_your_writes` reads a replica only if it has applied the client's LSN, else the primary; `monotonic` pins a session to one replica so it never sees time go backwards; `primary` is the single-box behaviour. Promoting a replica loses every write it had not applied.

**6. Cost and availability.** [`cost.py`](scaling/cost.py) holds an **illustrative** price table (shaped like public cloud on-demand lists, not a quote): general purpose boxes at a flat $0.048 per vCPU-hour from 2 to 96 vCPU, then only high-memory sizes at 2.2 to 5.1 times that per vCPU. A vertical plan is the smallest app box and database box that carry the load at 60% utilisation, each with a standby. A horizontal plan is N + 1 boxes of 4 vCPU at 60%, a primary and standby, the cheapest read replicas that can both apply every order and share the reads (plus one spare), and a load balancer. Both plans assume 10% orders and 15% cache misses; with the 46% of misses or more that example 2 measures on small caches the database tier has to be bigger. [`availability.py`](scaling/availability.py) computes request-weighted availability: a box without standby is down for its repair time, with a standby for the failover time, and N + k nodes behind a load balancer lose 1/(N + k) of requests for the health-check time plus the share of capacity missing when more than k are down at once (binomial).

**7. The deployment simulation.** [`cluster.py`](scaling/cluster.py) runs a whole setup on a virtual clock in three passes (exact for FIFO stations without feedback): routing and caching in arrival order with the real router and the real LRU caches, so hit rates are measured; app nodes as multi-core FIFO queues whose service time is the request's CPU cost times the USL slowdown at that core count; then database primaries and replicas as FIFO queues. A request still queued at the 250 ms client deadline is an error. Crashes, health-check delay, the standby's failover and one client retry on the next node of the ring are part of the run. A request that was already on the node when it crashed is an error; only new requests to the dead node are retried.

## Worked examples

Each example is a function in [`examples.py`](scaling/examples.py); its output is in `tests/regression/golden/` and checked by `make test`. `make run-all` prints all five.

### 1. One box, more cores (`vertical_scaling.json`)

Requests/s on the simulated box at saturation:

| Cores | One global lock | 64 striped locks | Striped, flash sale (30% of all requests on one product) |
|---|---|---|---|
| 1 | 1,057 | 1,055 | 1,044 |
| 2 | 2,068 | 2,073 | 2,075 |
| 4 | 3,931 | 4,091 | 4,098 |
| 8 | **6,288** | 8,046 | 7,970 |
| 16 | 5,562 | 15,458 | **13,603** |
| 32 | 4,026 | **28,073** | 11,690 |

| Fit | sigma | kappa | R^2 | Peak |
|---|---|---|---|---|
| global lock, USL | 0.01545 | 0.00700 | 0.974 | 11.9 cores, 6,058/s |
| global lock, Amdahl | 0.2110 | 0 | 0.365 | never (ceiling 5,009/s) |
| 64 striped locks, USL | 0.0065 | 0 | 1.000 | none in range (ceiling 161,857/s) |
| flash sale, USL | 0 | 0.00182 | 0.969 | 23.4 cores, 12,506/s |

- With one global lock, 32 cores do **less** than 8 (4,026 against 6,288/s). Lock wait per request grows from 0.3 ms at 8 cores to 7.2 ms at 32. At 64 cores the USL predicts 2,240/s; Amdahl predicts 4,733/s, which is the mistake a planner makes with the wrong model (`test_amdahl_fit_cannot_show_the_retrograde_region`).
- 64 striped locks scale almost linearly up to 32 cores: 26.6x. Not for ever: see below what 64 cores do.
- A flash sale brings contention back even with stripes: measured throughput already falls from 16 to 32 cores (13,603 to 11,690/s), and the fit puts the peak at about 23.

Which resource runs out first on each instance size (read-heavy mix with striped locks; write-heavy is 50% orders):

| Box | vCPU | Memory | Cache hit | Cores limit | Disk limit | Network limit | Read-heavy bottleneck | Write-heavy | $/month per 1k req/s |
|---|---|---|---|---|---|---|---|---|---|
| gp.large | 2 | 8 GB | 58% | 2,096 | 4,445 | 6,562 | cores | 1,593 (cores) | 33.43 |
| gp.xlarge | 4 | 16 GB | 67% | 4,139 | 10,074 | 10,938 | cores | 3,132 (cores) | 33.86 |
| gp.4xlarge | 16 | 64 GB | 82% | 15,377 | 43,245 | 43,750 | cores | 11,224 (cores) | 36.46 |
| gp.16xlarge | 64 | 256 GB | 97% | 47,865 | 185,018 | 175,000 | cores | 26,990 (cores) | 46.85 |
| gp.24xlarge | 96 | 384 GB | 100% | 62,549 | 266,667 | 218,750 | cores | 28,967 (cores) | 53.78 |
| hm.32xlarge | 128 | 2,048 GB | 100% | 73,882 | 333,333 | 437,500 | cores | 28,400 (cores) | 131.79 |

The cores run out first in both mixes. With half of the requests being orders the box does less, because an order costs almost twice the CPU of a read and holds its lock five times as long: gp.4xlarge drops from 15,377 to 11,224/s. The disk is close behind on the small boxes (12,576/s on gp.4xlarge at 3 IOPS per order); at 4 IOPS per order it would run out first up to 16 vCPU (`test_a_costlier_order_can_still_make_the_disk_the_limit`). So fit the curve again for your own mix before you size a box.

**Believe the cores column only up to 32 vCPU.** The curve is measured from 1 to 32 cores; for bigger boxes the table draws the fit further, and there it promises too much. The same model, run at those sizes:

| Cores | 10% orders: fit | 10% orders: model | 50% orders: fit | 50% orders: model |
|---|---|---|---|---|
| 32 | 28,085 | 28,073 | 19,072 | 19,074 |
| 64 | 47,865 | 34,669 | 26,990 | 16,800 |
| 96 | 62,549 | 26,210 | 28,967 | 13,607 |
| 128 | 73,882 | 20,273 | 28,400 | 10,298 |

One stripe holds the hottest product, about 8% of all requests. Its lock is full at about 56 cores (at about 40 with half orders), and from there each extra core only makes its critical section longer: the retrograde region again, later than with one global lock. Up to 32 cores that lock still has room, so the measurements show no sign of it and the fit cannot know (`test_the_fit_promises_too_much_beyond_the_measured_cores`). The cores still run out first, only sooner than the table says. Everything in this lesson that uses a box above 32 vCPU with striped locks takes the fit and is therefore an upper bound: the setup V3 in the load test, the vertical plans above about 17,000/s, and the largest box in the capacity plan. The case for scaling out at those loads is stronger than the numbers show, not weaker.

The global lock caps every size at about 6,000/s: from gp.4xlarge up, a bigger box is slower (5,808, 4,016, 2,240, 1,530, 1,159/s).

### 2. More boxes: caches, bottlenecks and coordination (`horizontal_scaling.json`)

Cache hit rate per node (10,000 entries each, the same Zipf stream of 200,000 products):

| Nodes | Round robin: hit | DB reads per 1k requests | Invalidations per order | Copies of the hottest product | Hash routing: hit | DB reads per 1k | Invalidations per order |
|---|---|---|---|---|---|---|---|
| 1 | 48.5% | 465 | 1 | 1 | 48.5% | 465 | 1 |
| 2 | 43.4% | 511 | 2 | 2 | 52.9% | 426 | 1 |
| 4 | 34.3% | 593 | 4 | 3 | 53.6% | 419 | 1 |
| 8 | 24.3% | 681 | 8 | 7 | 53.5% | 418 | 1 |
| 16 | 15.6% | 759 | 16 | 5 | 53.4% | 419 | 1 |

One box with the memory of all 8 nodes (80,000 entries) hits 53.5%, the same as 8 hash-routed nodes: hash routing turns N small caches into one big one. With round robin, adding nodes **increases** database reads (`test_round_robin_cache_hit_rate_falls_as_nodes_are_added`).

Where the bottleneck moves (capacity model with the hit rates above, 8-core database boxes):

| Stage | Capacity | Bottleneck | Limits (requests/s) |
|---|---|---|---|
| 1 node | 4,139 | app tier | app 4,139; primary 16,600 |
| 4 nodes, round robin | 14,664 | db primary | app 16,556; primary 14,664 |
| 8 nodes, round robin | 13,547 | db primary | app 33,113; primary 13,547 |
| 8 nodes, hash routing | 17,423 | db primary | app 24,658; primary 17,423 |
| 8 nodes, hash routing, 2 read replicas | 24,658 | app tier | app 24,658; primary 32,000; replicas 51,753 |
| 16 nodes, hash routing, 4 shards x 1 replica | 40,858 | app tier | app 40,858; primaries 111,688; replicas 107,535 |
| 32 nodes, hash routing, 8 shards x 1 replica | 64,684 | app tier | app 64,684; primaries 201,860; replicas 194,354 |

Going from 4 to 8 round-robin nodes makes the service **slower** (14,664 to 13,547/s), because the cache hit rate falls and the primary takes the misses. The app tier of the hash-routed stages is limited by the hot product's node (1.34x, 1.62x and 2.05x the mean at 8, 16 and 32 nodes).

Two-product orders: with 2, 4, 8 and 16 shards, 50%, 75%, 88% and 94% of them span shards, and a two-phase commit takes them from 2 to 5.0, 6.5, 7.3 and 7.6 messages per order on average.

### 3. From 4 to 5 nodes (`partitioning.json`)

100,000 product ids; data moved assumes 100 million products of 2 KB.

| Scheme | Keys moved | Ideal | Busiest node / mean after | Data moved at 100M products |
|---|---|---|---|---|
| hash mod N | **79.7%** | 20% | 1.01 | 152.1 GB |
| consistent hashing, 1 point per node | 9.0% | 20% | **2.04** | 17.2 GB |
| consistent hashing, 16 points per node | 22.7% | 20% | 1.14 | 43.3 GB |
| consistent hashing, 128 points per node | 20.3% | 20% | 1.06 | 38.7 GB |
| 1,024 fixed slots | 19.8% | 20% | 1.01 | 37.8 GB |

Fixed slots move 204 slots, 51 from each old node, and end at 205, 205, 205, 205, 204. Hash mod N sends almost every cached product to a new node at once (`test_modulo_routing_moves_most_keys_when_a_node_is_added`). The hot product: on a normal day it is 4.1% of traffic and its shard is 1.15x the mean; in a flash sale with 30% of orders on it, 2.28x; splitting its stock into 5 buckets on 5 shards (an order takes a unit from any bucket) brings that to 1.10x.

### 4. What reads from replicas give up (`consistency.json`)

Replicas 50 and 200 ms behind; 1,000 sessions each write a new price and read it back:

| Read policy | 10 ms later: stale | 100 ms later | 300 ms later | Served by the primary |
|---|---|---|---|---|
| primary (the single box) | 0% | 0% | 0% | 100% |
| eventual (any replica) | **100%** | **50%** | 0% | 0% |
| read your writes (LSN token) | 0% | 0% | 0% | 100% at 10 ms, 0% at 100 ms |
| monotonic (sticky replica) | **100%** | **52%** | 0% | 0% |

- Time going backwards (a session sees the new price, then the old one 20 ms later): eventual 858 of 1,000 sessions, monotonic 0, primary 0.
- Failover at 1,000 writes/s: promoting a replica 0, 50 or 200 ms behind loses 0, 49 or 199 acknowledged writes.
- The lost update, with the second order arriving after the first has read the stock and before it writes (two orders for 2 of the last 3 units):

| App nodes | Locks per node | Write on the primary | Orders accepted | Units oversold |
|---|---|---|---|---|
| 1 | none | plain | 2 | **1** |
| 1 | 1 or 64 stripes | plain | 1 | 0 |
| 2 | 64 stripes | plain | 2 | **1** |
| 2 | 64 stripes | conditional | 1 | 0 |

The lock is enough on one node and useless on two (`test_two_app_nodes_must_not_oversell_the_same_stock`).

### 5. Cost and availability (`cost_and_availability.json`)

Prices are **illustrative**, shaped like public cloud on-demand lists, not a quote. Monthly cost at 730 hours:

| Load | Vertical (box + standby per tier) | Horizontal (N + 1 x gp.xlarge, primary + standby, replicas, load balancer) | Choice |
|---|---|---|---|
| 2,000/s | $420: 2 x gp.xlarge, 2 x gp.large | $586: 1 + 1 x gp.xlarge, 2 x gp.large, 2 replicas | vertical |
| 10,000/s | $2,803: 2 x gp.8xlarge, 2 x gp.2xlarge | $1,567: 5 + 1 x gp.xlarge | horizontal |
| 40,000/s | $21,716: 2 x **hm.32xlarge** (past the cliff) | $5,351: 17 + 1 x gp.xlarge | horizontal |
| 120,000/s | impossible: no single box is big enough for the app | $13,761: 49 + 1 x gp.xlarge, 2 x gp.16xlarge, 4 replicas | horizontal |

The vertical plan at 40,000/s trusts the fit at 128 cores. The model itself reaches 20,273/s there (example 1), so in truth no single box of the table would carry 40,000/s.

After one app box fails, the vertical plan serves nothing until the standby takes over; the horizontal plans keep 50%, 83%, 94% and 98% of capacity.

Availability (2 failures per box per year, 4 h repair, 120 s failover that works 95% of the time, 10 s health check, 10 min to replace a node; illustrative):

| Setup | Availability | Nines | Downtime per year |
|---|---|---|---|
| 1 big box (app + database), no standby | 99.909% | 3.04 | 480 min |
| 1 big box + standby | 99.9947% | 4.28 | 27.8 min |
| app box + standby, database box + standby | 99.989% | 3.98 | 55.6 min |
| 8 + 1 small app boxes (app tier alone) | 99.99994% | 6.19 | 0.34 min |
| 8 + 1 app boxes x load balancer (99.99%) x database + standby | 99.985% | 3.81 | 80.7 min |
| the same with a 30 s database failover | 99.989% | 3.95 | 58.7 min |

Scaling out the app tier alone buys two nines; the whole path is then set by the parts that are still single (the database primary and the load balancer). Multiplying the availability of all 9 nodes as if each were needed is wrong and says more boxes are worse (`test_availability_of_n_plus_one_is_not_the_product_of_availabilities`).

### Usage

```python
from scaling.clock import FakeClock
from scaling.store import ReplicatedStore
from scaling.cache import LocalCache
from scaling.catalog import Catalog
from scaling.usl import fit_usl
from scaling.cost import advise

clock = FakeClock(0)
catalog = Catalog(ReplicatedStore(clock, (50.0, 200.0)), stripes=64, cache=LocalCache(10_000, 5_000, clock))
catalog.put_product("p1", "kettle", 1999, stock=5)
order = catalog.place_order([("p1", 2)])                         # all or nothing, one conditional write
print(catalog.get_product("p1", "eventual"))                     # (None, 'replica-0', 0): the replica is behind
print(catalog.get_product("p1", "read_your_writes", min_lsn=order.lsn))  # stock 3, from the primary

fit = fit_usl([1, 2, 4, 8, 16, 32], [1057, 2068, 3931, 6288, 5562, 4026])
print(round(fit.peak_n, 1), round(fit.predict(64)))               # 11.9 2240
print(advise(40_000)["choice"])                                   # horizontal
```

## Real-world examples

- **Stack Overflow** has described running its sites for years on a small number of large on-premises servers, with a primary SQL Server and a replica, scaling up rather than out (Nick Craver, "Stack Overflow: The Architecture, 2016 Edition").
- **Let's Encrypt** has written about serving its certificate authority from one large primary database server and upgrading it to bigger hardware (more cores and memory) to keep up with growth ("The Next Gen Database Servers Powering Let's Encrypt", 2021).
- **Figma** has described scaling its Postgres first vertically to the largest instance available, then splitting tables across databases (vertical partitioning), then sharding tables horizontally ("How Figma's databases team lived to tell the scale", 2024).
- **GitHub** has described partitioning its main MySQL database into several clusters by domain as load grew ("Partitioning GitHub's relational databases to handle scale", 2021).
- **Shopify** has described splitting its platform into "pods", each with its own MySQL and the shops assigned to it, so a shop's data and requests stay in one pod.
- Stateless web tiers behind load balancers with auto scaling groups are the common horizontal pattern on public clouds (see [auto-scaling](../auto-scaling/)); consistent-hash routing to node caches is what memcached clients such as ketama and many CDNs do.
- Neil Gunther's USL is used for capacity planning in practice; Baron Schwartz's "Practical Scalability Analysis with the Universal Scalability Law" shows it applied to databases.

## Trade-offs

| | Scale up (one bigger box) | Scale out (N small boxes) |
|---|---|---|
| Capacity limit | the largest box; past about 96 vCPU only high-memory sizes at 2 to 5 times the price per core | add boxes; the shared database, then the hot shard, becomes the limit |
| Cost at low load | lower: no load balancer, fewer replicas ($420 against $586 at 2,000/s) | higher fixed cost |
| Cost at high load | rises steeply past the cliff ($21,716 at 40,000/s) | about linear ($5,351 at 40,000/s) |
| Failure | everything until the standby takes over (2 s in the simulation, 100% errors), then a cold cache | 1/N of capacity; requests on the node at that moment fail (0.01% of that second), new ones are retried on the next node (0 errors) |
| Consistency | one primary: every `primary` read current, transactions local | replicas lag; caches on several nodes; stock is safe only through a conditional write on the primary; cross-shard orders need coordination |
| Caching | one cache, one copy of each product | N caches; needs key routing or the hit rate falls with N |
| Contention | a global lock gets worse with every core | each node has its own locks, which do not see each other: two nodes that sell the same product meet on the primary, one is refused and tries again; a hot product still lands on one shard |
| Operations | one box to patch, but patching it is downtime unless you fail over | rolling deploys, but more moving parts, rebalancing, more logs |
| Growth step | a size up (often 2x), with a restart | one box at a time, no restart |
| Software | can stay simple (shared memory, local transactions) | must be stateless or key-routed, idempotent retries (not built here: see [idempotency keys](../../patterns/idempotency-keys/)) |

## Back-of-the-envelope numbers

A large catalogue: **2 billion requests a day**, 10% orders, peak 3x the average, 100 million products ([`cost.py`](scaling/cost.py) `capacity_plan`).

| Quantity | Estimate |
|---|---|
| Average rate | 2e9 / 86,400 = 23,148 requests/s |
| Peak | 69,444 requests/s (6,944 orders/s) |
| Catalogue | 100M x 2 KB = 190.7 GB: fits in the cache of one 384 GB box (60% of its memory; a 256 GB box holds 79% of it), or of many small caches together |
| Orders stored | 200M a day x 1.5 KB = 286 GB/day; 306 TB a year with 3 copies |
| Network at peak | 10 KB per request: 5.7 Gbit/s |
| App tier | one gp.xlarge does 4,139/s at 100%, 2,483/s at 60%: 28 nodes at peak, **42** to survive losing one zone of three ($5,887/month) |
| Database writes | 6,944 orders/s x 2.5 ms = 17.4 cores on primaries: more than one 8-core box at 60% (4.8 cores), so **4 shards** (a power of two) |
| Read replicas | cache-miss reads (40% misses) and log apply: 2 per shard; 16 database boxes in all ($4,485/month) |
| One box instead | the largest box in the table (448 vCPU) does at most 120,770/s for the app alone at 100% (the fit far beyond the measured 32 cores, see [example 1](#1-one-box-more-cores-vertical_scalingjson)), at 5x the price per core, with no room to grow and no way to survive its loss |

## Failure modes

- **A global lock in a scaled-up box**: more cores, less throughput (6,288/s at 8 cores, 4,026/s at 32).
- **Hot product**: one stripe, one cache node and one shard take the flash sale; the busiest shard runs at 2.28x the mean.
- **Big box crash**: 100% errors until the standby is promoted, then a cold cache (hit rate 38% instead of 56%) and a slow first minute for the database.
- **One small node crashes**: its products move to the next node on the ring, which misses on them; requests in flight on it fail (0.01% of that second), new requests sent to it are retried once on the next node; if N + 1 was sized at 100% instead of 60%, the rest saturate.
- **Round robin with node caches**: the hit rate falls with every node added and database reads rise.
- **Hash mod N routing or sharding**: adding one node moves 80% of keys; every cache goes cold at once.
- **Stale reads after a write**: a user places an order and sees the old stock, or changes a price and sees the old one; time going backwards between two replicas.
- **Failover to a lagging replica**: acknowledged writes (orders) are lost.
- **Lost update**: check-then-write without a lock oversells the last units.
- **Several app nodes, each with its own locks**: the same lost update again, although every node locks correctly; only a conditional write on the primary stops it.
- **Price edit with an old stock**: an edit that writes back the stock its editor read earlier undoes the orders placed since, and their units are sold twice.
- **Order sent twice**: the answer is lost, the client sends the order again, and the stock is reserved a second time (no idempotency key here).
- **Deadlock between multi-product orders**: stripes taken in item order instead of a fixed order.
- **Cross-shard orders**: a crash between the two shards' commits leaves one reserved and one not, unless the order is coordinated (two-phase commit or a saga with compensation).
- **Price cliff**: the next vertical step costs 2 to 5 times as much per core.
- **Salted hashing**: routing with Python's `hash` sends the same product to different nodes in different processes.

## Going deeper: running it at scale

![Running it at scale: the knee of six setups in the virtual-clock ramp with cost per month; a crash of one big box against one of eight small boxes second by second; monthly cost of the vertical and horizontal plans at 2,000, 10,000, 40,000 and 120,000 requests/s; the price per vCPU-hour across box sizes with the cliff; and the availability table](docs/scaling.png)

*Every number in this image and in the tables below is read from `tests/regression/golden/`, so `make test` fails if the code stops producing them. Only the real HTTP run in section 5 is machine-dependent.*

The examples compare the two ways of scaling one piece at a time. This section runs whole deployments: how to partition, which consistency each read needs, what fails, what to measure, how each setup behaves under a ramp, and how many machines a large deployment takes.

### 1. Scaling and partitioning

- **App tier**: stateless nodes behind a load balancer that routes by product id with consistent hashing (64 to 128 virtual nodes per node), so each product is cached on one node and a write invalidates one copy. Session state, if any, lives in the client or a shared store, never on a node ([stateless services](../stateless-services/)).
- **Database**: one primary until writes outgrow it; read replicas first, because 90% of requests are reads and half of those miss the cache; then shards by product id over 1,024 fixed slots, so adding a shard moves about 1/(N + 1) of the products and nothing else.
- **Rebalancing** (4 to 5 shards): copy the moving slots in the background, stop writes to one slot for the final catch-up, switch the slot table, delete the old copy. With fixed slots 19.8% of products move; with hash mod N 79.7% would.
- **Hot product**: give it more than one home. Split its stock into buckets on several shards for orders, and replicate its read cache to several nodes (the hot set is small).
- **Multi-product orders**: keep them on one shard where you can (shard by something orders share, such as the seller), otherwise coordinate: two-phase commit (about 8 messages) or a saga that reserves per shard and compensates.

### 2. Consistency

| Read | Policy | Why |
|---|---|---|
| Stock check inside an order | `primary`, then a conditional write | the check holds only if nobody wrote since the read; a lock in one node cannot know |
| Product page after the user's own order or edit | `read_your_writes` with the LSN from the write | the user must see their own change |
| Product page for everyone else | `eventual` (cache, then replica) | at most TTL + replica lag old (5.2 s in `make run`: the first read after an order can put a lagging replica's old value back into the cache for a full TTL); the price shown is confirmed at checkout |
| Paging through results in one session | `monotonic` | never see a newer version and then an older one |
| Reports, search indexing | replica or a snapshot | a few seconds old is fine |

The single box gives all of this for free when it reads from its primary. Scaling out reads gives it up unless each endpoint chooses its policy. Failover must promote the replica with the highest applied LSN, and with asynchronous replication the writes it had not applied are lost (49 at 50 ms of lag and 1,000 writes/s); use semi-synchronous replication for orders if losing them is not acceptable. The new primary then hands out the LSNs of the lost writes again, so an old token no longer proves that a replica has the client's write, and an order that read its stock before the failover must start again. Real systems add an epoch or timeline number to the LSN for this (not built here).

### 3. Failure handling

| Failure | How it is detected | Mitigation | Test that proves it |
|---|---|---|---|
| Global lock limits the box | throughput falls as cores rise; `catalog_lock_wait_seconds_total` grows faster than requests | striped locks, sorted stripe order | `test_global_lock_around_the_catalogue_makes_more_cores_slower`, `test_global_lock_curve_has_a_retrograde_region_and_striped_does_not` |
| Fit used beyond the measured sizes | the bigger box does less than the plan says | measure on the size you want to buy | `test_the_fit_promises_too_much_beyond_the_measured_cores` |
| Capacity planned with Amdahl | measured curve turns down, the plan does not | fit the USL, read `peak_n` | `test_amdahl_fit_cannot_show_the_retrograde_region` |
| Oversold stock under concurrent orders on one node | units sold above stock received | check and decrement under the product's stripe, on the primary | `test_stock_never_negative_under_concurrent_orders`, `test_concurrent_orders_over_http_never_oversell` |
| Oversold stock across several app nodes | units sold above stock received, although every node locks | conditional write on the primary (`write_if`), read and check again when it is refused | `test_two_app_nodes_must_not_oversell_the_same_stock`, `test_many_app_nodes_sell_exactly_the_stock` |
| A price edit undoes orders | stock goes up without a delivery | leave `stock` out of the edit: it keeps the value the primary holds at that moment | `test_price_edit_must_not_bring_sold_units_back`, `test_a_price_edit_without_stock_keeps_the_orders` |
| Half an order on a replica or after a failover | stock of one product reduced, of the other not | all products of an order in one log entry | `test_a_replica_or_a_failover_never_has_half_an_order` |
| Order sent twice after a lost answer | two order ids for one basket | not handled here: `POST /orders` has no idempotency key ([idempotency keys](../../patterns/idempotency-keys/) builds one) | none |
| Deadlock between multi-product orders | threads stuck, request timeouts | take stripes in ascending order | `test_multi_product_orders_take_stripes_in_order` |
| Big box crash | health check fails; 100% errors | standby promoted (2 s), warm the cache before taking full traffic | `test_a_crashed_single_box_fails_everything_until_failover` |
| One of N nodes crashes | load balancer health check (1 s) | pull it, clients retry new requests once on the next ring node, N + 1 headroom; what was in flight on it fails | `test_a_crashed_node_with_retries_loses_no_requests`, `test_n_plus_one_capacity_must_survive_one_node_loss` |
| Cache hit rate falls as nodes are added | `cache_hits_total / (hits + misses)` per node falls; database reads rise | route by product id | `test_round_robin_cache_hit_rate_falls_as_nodes_are_added`, `test_round_robin_invalidates_every_node_and_hash_routing_one` |
| Most keys move when a node is added | hit rate collapses on every node at once | consistent hashing or fixed slots | `test_modulo_routing_moves_most_keys_when_a_node_is_added`, `test_consistent_hashing_moves_about_one_fifth_when_a_fifth_node_joins` |
| Routing differs between processes | hit rate low on every node, each product cached everywhere | md5 hash, never Python's salted `hash` | `test_routing_must_not_use_pythons_salted_hash` |
| Stale read after a write | `catalog_stale_reads_total`, `catalog_replica_lag_writes` | LSN token (`read_your_writes`) or primary | `test_read_after_write_on_replica_is_stale_without_lsn_token`, `test_eventual_read_right_after_a_write_is_stale_and_the_lsn_token_fixes_it` |
| Old cache entry after a write on another node | stale reads served from `cache` | TTL bounds it; key routing removes it for writes of one product | `test_cache_entry_must_not_outlive_its_ttl_after_a_write_elsewhere` |
| Failover to a lagging replica | `catalog_primary_lsn` went backwards | promote the most current replica; semi-sync for orders | `test_promote_loses_the_writes_the_replica_had_not_applied` |
| Hot product in a flash sale | one shard and one stripe far above the mean | split its stock into buckets on several shards | `test_hot_product_brings_back_some_contention_even_with_stripes` |
| Replicas that can never catch up | replica lag grows without end | count the applies on every replica, not once | `test_every_replica_has_room_to_apply_every_order` |
| Wall clock set back | replicas look empty, cache entries outlive their TTL | measure lag and TTL with a monotonic clock | `test_system_clock_must_not_follow_the_wall_clock_back` |
| Vertical plan without a standby | a single failure is hours of downtime | price the standby in | `test_cost_of_vertical_includes_the_standby` |
| Availability of N + 1 computed in series | the plan says more boxes are worse | binomial: down only when more than k are down | `test_availability_of_n_plus_one_is_not_the_product_of_availabilities` |
| Overload past the knee | p99 rises to the 250 ms deadline, then errors | scale before 60% to 70% utilisation; shed load | `test_overload_drops_requests_and_names_the_app_tier` |

### 4. Observability

`GET /metrics` (Prometheus text format):

| Metric | Type | Meaning |
|---|---|---|
| `http_requests_total{method,route,status}` | counter | every answered request, by route template (`/products/{id}`), never by id; an unknown path is `unknown`, an unknown method `other` |
| `http_request_duration_seconds` | histogram | server time per request |
| `catalog_reads_total{source}` | counter | reads answered from `cache`, `replica` or `primary`, 404s included |
| `catalog_stale_reads_total{source}` | counter | reads that returned an older version than the primary held at that moment (or a 404 for a product a replica does not have yet) |
| `catalog_orders_total{result}` | counter | `placed`, `out_of_stock`, `unknown_product` |
| `catalog_units_sold_total` | counter | units reserved by placed orders |
| `catalog_lock_acquisitions_total`, `catalog_lock_contended_total`, `catalog_lock_wait_seconds_total` | counter | how often a stripe was busy and how long orders and product edits waited for it: the part of the USL's contention term that comes from this lock (the internal locks of the store and the cache are not measured) |
| `catalog_lock_stripes` | gauge | 1 means one global lock |
| `catalog_primary_lsn`, `catalog_replica_lag_writes{replica}`, `catalog_replica_lag_ms{replica}` | gauge | position of the primary's log; writes a replica has not applied yet; age of the oldest of them (0 when it has them all; in this model never above the configured 50 and 200 ms) |
| `cache_hits_total`, `cache_misses_total`, `cache_invalidations_total`, `cache_entries` | counter, gauge | the node cache |

Every answered request writes one JSON log line with its `X-Request-ID` (echoed if the caller sent a plain one, otherwise generated), the route, the status, where a read came from and how long a placed order waited for its locks:

```
{"event": "http_request", "request_id": "order-1", "duration_ms": 0.168, "lock_wait_ms": 0.0, "lsn": 1001, "method": "POST", "order_id": "ord-0001001", "path": "/orders", "route": "/orders", "status": 201}
{"event": "http_request", "request_id": "req-000003", "consistency": "eventual", "duration_ms": 0.09, "lsn": 2, "method": "GET", "path": "/products/p0001", "route": "/products/{id}", "source": "replica-0", "status": 200}
```

**SLIs and SLOs**

| SLI | SLO |
|---|---|
| Oversold units (units sold minus stock received, from reconciliation) | 0, always |
| Availability: share of requests answered without a 5xx or a timeout | 99.95% over 30 days |
| Latency of `GET /products/{id}` and `POST /orders` at the server | p99 under 25 ms |
| `primary` reads that are stale; `read_your_writes` answers with an LSN below the token sent (compare `X-LSN` in the client: the metric has no label for the policy) | 0 |
| Replica lag | p99 under 500 ms |
| Utilisation of the busiest app node and the busiest primary at peak | under 60% (room for one node loss) |

**Alerts**

- **Page**: 5xx or timeout rate burning the 99.95% budget 14 times too fast over 1 hour; or any oversold unit.
- **Page**: replica lag (`catalog_replica_lag_ms`) above 5 s (failover would lose 5 s of orders; read-your-writes falls back to the primary and can overload it).
- **Ticket**: busiest app node or primary above 70% at the daily peak for 3 days (the next node loss puts it past the knee); `catalog_lock_wait_seconds_total` per order rising (contention: the USL kappa is growing).
- **Ticket**: cache hit rate per node falling after a scale-out (routing is not by key, or the TTL is too short); `catalog_stale_reads_total{source="replica"}` share rising.
- **Dashboard**: requests/s against cores or nodes over time, refitted to the USL each quarter, with the fitted peak marked.

### 5. Load test

`make load-test` runs two parts in about 13 s.

**(a) Deterministic simulation on a virtual clock** ([`simulation.py`](scaling/simulation.py), [`cluster.py`](scaling/cluster.py)). Six setups of the same catalogue, ramped in 400 ms steps of Poisson arrivals: 10% orders, product ids Zipf 0.9 over 200,000 products, cache TTL 30 s, 0.5 ms database reads, 2.5 ms writes and 0.5 ms for a replica to apply a write. The knee is the highest step with p99 at most 25 ms and under 1% errors. Costs use the illustrative price table (each vertical box with a standby).

| Setup | Cores | Knee | p50 | p95 | p99 | Cache hit | Next step | Its p99 | Bottleneck past the knee | $/month | $/month per 1k req/s |
|---|---|---|---|---|---|---|---|---|---|---|---|
| V1 one 16-core box, global lock | 16 | **6,000/s** | 11.2 | 19.9 | 22.3 | 55% | 8,000/s | 174.9 | app (the lock) | 1,682 | 280 |
| V2 one 16-core box, striped locks | 16 | 12,000/s | 1.3 | 4.2 | 5.5 | 57% | 16,000/s | 29.0 | app | 1,682 | 140 |
| V3 one 64-core box, 32-core database | 64 | **48,000/s** | 2.0 | 5.3 | 6.7 | 67% | 56,000/s | 74.8 | app | 6,728 | 140 |
| H1 8 x 4 cores, round robin, 1 primary | 32 | 12,000/s | 1.5 | 4.3 | 5.7 | 28% | 16,000/s | 63.9 | db primary | 1,707 | 142 |
| H2 8 x 4 cores, hash routing, 2 replicas | 32 | 24,000/s | 1.4 | 5.9 | 11.5 | 61% | 28,000/s | 68.5 | app | 2,268 | **94** |
| H3 16 x 4 cores, hash routing, 4 shards | 64 | 40,000/s | 1.3 | 5.8 | 13.8 | 64% | 48,000/s | 89.4 | app | 5,631 | 141 |

Latencies in ms. The ramp of H1 shows the shared primary saturating while the app tier is at 49%:

| Offered | Served | Errors | p50 | p95 | p99 | Cache hit | App utilisation | Primary utilisation |
|---|---|---|---|---|---|---|---|---|
| 8,000 | 7,940 | 0% | 1.3 | 4.2 | 5.3 | 25% | 0.25 | 0.59 |
| 12,000 | 12,170 | 0% | 1.5 | 4.3 | 5.7 | 28% | 0.38 | 0.85 |
| 16,000 | 14,478 | 0% | 17.8 | 58.6 | 63.9 | 27% | 0.49 | 1.00 |
| 20,000 | 14,915 | 0% | 137.2 | 242.8 | 248.0 | 26% | 0.61 | 1.00 |
| 24,000 | 17,532 | 18.2% | 249.8 | 250.6 | 252.6 | 28% | 0.73 | 1.00 |

- Striping the locks doubles the box (V1 to V2) at no cost. On paper a box 4 times bigger (V3) carries 4 times the load at the same price per request, because the price table is flat up to 96 vCPU and the fit has no peak. The model at 64 cores tops out at 34,669/s ([example 1](#1-one-box-more-cores-vertical_scalingjson)), so V3 would break before that and not at 48,000/s.
- Eight small boxes with round robin (H1) are no better than one 16-core box: the hit rate falls to 28% and the primary saturates. Hash routing and two replicas (H2) double it and give the lowest price per request.
- Past every knee p99 jumps by 5 to 11 times within one step: run below 60% to 70% of the knee.

A crash 1 s into a 4 s run, the big box at 83% of its knee and the eight boxes at 67% of theirs:

| Second | One big box (V2, 10,000/s; standby after 2 s) | One of 8 boxes (H2, 16,000/s; pulled after 1 s, clients retry once) |
|---|---|---|
| 1 | 10,009/s served, 0.17% errors (in flight at the crash), p99 5.5 ms, hit 56% | 16,076/s, 0.01% errors, p99 5.4 ms, hit 56% |
| 2 | 0/s served, **100% errors** | 15,845/s, **0 errors**, 1,638 retried, p99 8.1 ms, hit 58% |
| 3 | 0/s served, **100% errors** | 15,963/s, 0 errors, p99 5.5 ms, hit 60% |
| 4 | 10,120/s, 0 errors, p99 5.6 ms, **hit 38%** (cold standby) | 16,110/s, 0 errors, p99 5.4 ms, hit 63% |

**(b) Real HTTP run** (machine-dependent; this sample is from a shared 4-core machine). The real HTTP API in-process on a free port, 8 keep-alive client threads, 3,000 requests (90% `GET`, 10% orders of one or two products, Pareto-skewed), 200 products of which the 10 least popular have only 10 units left so orders race for the last units. It runs twice, with one global lock and with 64 stripes, and checks correctness only, never speed.

```
Real HTTP run, 1 global lock (machine-dependent): 3,000 requests from 8 keep-alive clients (2,706 GET, 294 orders: 220 placed, 74 out of stock)
  2,284 req/s, p50 3.14 ms, p95 6.63 ms, p99 8.93 ms; lock waits 61 (116.1 ms in total); stale reads served 2,373
  [ok] no unexpected status (only 200, 201, 409) and every X-Request-ID echoed
  [ok] no product sold beyond its stock
  [ok] final stock = initial - units sold, for every product
  [ok] scarce products asked for beyond their stock sold out (orders raced for the last units)
  [ok] metrics: orders placed and 409s = what clients saw
  [ok] metrics: every request counted (GETs, POSTs, reads by source)
  [ok] metrics: units sold = sum of units in placed orders
  [ok] client histogram saw every request

Real HTTP run, 64 striped locks (machine-dependent): 3,000 requests from 8 keep-alive clients (2,706 GET, 294 orders: 220 placed, 74 out of stock)
  2,169 req/s, p50 3.29 ms, p95 6.92 ms, p99 8.93 ms; lock waits 12 (23.0 ms in total); stale reads served 2,374
  (the same eight checks, all ok)
```

- Throughput is about the same with 1 and 64 locks because CPython's global interpreter lock runs one thread at a time: the real run cannot show the core curve, which is why section (a) and example 1 simulate the box. It does show the contention itself: 61 contended lock acquisitions (116 ms of waiting) with one lock against 12 (23 ms) with stripes.
- Most `eventual` reads are a few versions behind: the hottest product gets about half of all requests and is ordered about 100 times a second, so a replica 50 to 200 ms behind is nearly always behind on it. This is the normal state of eventual reads on a hot item, and why the stock is checked on the primary at checkout.

### 6. Capacity planning

The table in [Back-of-the-envelope numbers](#back-of-the-envelope-numbers) sizes a 2-billion-request-a-day catalogue at 42 app nodes over three zones, 4 database shards with a standby and 2 replicas each (16 database boxes), about $10,400 a month at the illustrative prices. The method, for any load:

1. Measure requests/s per box at 1, 2, 4, 8, 16 cores; fit the USL (`fit_usl`); never plan past the fitted peak or past the largest size you measured, and plan at 60% of the fitted throughput.
2. App nodes = peak / (60% of one node), rounded up, then enough extra to lose a zone (x 3/2 with three zones).
3. Primary cores = orders/s x write cost; shards = the next power of two of primary cores / (60% of one database box).
4. Cores per replica = reads/s x miss rate x read cost / replicas + **all** the shard's writes/s x apply cost, at most 60% of its box; at least two replicas per shard so one can fail.
5. Check the load balancer, the network (5.7 Gbit/s at peak here) and the storage growth (306 TB a year of orders with 3 copies: archive old orders).

`GET /plan?rps=<n>` is the smaller version for one load: N + 1 app nodes (one spare, not a zone), one primary with a standby, and replicas, with the cost of each plan. It never shards: above 1,075,200/s (10% orders) no primary in the table is big enough and its choice is `shard the database`, without a plan. Zones and shards are only in `capacity_plan()` ([`cost.py`](scaling/cost.py)), which made the table above.

#### What changes at 10x and 100x

**10x (20 billion requests a day, about 700,000/s at peak).**

- About 420 app nodes over three zones: deploys must be rolling and automated, and [auto-scaling](../auto-scaling/) on the daily curve saves about a third.
- About 36 database boxes' worth of order writes (174 primary cores at 60% of 8): 64 shards (still within 1,024 slots). Cross-shard orders become the common case; shard by something orders share, or accept a saga with compensation per shard.
- Hot products dominate a node: replicate the hottest few thousand products to every node (a small "hot set" cache), and split hot stock into buckets.
- The catalogue (190 GB) fits in memory several times over: put a shared cache tier ([distributed cache](../../distributed-cache/)) between nodes and replicas.
- Tail latency is set by the slowest of many parts: measure p99 per hop ([latency percentiles and capacity planning](../latency-percentiles-capacity-planning/)).

**100x (200 billion requests a day, about 7 million/s at peak).**

- Several regions: each region a full copy of the app tier and the read path; orders for a product go to its home region (or a per-region stock allocation that is rebalanced), since global strong consistency at this rate costs a cross-region round trip per order.
- Thousands of app nodes and hundreds of shards: rebalancing runs continuously, so slot moves must be online and throttled.
- No single box matters any more, but single services do: the load balancer tier, service discovery and the slot map become the things to make redundant.
- Vertical scaling comes back at the bottom: each database shard is still a box that should be as large as is cost effective, because fewer, bigger shards mean fewer cross-shard orders.

## API

| Method and path | Request | Response |
|---|---|---|
| `GET /products/{id}` | `?consistency=eventual\|primary\|read_your_writes\|monotonic` (default `eventual`); `X-Min-LSN` for `read_your_writes`; `X-Session` for `monotonic` | 200 product JSON with `X-Read-Source` (`cache`, `primary`, `replica-<i>`) and `X-LSN`; 404 `unknown_product` (also from a replica that does not have a new product yet) |
| `PUT /products/{id}` | `{"price_cents", "name"?, "stock"?}`: a field left out keeps its value; a new product needs `stock`, and its name is its id if none is sent (at most 200 characters) | 200 `{"product", "lsn"}`, `X-LSN` |
| `POST /orders` | `{"items": [{"product_id", "qty"}, ...]}` (1 to 50 items, qty 1 to 1,000) | 201 `{"order_id", "items", "lsn", "lock_wait_ms"}`; 409 `out_of_stock` with the product; 404 `unknown_product`; 400 malformed. Not idempotent: an order sent again is a second order |
| `GET /plan?rps=<n>` | n from 1 to 10,000,000 | 200 `{"rps", "choice", "reasons", "vertical", "horizontal"}`; choice is `vertical`, `horizontal` or `shard the database` |
| `GET /health` | | 200 `{"status": "ok"}` |
| `GET /metrics` | | Prometheus text format 0.0.4 |

`stock` in a `PUT` is an absolute count that overwrites what orders have taken since it was read, so send it for a new product or a recount, never with a price change.

Errors are JSON with an `error`, and a `message` or the `product_id` where there is more to say: 404 for an unknown path, 405 for a method a route does not have, 501 for a method that HTTP does not know. A request has 10 s to arrive (408 if its body does not), and a connection that stays silent that long is closed. A `POST` or `PUT` needs a `Content-Length` (411 without one or with a chunked body) of at most 64 KB (413). When the body cannot be read safely, which includes a length that is no number (400) and a malformed header line, because it can hide a length (400), and after a 501, the server closes the connection after its answer. An unexpected exception is a logged 500.

Every response carries `X-Request-ID`. Product ids and request ids are 1 to 64 letters, digits, `.`, `_` or `-`.

## How to run

Run every target from this folder (`system-design/scalability/vertical-vs-horizontal/`); nothing outside it is needed. Python 3.12 or newer (standard library only), `pytest` for the tests.

```bash
make test         # unit + integration + regression (about 25 s)
make golden       # regenerate tests/regression/golden/*.json (deterministic: a rerun changes nothing)
make run          # one catalogue replica on http://127.0.0.1:18131 (products p0000 to p0999, stock 1,000 each)
make run-all      # the five examples, then a smoke check against a real server on port 18131
make load-test    # the simulated core curves, ramps and crashes, then two real HTTP runs (about 13 s)
```

With `make run` in one terminal:

```bash
# a strong read from the primary
curl -i 'http://127.0.0.1:18131/products/p0001?consistency=primary'
# HTTP/1.1 200 OK
# X-Read-Source: primary
# X-LSN: 2
# {"id":"p0001","name":"product 1","price_cents":1001,"stock":1000}

# an order for two products, all or nothing
curl -i -X POST http://127.0.0.1:18131/orders -H 'Content-Type: application/json' -H 'X-Request-ID: order-1' \
  -d '{"items":[{"product_id":"p0001","qty":3},{"product_id":"p0002","qty":1}]}'
# HTTP/1.1 201 Created
# X-Request-ID: order-1
# X-LSN: 1001
# {"items":[{"product_id":"p0001","qty":3},{"product_id":"p0002","qty":1}],"lock_wait_ms":0.0,"lsn":1001,"order_id":"ord-0001001"}

# right after: an eventual read from a replica that has not applied the order (stale). Replica 0 is only 50 ms
# behind, so paste the order and the next two commands together; typed one by one, both reads show stock 997
curl -i http://127.0.0.1:18131/products/p0001
# HTTP/1.1 200 OK
# X-Read-Source: replica-0
# X-LSN: 2
# {"id":"p0001","name":"product 1","price_cents":1001,"stock":1000}

# the same read with the order's LSN: no replica has it yet, so the primary answers
curl -i 'http://127.0.0.1:18131/products/p0001?consistency=read_your_writes' -H 'X-Min-LSN: 1001'
# HTTP/1.1 200 OK
# X-Read-Source: primary
# X-LSN: 1001
# {"id":"p0001","name":"product 1","price_cents":1001,"stock":997}

# the decision guide for 40,000 requests/s
curl -s 'http://127.0.0.1:18131/plan?rps=40000'
# {"choice":"horizontal", "reasons":["N+1 small boxes lose 1/(N+1) of capacity ..."],
#  "vertical":{"app":"2 x hm.32xlarge (active + standby)","usd_per_month":21716.04,...},
#  "horizontal":{"app":"17 + 1 x gp.xlarge","usd_per_month":5351.08,...}}

curl -s http://127.0.0.1:18131/metrics | grep -E '^catalog_(orders_total|reads_total|stale|units)'
# catalog_orders_total{result="placed"} 1
# catalog_reads_total{source="primary"} 2
# catalog_reads_total{source="replica"} 1
# catalog_stale_reads_total{source="replica"} 1
# catalog_units_sold_total 4
```

`make run-all` does the same against a fresh server: it places an order for 3 units of `p0001`, reads the product back with the order's LSN (`read_your_writes`) and requires stock 997, requires `/plan?rps=40000` to answer `horizontal` and `/metrics` to show `catalog_orders_total{result="placed"} 1`, then stops the server. It refuses to start if something already answers on port 18131.

## Tests

```
tests/
  unit/         USL fits, the core model, catalog and locks, replicated store, cache, routing, machine/cost/availability, cluster runs, metrics
  integration/  real HTTP server on port 0: API, read policies, orders, bad requests, /plan, request ids, JSON logs, /metrics, a small load run
  regression/   golden files for the six scenarios, and named bug regressions
```

- **Unit** (`make test-unit`): the USL and Amdahl fits recover known parameters and reject bad input; the simulated box has a retrograde region with one lock and none with stripes; orders are all or nothing and never oversell from many threads; conditional writes; versions every replica has passed are forgotten; replicas show a write only after their lag; read-your-writes and monotonic reads; failover loses unapplied writes; LRU and TTL; consistent hashing moves about 20% from 4 to 5 nodes and only to the new node; slots move 204 of 1,024; cost plans, N + 1 headroom, availability arithmetic; small deterministic cluster runs (overload, crashes with and without retries).
- **Integration** (`make test-integration`): put, read from primary, replica and cache; a stale read right after an order and the LSN token fixing it; sticky sessions; all-or-nothing orders and 409; a price edit that keeps the stock; malformed requests get a 400; raw bytes over a socket (bad or missing lengths, header lines that hide one, chunked bodies, a hidden second request in an unused body, a client that stops sending); `/plan`; request ids echoed or generated and present in the JSON log lines; `/metrics` counting orders, reads by source, stale reads, lock acquisitions and replica lag; a small real load run with 1 and 64 locks.
- **Regression** (`make test-regression`): `test_golden.py` regenerates the six scenarios and compares them with `tests/regression/golden/`; `test_bug_regressions.py` holds one test per bug, named after it: `test_global_lock_around_the_catalogue_makes_more_cores_slower`, `test_amdahl_fit_cannot_show_the_retrograde_region`, `test_routing_must_not_use_pythons_salted_hash`, `test_modulo_routing_moves_most_keys_when_a_node_is_added`, `test_round_robin_cache_hit_rate_falls_as_nodes_are_added`, `test_read_after_write_on_replica_is_stale_without_lsn_token`, `test_multi_product_orders_take_stripes_in_order`, `test_stock_never_negative_under_concurrent_orders`, `test_availability_of_n_plus_one_is_not_the_product_of_availabilities`, `test_cost_of_vertical_includes_the_standby`, `test_n_plus_one_capacity_must_survive_one_node_loss`, `test_cache_entry_must_not_outlive_its_ttl_after_a_write_elsewhere`, `test_two_app_nodes_must_not_oversell_the_same_stock`, `test_many_app_nodes_sell_exactly_the_stock`, `test_price_edit_must_not_bring_sold_units_back`, `test_a_replica_or_a_failover_never_has_half_an_order`, `test_system_clock_must_not_follow_the_wall_clock_back`, `test_write_heavy_capacity_counts_the_cpu_of_the_orders`, `test_the_fit_promises_too_much_beyond_the_measured_cores`, `test_every_replica_has_room_to_apply_every_order` and `test_a_dead_box_sends_no_more_answers`.

Clocks are injected (`FakeClock`), every random choice has a seed, the core and deployment models run on virtual clocks, HTTP tests bind port 0, and no test asserts wall-clock speed. The tests that race real threads, among them the small HTTP load run (which uses the real clock), assert only what must hold in every interleaving.

## Further reading

- Neil J. Gunther, *Guerrilla Capacity Planning* (Springer, 2007): the Universal Scalability Law and how to fit it.
- Baron Schwartz, "Practical Scalability Analysis with the Universal Scalability Law" (VividCortex, 2015).
- Gene Amdahl, "Validity of the single processor approach to achieving large scale computing capabilities" (AFIPS, 1967).
- Martin Kleppmann, *Designing Data-Intensive Applications*: chapter 1 (scalability, describing load), chapter 5 (replication lag, read-your-writes, monotonic reads) and chapter 6 (partitioning and rebalancing).
- David Karger et al., "Consistent Hashing and Random Trees" (STOC, 1997).
- Luiz Andre Barroso, Urs Holzle and Parthasarathy Ranganathan, *The Datacenter as a Computer* (Morgan & Claypool): scale-up against scale-out economics.
- Related lessons: [load balancing](../../load-balancing/) (spreading requests over replicas), [sharding](../../sharding/) (splitting the data), [stateless services](../stateless-services/) (what makes an app node safe to add or remove), [auto-scaling](../auto-scaling/) (adding and removing nodes with the load), [latency percentiles and capacity planning](../latency-percentiles-capacity-planning/) (p99 per hop and sizing), [consistent hashing](../../consistent-hashing/) (the ring used for routing here).
