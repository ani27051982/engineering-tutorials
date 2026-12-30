# System design

Eighty-one system-design lessons, each built as a small, runnable, fully tested
service rather than only a whiteboard sketch: 21 core patterns and case studies
plus seven deeper sections ([Patterns](#patterns), [Caching layers](#caching-layers),
[Databases](#databases), [Architectures](#architectures), [Messaging](#messaging),
[Scalability](#scalability) and [Full systems](#full-systems)) with 60 more lessons.
All of them are written at an advanced level: how the data is partitioned, which
consistency model is chosen and what anomaly the alternative allows, how failures
are detected and handled, what a service exposes at `GET /metrics`, and a load
test that prints real numbers.
Unlike `dsa/` and `designpatterns/`, this section is **not** organised by language: every lesson
lives in one folder and is written in the language that suits it best. The 21 core
lessons sit directly under `system-design/<lesson>/`; the newer ones are grouped as
`system-design/<section>/<lesson>/`.

Every lesson folder has the same shape:

* `README.md`: the problem, requirements, architecture (an image plus Mermaid
  diagrams), the worked examples, real-world examples, trade-offs,
  back-of-the-envelope numbers, failure modes, a "Going deeper: running it at
  scale" part (partitioning, consistency choices, failure handling,
  observability, load test, capacity planning) and how to run the tests.
* `docs/architecture.png|svg`, `docs/algorithms.png|svg` and
  `docs/scaling.png|svg`: rendered diagrams.
* The code, with comments that say *why*, plus unit, integration and regression
  tests behind the same `make` targets as the rest of the repository (see
  [../CONTRIBUTING.md](../CONTRIBUTING.md)), and a `make load-test` target.

## Core patterns and case studies

The first 21 lessons. Each row lists the basic examples first, then what the
"Going deeper" part adds at scale.

| Pattern | Language | Examples inside | Architecture |
|---|---|---|---|
| [Load balancing](load-balancing/README.md) | Go | Round robin; smooth weighted round robin (nginx); least connections; consistent hash / IP hash; power of two choices; plus a reverse proxy with passive health checks. Plus at scale: L4 and L7 tiers, zone-aware routing with spill-over, outlier ejection, per-try timeouts and a retry budget | [<img src="load-balancing/docs/architecture.png" width="280" alt="Load-balancing architecture">](load-balancing/docs/architecture.png) |
| [Rate limiting](rate-limiting/README.md) | Go | Fixed window; sliding window log; sliding window counter; token bucket; leaky bucket; GCRA; plus HTTP middleware with `429` and `Retry-After`. Plus at scale: one limit shared by many gateway nodes (central store, local buckets with sync), hierarchical quotas and fair sharing, fail-open vs fail-closed when the store is down | [<img src="rate-limiting/docs/architecture.png" width="280" alt="Rate-limiting architecture">](rate-limiting/docs/architecture.png) |
| [URL shortener](url-shortener/README.md) | Node.js 22 | Base62 encode/decode; Snowflake ID generator; cache-aside storage with an LRU; HTTP service (`POST /shorten`, `GET /:code`); click analytics. Plus at scale: 8 shards with followers on a hash ring, a key generation service, tiered and negative caches, hot-link replication, clicks through a broker, a load model with load shedding | [<img src="url-shortener/docs/architecture.png" width="280" alt="URL-shortener architecture">](url-shortener/docs/architecture.png) |
| [Unique ID generator](unique-id-generator/README.md) | Rust | Snowflake (time, datacenter, worker, sequence); UUID v4 and v7; ULID (monotonic); Flickr-style ticket servers with segment caching and failover; plus an HTTP ID service. Plus at scale: a fleet in two datacenters leasing worker numbers with fencing, four clock-rollback strategies, ordering under clock skew | [<img src="unique-id-generator/docs/architecture.png" width="280" alt="Unique-ID-generator architecture">](unique-id-generator/docs/architecture.png) |
| [Caching](caching/README.md) | Python 3.12 | LRU; LFU in O(1); TTL with injected clock and jitter; cache-aside vs write-through vs write-back; stampede protection (single-flight). Plus at scale: cache and database consistency races, TinyLFU admission, sizing from hit-ratio curves, a sharded cache losing a node | [<img src="caching/docs/architecture.png" width="280" alt="Caching architecture">](caching/docs/architecture.png) |
| [Sharding](sharding/README.md) | Python 3.12 | Range sharding; hash mod N; consistent hashing with virtual nodes; directory-based; online rebalancing / resharding. Plus at scale: an online split with a slot map, cross-shard queries and transactions, shard-key choice under a celebrity tenant | [<img src="sharding/docs/architecture.png" width="280" alt="Sharding architecture">](sharding/docs/architecture.png) |
| [Consistent hashing](consistent-hashing/README.md) | Go | Hash ring with virtual nodes (load spread vs vnode count); key movement on add/remove vs hash mod N; replication to the next N distinct nodes; bounded-load consistent hashing; rendezvous hashing and jump consistent hash; plus an HTTP router service. Plus at scale: weighted nodes, versioned membership with fencing, streaming data on join and crash, four answers to a hot key, a zone outage | [<img src="consistent-hashing/docs/architecture.png" width="280" alt="Consistent-hashing architecture">](consistent-hashing/docs/architecture.png) |
| [Distributed cache](distributed-cache/README.md) | Go | LRU + TTL store with injected clock; HTTP cache nodes; client-side sharding with consistent hashing; replication factor 2 with failover reads; near cache with version-based invalidation; cache-aside in front of a slow database with hit/miss stats. Plus at scale: gossip failure detection, sync vs async replication, slab memory and calcification, a crash and a join under load | [<img src="distributed-cache/docs/architecture.png" width="280" alt="Distributed-cache architecture">](distributed-cache/docs/architecture.png) |
| [Distributed key-value store](distributed-kv-store/README.md) | Rust | Consistent-hash ring with virtual nodes; N, R and W quorums with a sloppy quorum and hinted handoff; vector clocks and siblings; read repair; Merkle-tree anti-entropy; plus an HTTP front end over a simulated cluster with failure injection. Plus at scale: an LSM storage engine per node (WAL, memtable, SSTables, Bloom filters, compaction), phi accrual failure detection, rebalancing and hot keys | [<img src="distributed-kv-store/docs/architecture.png" width="280" alt="Distributed key-value store architecture">](distributed-kv-store/docs/architecture.png) |
| [Leader election](leader-election/README.md) | Go | Bully algorithm; Raft-style election (terms, RequestVote, randomized timeouts, one vote per term); simulated network with partitions and message loss; leases on a lock service with fencing tokens; plus an HTTP status endpoint per node. Plus at scale: a replicated log with linearizable writes and client sessions, four read modes, PreVote, Multi-Raft leaders rebalanced by load | [<img src="leader-election/docs/architecture.png" width="280" alt="Leader-election architecture">](leader-election/docs/architecture.png) |
| [Message queue](message-queue/README.md) | Java 21 | Partitioned log with offsets and key-based partitioning; consumer groups with range and round-robin assignment and rebalancing; committed offsets and at-least-once redelivery; retention by size and age; SQS-style queue with visibility timeout, receive count and dead-letter queue. Plus at scale: leader and follower replication with the ISR and high watermark, acks and unclean election, an idempotent producer, segment files with an offset index | [<img src="message-queue/docs/architecture.png" width="280" alt="Message-queue architecture">](message-queue/docs/architecture.png) |
| [Event sourcing + CQRS](event-sourcing-cqrs/README.md) | Java 21 | Aggregate and events; append-only event store with optimistic concurrency; rebuild by replay; snapshots every N events; command handler + read-model projection. Plus at scale: partitions by aggregate id with a global sequencer, catch-up subscriptions and idempotent projections, upcasters, projection rebuilds and read-your-writes, a saga across two aggregates | [<img src="event-sourcing-cqrs/docs/architecture.png" width="280" alt="Event sourcing and CQRS architecture">](event-sourcing-cqrs/docs/architecture.png) |
| [Notification service](notification-service/README.md) | Python 3.12 | One API for email, SMS and push with templates; preferences and opt-outs per channel and category; dedup by idempotency key; per-user rate limits and quiet hours (urgent bypasses); priority queue, retries with exponential back-off and a dead letter queue; HTTP API. Plus at scale: per-user order across partitions with leased rebalancing, an exactly-once effect, provider health routing and circuit breakers, a million-user campaign | [<img src="notification-service/docs/architecture.png" width="280" alt="Notification-service architecture">](notification-service/docs/architecture.png) |
| [News feed](news-feed/README.md) | Python 3.12 | Fan-out on write (push); fan-out on read (pull); hybrid that pulls celebrities and pushes everyone else, with work counts; ranking by an integer recency + affinity score; cursor pagination stable while posts arrive; HTTP API. Plus at scale: a sharded timeline cache with safe rebuilds, a tuned celebrity threshold, back-pressure on fan-out, a slow ranking feature store, consistency windows | [<img src="news-feed/docs/architecture.png" width="280" alt="News-feed architecture">](news-feed/docs/architecture.png) |
| [Search autocomplete](search-autocomplete/README.md) | Python 3.12 | Trie with top k cached at every node; query-log aggregation with time decay; ranked prefix suggestions; typo tolerance (one edit on the prefix); trie sharded by prefix ranges with a router; HTTP API. Plus at scale: traffic-balanced shards, an edge cache and hedged requests, client request policies, a trending layer, versioned index builds with rollback | [<img src="search-autocomplete/docs/architecture.png" width="280" alt="Search-autocomplete architecture">](search-autocomplete/docs/architecture.png) |
| [Web crawler](web-crawler/README.md) | Go | URL normalisation and a seen set; robots.txt (Allow, Disallow, wildcards, Crawl-delay); a frontier with per-host politeness; exact and near-duplicate detection (content hash, SimHash); plus a worker-pool crawler with depth and page limits. Plus at scale: one owner per host across nodes, a distributed frontier through joins and crashes, Bloom-filter seen sets, recrawl freshness policies | [<img src="web-crawler/docs/architecture.png" width="280" alt="Web-crawler architecture">](web-crawler/docs/architecture.png) |
| [Chat app](chat-app/README.md) | Node.js 22 | One-to-one and group conversations with per-conversation sequence numbers and idempotent sends; sent / delivered / read receipts; presence from heartbeats; offline inbox sync with a per-device cursor; real-time push over Server-Sent Events. Plus at scale: gateways with a session registry, partitioned storage with replicas, fan-out on write vs on read for big groups, jittered reconnect after a gateway crash | [<img src="chat-app/docs/architecture.png" width="280" alt="Chat-app architecture">](chat-app/docs/architecture.png) |
| [File storage and sync](file-storage/README.md) | Node.js 22 | Fixed-size blocks; content-defined chunking with a rolling hash; SHA-256 block store with de-duplication; versions and delta sync; conflicted copies and viewer / editor sharing; HTTP API. Plus at scale (Google Drive style): sharded metadata with journals, erasure-coded blocks, upload sessions and quotas, a long-poll change notifier, garbage collection | [<img src="file-storage/docs/architecture.png" width="280" alt="File-storage architecture">](file-storage/docs/architecture.png) |
| [Video streaming](video-streaming/README.md) | Node.js 22 | Upload and transcode pipeline with a renditions ladder; fixed-duration segments; HLS master and media playlists; adaptive bitrate from throughput and buffer; CDN edge caches with an origin shield; byte-range requests (`206`, `416`). Plus at scale (YouTube style): resumable upload, a transcode DAG on leased workers, edge, regional and shield tiers with request collapsing, sharded view counters | [<img src="video-streaming/docs/architecture.png" width="280" alt="Video-streaming architecture">](video-streaming/docs/architecture.png) |
| [Ride sharing](ride-sharing/README.md) | Java 21 | Geohash encoding and neighbour cells; driver index with nearest-k search (integer distance); matching with ETA and reservation; trip state machine; surge pricing per cell with an upfront fare. Plus at scale (Uber style): location ingestion partitioned by geo cell, batched dispatch with exactly one driver per trip, durable trips with an outbox, smoothed surge, an ETA fallback, regional failover | [<img src="ride-sharing/docs/architecture.png" width="280" alt="Ride-sharing architecture">](ride-sharing/docs/architecture.png) |
| [Payment system](payment-system/README.md) | Java 21 | Idempotency keys; double-entry ledger in integer minor units; payment state machine with retries and timeouts against a fake PSP; reconciliation against the settlement report; webhook HMAC-SHA256 verification with a timestamp tolerance. Plus at scale: a sharded ledger with hot-merchant sub-accounts, a checkout saga with an outbox, several providers with breakers, a fraud check on a time budget, reconciliation at scale | [<img src="payment-system/docs/architecture.png" width="280" alt="Payment-system architecture">](payment-system/docs/architecture.png) |

Each folder also has a second image, `docs/algorithms.png`, with a worked
example of its key idea, and a third image, `docs/scaling.png`, with the
results of its "Going deeper" part (load test, failures and consistency):

| Pattern | Second image shows | Third image shows |
|---|---|---|
| Load balancing | the smooth weighted round robin table, a consistent-hash ring, least connections vs power of two choices | error rate and p99 of four strategies, retries with and without a budget, outlier ejection, zone-aware spill-over |
| Rate limiting | a token bucket's level over time, and the fixed window's boundary burst vs the sliding log | store calls and p99 of six approaches, local bucket accuracy against node count and sync interval, each fail mode during a store outage |
| URL shortener | a Snowflake ID split into its bit fields, its base62 encoding, and the cache-aside read path | the sharded deployment with its caches, key service and click pipeline, and database reads, p99 and errors for four load-test setups |
| Unique ID generator | a Snowflake ID split into its fields, a sequence overflow and a clock step, the UUID v7 and ULID layouts, ticket-server round trips by segment size, and the segment cache through an outage | worker leases passing through a GC pause with fencing, four clock-rollback strategies, p99 for 1, 4 and 16 nodes, ordering under clock skew |
| Caching | a cache stampede with and without single-flight, LRU vs LFU hit ratios, database load per write policy | hit-ratio curves per policy, database load per policy and size, the spike when a cache node crashes, the stale fill race |
| Sharding | a hash ring gaining a shard (which keys move), and keys moved by hash mod N vs consistent hashing | the online split phases and slot map, p99 per load-test setup, load skew for four shard keys under a celebrity tenant |
| Consistent hashing | a small ring with virtual nodes and a replica walk, load spread against vnode count, keys moved by mod N vs ring vs rendezvous vs jump, and bounded load capping a hot node | p99 and keys moved per scheme through a join and a crash, four answers to a hot key, a zone outage |
| Distributed cache | keys and primaries per node, reads with one and two nodes down, near-cache invalidation over time, and database time saved by cache-aside per cache size | database load and p99 per replication setup, a crash and a join, hit ratio under memory pressure, failover detection and loss |
| Distributed key-value store | a small ring and its preference lists, quorum freshness and availability grids, a vector-clock shopping cart, the Merkle depth trade-off, and three failure stories (hinted handoff, read repair, sloppy quorum) | the LSM storage engine and compaction costs, phi accrual against timeouts, stale reads for ONE, QUORUM and ALL, the load test, keys streamed on join and leave |
| Leader election | the first Raft election on a tick timeline, election time against timeout spread and message loss, a paused lease holder with and without fencing, and leaders during a partition | commit p99 and messages per commit for 3, 5 and 7 nodes, the four read modes, PreVote on rejoin, Multi-Raft rebalancing |
| Message queue | range vs round-robin assignment and a rebalance timeline, at-least-once redelivery after a crash, retention by size and by age | replicated logs losing or keeping writes per acks setting, unclean election, min.insync.replicas, the load-test table |
| Event sourcing + CQRS | replay from a snapshot, golden snapshot costs, and an optimistic-concurrency conflict | partitions with a global sequencer, streams moved when a partition is added, a transfer saga, the load test and projection lag |
| Notification service | retry timelines with exponential back-off into the dead letter queue, queue order by priority and due time, and one day of sends, opt-outs, rate limits and quiet hours for three users | OTP p99 for four designs during a campaign and an SMS outage, breakers, what breaks without each exactly-once piece, campaign time per partitions and workers |
| News feed | cache writes and timelines read for push, pull and hybrid, a sweep of the hybrid's celebrity threshold, one reader's posts ranked by recency + affinity, and cursor vs offset paging while new posts arrive | push, pull and hybrid at scale, the threshold cost curve, back-pressure, a slow feature store, consistency windows |
| Search autocomplete | a small trie's top-k caches before and after a score drops, cached lookup vs subtree scan, a trend rising and fading under time decay, one-edit typo search, and keystroke load for equal-letter vs balanced shards | p99 with and without the edge cache and hedging, requests per client policy, shard layouts, trending delay, index versions with a rollback |
| Web crawler | a politeness timeline for three hosts with different crawl delays, URL normalisation, and SimHash fingerprints of a page, its copy, its print version and an unrelated page | the load test for 1, 4 and 16 nodes, a join and a crash over 10 minutes, the distributed frontier, Bloom filter false positives, recrawl freshness |
| Chat app | per-conversation ordering with a retried send, the receipt grid of a group message, presence from heartbeats, and two devices' inbox cursors | the scaled chat backbone with a crashed gateway, and reconnect peak, delivery p99 and inbox writes for four load-test setups |
| File storage and sync | fixed-size vs content-defined blocks after an insert, bytes uploaded per edit, delta sync between two devices, de-duplicated storage, and a conflicted copy | the Drive-scale deployment, erasure coding, capacity numbers, and journal reads, metadata load, shedding and sync p99 per load-test setup |
| Video streaming | the renditions ladder, a media playlist's segments, an adaptive-bitrate session over a network trace vs fixed renditions, origin load with and without a shield, and Range answers | the YouTube-style deployment, transcode p99, origin fetches for a viral video, view counter load, capacity at scale |
| Ride sharing | how a geohash is built, a nearest-k search next to a cell edge drawn to scale, and the matching and surge timelines | geo-partitioned pings, greedy vs batched dispatch, trip hand-off to payments, smoothed surge, ETA fallback, regional failover, the load test |
| Payment system | one idempotency key's life, the ledger of one payment, every retry script on the clock, a day of reconciliation, the webhook checks | the sharded ledger and hot merchant, the checkout saga, provider routing with a breaker, reconciliation by break kind, the load test |

## [Patterns](patterns/README.md)

Ten resilience and integration patterns used between services, each run under faults
and load.

| Lesson | Language | Examples inside | Architecture |
|---|---|---|---|
| [Saga](patterns/saga/README.md) | Java 21 | Order saga (reserve, charge, ship) by orchestration and choreography over a faulty bus; durable fenced saga log; partitioned orchestrators with leases and rebalancing; crash, zombie, isolation (lost update, dirty read) and retry-storm examples; 2,000 sagas/s simulation | [<img src="patterns/saga/docs/architecture.png" width="280" alt="Saga architecture">](patterns/saga/docs/architecture.png) |
| [Transactional outbox](patterns/transactional-outbox/README.md) | Java 21 | Dual write vs outbox at each crash point; polling relays with SKIP LOCKED, leases and takeover; log tailing (CDC) in commit order; partitions with rebalancing, a hot key and cleanup; broker down with back-pressure, poison message to the DLQ, duplicate and reordered delivery absorbed by an inbox | [<img src="patterns/transactional-outbox/docs/architecture.png" width="280" alt="Transactional-outbox architecture">](patterns/transactional-outbox/docs/architecture.png) |
| [Circuit breaker](patterns/circuit-breaker/README.md) | Go | State machine trace, count vs time window, per-endpoint vs per-host, fallbacks with stale read, shared vs local breakers, outlier ejection; outage simulation at 1, 10 and 100 instances, retry budget, open duration | [<img src="patterns/circuit-breaker/docs/architecture.png" width="280" alt="Circuit-breaker architecture">](patterns/circuit-breaker/docs/architecture.png) |
| [Retry with backoff](patterns/retry-backoff/README.md) | Go | Backoff policies and jitter, retryable errors and deadlines, 27x retry amplification and fixes, thundering herd, hedged requests, 10 s outage simulation; per-shard retry budgets, idempotency and lost updates | [<img src="patterns/retry-backoff/docs/architecture.png" width="280" alt="Retry-with-backoff architecture">](patterns/retry-backoff/docs/architecture.png) |
| [Bulkhead](patterns/bulkhead/README.md) | Rust | Semaphore and thread-pool bulkheads, per-tenant cap, Little's law and Erlang B sizing, fixed vs AIMD vs gradient limits, cells and shuffle shards (overlap math), slow-dependency and noisy-tenant simulation | [<img src="patterns/bulkhead/docs/architecture.png" width="280" alt="Bulkhead architecture">](patterns/bulkhead/docs/architecture.png) |
| [Idempotency keys](patterns/idempotency-keys/README.md) | Python 3.12 | Key lifecycle (byte-identical replay, 422 on reuse, TTL expiry), concurrent duplicates (409 or wait), a crash before every phase with recovery points, fencing and a downstream key, key placement and rebalance, consumer dedupe window vs conditional update, load simulation with and without keys | [<img src="patterns/idempotency-keys/docs/architecture.png" width="280" alt="Idempotency-keys architecture">](patterns/idempotency-keys/docs/architecture.png) |
| [API gateway](patterns/api-gateway/README.md) | Go | Route lookup by host and longest prefix with versioned routes and hot reload, HMAC tokens with key rotation, per-client token bucket across 4 instances (local, synced, central), retries, timeouts and the breaker, GET cache, aggregation with partial results | [<img src="patterns/api-gateway/docs/architecture.png" width="280" alt="API-gateway architecture">](patterns/api-gateway/docs/architecture.png) |
| [Backend for frontend](patterns/backend-for-frontend/README.md) | Node.js 22 | Mobile and web BFFs over four services; per-call deadlines, budget and partial responses; singleflight, DataLoader batching, caches; read-your-writes tokens; contract tests; shared library vs shared service; load test vs direct calls and a generic gateway | [<img src="patterns/backend-for-frontend/docs/architecture.png" width="280" alt="Backend-for-frontend architecture">](patterns/backend-for-frontend/docs/architecture.png) |
| [Sidecar](patterns/sidecar/README.md) | Rust | Signed identity header and staged key rotation, xDS-like config push with ACK/NACK and last good config, retries with a budget, timeouts and outlier ejection, traceparent access logs, startup and shutdown ordering, sidecar vs node proxy cost on 1,000 pods | [<img src="patterns/sidecar/docs/architecture.png" width="280" alt="Sidecar architecture">](patterns/sidecar/docs/architecture.png) |
| [Strangler fig](patterns/strangler-fig/README.md) | Node.js 22 | Sticky user-hash routing with tenant pins and instant rollback; shadow diff that ignores noise and catches the double-charge bug; backfill, CDC, dual writes and checksums with repair; anti-corruption layer; read-only vs zero-downtime cutover; staged rollout with burn-rate rollback | [<img src="patterns/strangler-fig/docs/architecture.png" width="280" alt="Strangler-fig architecture">](patterns/strangler-fig/docs/architecture.png) |

| Lesson | Second image shows |
|---|---|
| Saga | the orchestration state machine with the pivot, choreography events, faults per step and isolation countermeasures |
| Transactional outbox | dual write vs outbox, the polling relay timeline, the CDC log, inbox decisions |
| Circuit breaker | the state machine with a traced run, count vs time windows, the fallback table, shared vs local vs outlier protection |
| Retry with backoff | backoff delays per policy, a thundering herd with and without jitter, retryable failures, a deadline timeline, hedging and p99 |
| Bulkhead | a semaphore trace, Erlang B vs simulation, limiters over time, shuffle-shard overlap and blast radius |
| Idempotency keys | a crash before every step and who finishes it, duplicates under reject and wait, consumer double effects |
| API gateway | route lookups, the key rotation timeline, local vs synced vs central limits, the breaker timeline, cache and aggregation |
| Backend for frontend | bytes and round trips per client, deadlines and partial responses, coalescing and batching savings |
| Sidecar | identity checks and key rotation, config pushes and fan-out bytes, the outbound path with retries and ejection, start and stop ordering |
| Strangler fig | users kept on the new system as the canary grows, shadow mismatch rates, backfill racing live updates, CDC replay, cutover windows |

## [Caching layers](caching-layers/README.md)

Ten lessons on the cache tiers in front of a database: the edge, the write policy,
several levels in one request path, stampedes, hot keys, invalidation from the change log,
cached query results, caches across regions, a consistency checker and cost-aware eviction.

| Lesson | Language | Examples inside | Architecture |
|---|---|---|---|
| [CDN and edge cache](caching-layers/cdn-edge-cache/README.md) | Node.js 22 | HTTP caching rules and one article's life, cache keys and a byte LRU, a flash crowd with shields and collapsing, purge propagation and versioned deploys, edge functions (geo, A/B, signed URLs, cache poisoning), a hash ring and hot keys inside a PoP | [<img src="caching-layers/cdn-edge-cache/docs/architecture.png" width="280" alt="CDN edge-cache architecture">](caching-layers/cdn-edge-cache/docs/architecture.png) |
| [Write policies](caching-layers/write-policies/README.md) | Java 21 | Cache-aside (plain, versioned and with leases), read-through and write-around, write-through, write-back (with a WAL and with a replica), refresh-ahead; races, crash loss, partial failures, consistent hashing, load simulation | [<img src="caching-layers/write-policies/docs/architecture.png" width="280" alt="Cache write-policies architecture">](caching-layers/write-policies/docs/architecture.png) |
| [Multi-level cache](caching-layers/multi-level-cache/README.md) | Rust | Read path through L1, L2 and the database; invalidation windows with a lost message bounded by the TTL; version races; LRU vs SLRU vs W-TinyLFU admission; Mattson hit-ratio sizing; TTL jitter and negative caching; L2 node failure with coalescing and replicas | [<img src="caching-layers/multi-level-cache/docs/architecture.png" width="280" alt="Multi-level cache architecture">](caching-layers/multi-level-cache/docs/architecture.png) |
| [Stampede protection](caching-layers/stampede-protection/README.md) | Go | A stampede reproduced in 5 modes; a lease with crashed and paused holders and fencing; stale-while-revalidate and stale-if-error; XFetch beta; TTL jitter and hot keys; cold-cluster warm-up; 100 instances at 20,000 req/s simulation | [<img src="caching-layers/stampede-protection/docs/architecture.png" width="280" alt="Stampede-protection architecture">](caching-layers/stampede-protection/docs/architecture.png) |
| [Hot keys](caching-layers/hot-keys/README.md) | Python 3.12 | Count-Min + Space-Saving detection; vnodes, bounded load and key copies against one celebrity key; adaptive re-splitting with hysteresis; freshness cost of near cache, copies and replicas; sharded like counters; rate limit per (client, key); 16-node load test | [<img src="caching-layers/hot-keys/docs/architecture.png" width="280" alt="Hot-keys architecture">](caching-layers/hot-keys/docs/architecture.png) |
| [Change-log invalidation](caching-layers/change-log-invalidation/README.md) | Java 21 | App deletes vs log deletes with a crash at every step; batching per cache node against delay; downtime, replay and when to save the log position; slow fills, reordered and repeated deletes with versioned tombstones and a floor; a dead cache node with bounded hints, flush and a gate; 2,000 random fault histories; load simulation | [<img src="caching-layers/change-log-invalidation/docs/architecture.png" width="280" alt="Change-log invalidation architecture">](caching-layers/change-log-invalidation/docs/architecture.png) |
| [Query-result caching](caching-layers/query-result-caching/README.md) | Node.js 22 | Row tags and the missing-row bug; range tags with page boundaries, matched on the old and new row; group versions and their hit-ratio cost; counts and top-N updated in place with a requery fallback; an old read stored after its invalidation; a write burst with coalesced, capped rebuilds; index vs scan matching; every answer checked by an oracle | [<img src="caching-layers/query-result-caching/docs/architecture.png" width="280" alt="Query-result caching architecture">](caching-layers/query-result-caching/docs/architecture.png) |
| [Cross-region cache](caching-layers/cross-region-cache/README.md) | Go | The stale refill after a remote write; a delete before, or with, the row change; remote markers with two writers on one key; freshness tokens that follow a user to another region; warming a cold region with a hold-off or versions; replication-lag sweep, a lost marker node and a region cut off | [<img src="caching-layers/cross-region-cache/docs/architecture.png" width="280" alt="Cross-region cache architecture">](caching-layers/cross-region-cache/docs/architecture.png) |
| [Cache consistency checker](caching-layers/cache-consistency-checker/README.md) | Python 3.12 | Client-side checks driven by the change stream; late against lost at 1, 5 and 10 minutes; database reads only at a reporting age; five planted bugs with nines at each age; a trace of the risky window that names the cause; sampling rates; a blind checker that reports "unknown" | [<img src="caching-layers/cache-consistency-checker/docs/architecture.png" width="280" alt="Cache consistency checker architecture">](caching-layers/cache-consistency-checker/docs/architecture.png) |
| [Cost-aware eviction](caching-layers/cost-aware-eviction/README.md) | Rust | LRU, SIEVE and S3-FIFO step by step; items read only once; the same hit ratio with half the database time; GDSF with cost, size and the inflation value; a simulated flash tier with admission rules and a daily write budget; a scan that flushes LRU and one that defeats SIEVE | [<img src="caching-layers/cost-aware-eviction/docs/architecture.png" width="280" alt="Cost-aware eviction architecture">](caching-layers/cost-aware-eviction/docs/architecture.png) |

| Lesson | Second image shows |
|---|---|
| CDN and edge cache | a freshness timeline, flash-crowd origin requests per tier setup, key normalisation, stale reads per purge strategy |
| Write policies | the cache-aside race and its fixes, write-back coalescing, eviction, ordering and back-pressure, crash durability |
| Multi-level cache | invalidation windows and races, the admission comparison, hit-ratio curves with the chosen sizes |
| Stampede protection | the stampede per mode, the lease and fencing trace, the stale-while-revalidate timeline, XFetch probability and jitter |
| Hot keys | detection, partitioning one hot key, re-splitting, freshness cost per mitigation |
| Change-log invalidation | stale keys after a crash at every step, the version rule against late fills and reordered deletes, downtime and replay, a cache node that comes back |
| Query-result caching | the row that row tags miss and the price range that catches it, which results each write clears, the store race and its fixes, in-place updates with the fallback, group versions against range tags |
| Cross-region cache | how long a stale refill lasts with three kinds of delete, four orders of delete and row, a marker's life with two writers, a token that follows its user, what each warm-up hold-off lets through |
| Cache consistency checker | the verdict for each answer and four replicas over ten minutes, database reads per checking method, five planted bugs with nines at each age, one stale fill traced line by line |
| Cost-aware eviction | the same read with three different victims, the cache share held by one-hit items, hit ratio against database time saved, GDSF with and without the inflation value |

## [Databases](databases/README.md)

Five lessons on how databases replicate, index, trade consistency for availability,
and which data model fits which access pattern.

| Lesson | Language | Examples inside | Architecture |
|---|---|---|---|
| [Replication and read replicas](databases/replication-read-replicas/README.md) | Go | Commit modes and crash durability, read-your-writes and monotonic reads by routing policy, a partitioned primary with and without fencing, WAL vs snapshot catch-up, cascading cross-region replicas, shards of replication groups | [<img src="databases/replication-read-replicas/docs/architecture.png" width="280" alt="Replication and read-replicas architecture">](databases/replication-read-replicas/docs/architecture.png) |
| [SQL vs NoSQL](databases/sql-vs-nosql/README.md) | Python 3.12 | One shop in sqlite3 SQL, a document store, a DynamoDB-style single table with lagging GSIs and a property graph; round trips per access pattern; ACID vs single-document vs eventual GSI vs conditional writes; sharded SQL scatter-gather and a 2PC crash; hot partitions; schema changes; 1, 4 and 16-node simulation | [<img src="databases/sql-vs-nosql/docs/architecture.png" width="280" alt="SQL vs NoSQL architecture">](databases/sql-vs-nosql/docs/architecture.png) |
| [CAP and consistency levels](databases/cap-consistency-levels/README.md) | Rust | Quorum math (R+W>N), a linearizability checker on QUORUM with and without read repair, session tokens, CP vs AP (LWW, vector clocks, CRDTs, clock skew), sloppy quorum and hinted handoff, Merkle anti-entropy | [<img src="databases/cap-consistency-levels/docs/architecture.png" width="280" alt="CAP and consistency-levels architecture">](databases/cap-consistency-levels/docs/architecture.png) |
| [Indexing at scale](databases/indexing-at-scale/README.md) | Java 21 | B+ tree vs LSM tree (amplification, splits, Bloom filters, compaction), composite column order, covering and partial indexes, a cost-based planner, index write cost, online vs blocking builds, local vs global secondary indexes on 16 shards, hot index pages | [<img src="databases/indexing-at-scale/docs/architecture.png" width="280" alt="Indexing-at-scale architecture">](databases/indexing-at-scale/docs/architecture.png) |
| [Time-series and search stores](databases/time-series-and-search/README.md) | Python 3.12 | Gorilla compression, cardinality explosion and series limits, an out-of-order window, rollups and retention tiers, TSDB sharding, near-real-time refresh and segment merges, tombstones, local IDF vs DFS, per-shard top k | [<img src="databases/time-series-and-search/docs/architecture.png" width="280" alt="Time-series and search stores architecture">](databases/time-series-and-search/docs/architecture.png) |

| Lesson | Second image shows |
|---|---|
| Replication and read replicas | commit latency per mode, read anomalies per policy, the fencing table, catch-up and cascading bytes |
| SQL vs NoSQL | round trips and items read per access pattern and model, consistency anomalies, schema change cost |
| CAP and consistency levels | R+W>N overlap, linearizability timelines, CP and AP conflict handling, session anomalies |
| Indexing at scale | B+ tree vs LSM amplification, index page counts, the planner's selectivity crossover, index write cost and builds |
| Time-series and search stores | bytes per sample, head memory as labels grow, refresh every 1 s vs 30 s, IDF skew fixed by DFS |

## [Architectures](architectures/README.md)

Five ways to shape a whole system, each built so the trade-offs show up as numbers
rather than opinions.

| Lesson | Language | Examples inside | Architecture |
|---|---|---|---|
| [Event-driven](architectures/event-driven/README.md) | Node.js 22 | One order's flow rebuilt from logs; thin events vs event-carried state during an outage; a schema registry and upcasters; partition skew, rebalances, version-checked views, dedupe, DLQ; read-your-own-write on a lagging view; choreography vs orchestration | [<img src="architectures/event-driven/docs/architecture.png" width="280" alt="Event-driven architecture">](architectures/event-driven/docs/architecture.png) |
| [Microservices vs modular monolith](architectures/microservices-vs-modular-monolith/README.md) | Java 21 | The same order domain built twice: a modular monolith with an enforced boundary checker and one ACID checkout, and microservices with a registry, retries, tracing and a saga; hops, failure modes, consistency, deploy and ownership cost; strangler extraction; Black Friday simulation | [<img src="architectures/microservices-vs-modular-monolith/docs/architecture.png" width="280" alt="Microservices vs modular monolith architecture">](architectures/microservices-vs-modular-monolith/docs/architecture.png) |
| [Hexagonal architecture](architectures/hexagonal/README.md) | Python 3.12 | A ports-and-adapters bank: one core driven by HTTP and a CLI, 5 swappable store adapters under one contract suite, versions vs lost update, idempotent commands, an outbox, an anti-corruption layer in front of a legacy switch with a breaker, sharding with a live rebalance | [<img src="architectures/hexagonal/docs/architecture.png" width="280" alt="Hexagonal architecture">](architectures/hexagonal/docs/architecture.png) |
| [Serverless](architectures/serverless/README.md) | Node.js 22 | Cold vs warm starts and scale to zero, concurrency limits and 429s with reserved and provisioned concurrency, async retries and a DLQ, the double-charge bug fixed with idempotency, a DB proxy vs a pool per instance, orchestrator fan-out, ordered queue lanes, cost break-even vs a container fleet | [<img src="architectures/serverless/docs/architecture.png" width="280" alt="Serverless architecture">](architectures/serverless/docs/architecture.png) |
| [Multi-region active-active](architectures/multi-region-active-active/README.md) | Rust | Geo routing and failover, LWW on HLC vs CRDTs vs home regions, globally unique usernames, session tokens, evacuation and failback with RPO and RTO, Merkle anti-entropy, N+1 capacity | [<img src="architectures/multi-region-active-active/docs/architecture.png" width="280" alt="Multi-region active-active architecture">](architectures/multi-region-active-active/docs/architecture.png) |

| Lesson | Second image shows |
|---|---|
| Event-driven | the causation tree, thin vs fat events, schema compatibility, ordering and dedupe, read-your-own-write |
| Microservices vs modular monolith | one checkout step by step in each, latency, commits per database, failure blast radius |
| Hexagonal architecture | optimistic versions, idempotency steps, the outbox and cross-shard commit, the anti-corruption layer's timeout and breaker timeline |
| Serverless | cold vs warm timeline, limits and 429s, the retry timeline and double-charge matrix, database connections, lane rebalancing, fan-out |
| Multi-region active-active | conflict strategies compared, read-your-writes with and without a token, username modes, replication lag and Merkle repair |

## [Messaging](messaging/README.md)

Five lessons on brokers and delivery guarantees: how Kafka and RabbitMQ route and
replicate, what exactly-once really means, and what to do with failures and overload.

| Lesson | Language | Examples inside | Architecture |
|---|---|---|---|
| [Kafka partitions and consumer groups](messaging/kafka-partitions-consumer-groups/README.md) | Java 21 | A segmented log with retention and compaction, acks and the ISR through failover, unclean election loss, batching and linger, retries reordering a key fixed by idempotent sequences, range, round-robin and cooperative-sticky assignors, rebalance pauses, commit timing, lag, hot key salting, adding partitions | [<img src="messaging/kafka-partitions-consumer-groups/docs/architecture.png" width="280" alt="Kafka partitions and consumer-groups architecture">](messaging/kafka-partitions-consumer-groups/docs/architecture.png) |
| [RabbitMQ routing](messaging/rabbitmq-routing/README.md) | Python 3.12 | Direct, topic, fanout and headers exchanges with a trie topic matcher, an alternate exchange, a DLX retry loop with x-death, a crash matrix of durable, persistent and confirms, quorum vs mirrored failover, consistent-hash ordering and rebalance, prefetch and memory-alarm back-pressure | [<img src="messaging/rabbitmq-routing/docs/architecture.png" width="280" alt="RabbitMQ routing architecture">](messaging/rabbitmq-routing/docs/architecture.png) |
| [Exactly-once processing](messaging/exactly-once/README.md) | Rust | Why exactly-once delivery is impossible, an idempotent producer and zombie fencing, transactional read-process-write, inbox dedupe, idempotency keys for card charges, dedupe state on rebalance, 9 strategies under one fault schedule | [<img src="messaging/exactly-once/docs/architecture.png" width="280" alt="Exactly-once processing architecture">](messaging/exactly-once/docs/architecture.png) |
| [Dead-letter queues](messaging/dead-letter-queues/README.md) | Node.js 22 | Poison vs transient vs business failures, visibility timeout and max receive count, head-of-line blocking vs retry topics with a parking lot, backoff and jitter, the DLQ envelope, rate-limited redrive with dedupe, a DLQ storm breaker, capacity at 1x, 10x and 100x | [<img src="messaging/dead-letter-queues/docs/architecture.png" width="280" alt="Dead-letter queues architecture">](messaging/dead-letter-queues/docs/architecture.png) |
| [Back-pressure](messaging/back-pressure/README.md) | Go | No back-pressure and Little's law, block vs drop policies, spill to disk, credits and HTTP/2 windows, AIMD and 429, Vegas and gradient concurrency limits, tenant fairness, broker partition pause | [<img src="messaging/back-pressure/docs/architecture.png" width="280" alt="Back-pressure architecture">](messaging/back-pressure/docs/architecture.png) |

| Lesson | Second image shows |
|---|---|
| Kafka partitions and consumer groups | log segments and compaction, acks through failover, retries vs idempotence, rebalancing and commit timing |
| RabbitMQ routing | trie matching, a message's lifecycle and the DLX retry loop, quorum vs mirrored queues under one failure sequence, ordering and consistent hashing |
| Exactly-once processing | the impossibility check, producer sequences and fencing, transaction logs with commit and abort markers, inbox and card-key dedupe |
| Dead-letter queues | classify and route, head-of-line blocking and per-key order, jitter peaks, redrive at three rates |
| Back-pressure | Little's law and the crash, a burst under each policy, credits and windows, the AIMD sawtooth and Vegas steps |

## [Scalability](scalability/README.md)

Fourteen lessons on growing a service: scaling up or out, keeping servers stateless,
pooling, partitioning, measuring the tail, staying up when load is too high,
splitting the product into cells, serving on while the admin system is down, and
deciding which customers share a server.

| Lesson | Language | Examples inside | Architecture |
|---|---|---|---|
| [Vertical vs horizontal scaling](scalability/vertical-vs-horizontal/README.md) | Python 3.12 | Cores 1 to 32 with a global lock vs striped locks and USL and Amdahl fits; cache hit rate per node (round robin vs hash routing) and the moving database bottleneck; a 4 to 5 node rebalance; stale reads with replicas; cost at 4 loads with the price cliff and availability nines | [<img src="scalability/vertical-vs-horizontal/docs/architecture.png" width="280" alt="Vertical vs horizontal scaling architecture">](scalability/vertical-vs-horizontal/docs/architecture.png) |
| [Stateless services](scalability/stateless-services/README.md) | Node.js 22 | A 9-step walk from stateful to stateless (sessions, cart, rate limit, uploads, cron with fencing, pub/sub, cache, config), a session store vs signed tokens with rotation and a deny list, read-your-writes on a lagging replica, store sharding and hot keys, graceful shutdown and draining, a fleet load test from 2 to 8 to 3 instances | [<img src="scalability/stateless-services/docs/architecture.png" width="280" alt="Stateless-services architecture">](scalability/stateless-services/docs/architecture.png) |
| [Sticky sessions](scalability/sticky-sessions/README.md) | Go | A real reverse proxy with source IP, HMAC cookie, consistent hashing and bounded-load affinity; NAT skew; crash failover by replication mode; draining with long-lived connections; rebalancing on node add; cache warmth | [<img src="scalability/sticky-sessions/docs/architecture.png" width="280" alt="Sticky-sessions architecture">](scalability/sticky-sessions/docs/architecture.png) |
| [Auto-scaling](scalability/auto-scaling/README.md) | Python 3.12 | Threshold, step and target-tracking (HPA formula) policies; CPU vs in flight, backlog, req/s and latency; stabilisation windows and flapping; predictive and scheduled scaling; safe scale-in with draining; a launch breaker; a partitioned consumer group; a live service that scales up and back down under a real load test | [<img src="scalability/auto-scaling/docs/architecture.png" width="280" alt="Auto-scaling architecture">](scalability/auto-scaling/docs/architecture.png) |
| [Partitioning and rebalancing](scalability/partitioning-rebalancing/README.md) | Rust | 8 placement schemes compared, range splits and merges, a fenced online move and the lost-write bug, triggers (join, failure, drain, hot spot), local vs global indexes, a celebrity key split, throttled vs unthrottled rebalance load test | [<img src="scalability/partitioning-rebalancing/docs/architecture.png" width="280" alt="Partitioning and rebalancing architecture">](scalability/partitioning-rebalancing/docs/architecture.png) |
| [Connection pooling](scalability/connection-pooling/README.md) | Java 21 | A pool built from scratch: sizing by formula, Little's law and a measured sweep; acquire timeout; FIFO vs LIFO; leak detection, lifetime jitter, validation; 50 instances vs max_connections and a transaction pooler; bulkhead pools; a failover reconnect storm; per-shard and per-replica pools | [<img src="scalability/connection-pooling/docs/architecture.png" width="280" alt="Connection-pooling architecture">](scalability/connection-pooling/docs/architecture.png) |
| [Latency percentiles and capacity planning](scalability/latency-percentiles-capacity-planning/README.md) | Python 3.12 | Averages vs percentiles; an HDR-style histogram vs exact, DDSketch and Prometheus buckets; merging vs averaging across hosts; coordinated omission; tail at scale with hedged requests; M/M/c, Little's law and USL; a forecast to an instance count; SLO burn-rate alerts | [<img src="scalability/latency-percentiles-capacity-planning/docs/architecture.png" width="280" alt="Latency percentiles and capacity planning architecture">](scalability/latency-percentiles-capacity-planning/docs/architecture.png) |
| [Load shedding](scalability/load-shedding/README.md) | Go | Congestive collapse at 2x; admission by class, budgets, deadlines, CoDel and adaptive LIFO; a client adaptive throttle and retry budget; tenant and cost shedding; health vs readiness; shedding before side effects; results at 1.5x, 2x and 5x | [<img src="scalability/load-shedding/docs/architecture.png" width="280" alt="Load-shedding architecture">](scalability/load-shedding/docs/architecture.png) |
| [Graceful degradation](scalability/graceful-degradation/README.md) | Java 21 | A product page with 8 dependencies: a fallback per dependency, a deadline budget, breakers, brownout levels with hysteresis, the expensive-fallback trap, stale price and oversell checks, per-region scope, a chaos load test | [<img src="scalability/graceful-degradation/docs/architecture.png" width="280" alt="Graceful-degradation architecture">](scalability/graceful-degradation/docs/architecture.png) |
| [Cell-based architecture](scalability/cell-based-architecture/README.md) | Go | One request through the router; the blast radius of a crashing request and a flood with 1, 4 and 10 cells; how big a cell may be; moving a busy customer in four steps and four shortcuts that lose or double orders; a mover that dies after every call; three bad releases all at once and cell by cell; an hour without the map store; one day with incidents | [<img src="scalability/cell-based-architecture/docs/architecture.png" width="280" alt="Cell-based architecture">](scalability/cell-based-architecture/docs/architecture.png) |
| [Control plane and data plane](scalability/control-plane-data-plane/README.md) | Java 21 | One settings change from draft to request; an hour without the admin system for five designs, with and without a restart; cold starts from disk, store and release image; changes only against one full file on a quiet day, in a storm and after an outage; eight bad files and the check that stops each; a wrong but valid change; a key that leaks during the outage; one simulated day | [<img src="scalability/control-plane-data-plane/docs/architecture.png" width="280" alt="Control plane and data plane">](scalability/control-plane-data-plane/docs/architecture.png) |
| [Tenant placement](scalability/tenant-placement/README.md) | Node.js 22 | One request with forged names, an old map and a forgotten filter; all shared, one server each and mixed for 1,000 customers; four packing rules against the lower bound and the true optimum; average, percentile, peak and hourly profile; a noisy neighbour with five kinds of protection; a move under load with a mover that dies after every step; a new plan against a few good moves; a customer split over several servers; room for a dead server; one simulated day and the night of a tenfold growth | [<img src="scalability/tenant-placement/docs/architecture.png" width="280" alt="Tenant placement">](scalability/tenant-placement/docs/architecture.png) |
| [Metastable failures](scalability/metastable-failures/README.md) | Python 3.12 | One page in the healthy, the failing and the stuck shop; retries, a cold cache and late work, each alone and together, with the measured danger point against a formula; a map of load against the size of the shock; twenty fixes against three loops with their price on an ordinary day; four alarms on a day of growing traffic; the recovery drill against six wrong ways out; a guard that does it alone and dies after every step; one simulated day with four small troubles | [<img src="scalability/metastable-failures/docs/architecture.png" width="280" alt="Metastable failures">](scalability/metastable-failures/docs/architecture.png) |
| [Model-serving capacity](scalability/model-serving-capacity/README.md) | Python 3.12 | One request step by step and fourteen at the door; limits in requests, in tokens and in what runs; one at a time, fixed and running batches, and the size where useful answers peak; long prompts in pieces and who reads first; a full memory with seven rules; choosing a server in turn, by queue or by score, with old reports and a new server; six signals in three hours; servers in reserve, batch jobs that give way and draining; a server that dies in the middle of its answers; a flood of books; capacity on paper against the simulation; one simulated day for three ways to build it | [<img src="scalability/model-serving-capacity/docs/architecture.png" width="280" alt="Model-serving capacity">](scalability/model-serving-capacity/docs/architecture.png) |

| Lesson | Second image shows |
|---|---|
| Vertical vs horizontal scaling | the knee of 6 setups with cost, a big-box crash vs one-of-eight crash, cost per load, the price cliff and availability |
| Stateless services | the 9 steps against 8 stateful bugs, session store vs token costs, read-your-writes, refused requests per shutdown mode |
| Sticky sessions | load and cache hit per method, the cookie script, bounded loads, users moved and carts kept after a crash |
| Auto-scaling | target-tracking cases, stabilisation windows, the flash-crowd reaction, metric choice for IO-bound work |
| Partitioning and rebalancing | keys moved per scheme, the online move trace, range splits, a hot-key split and hysteresis |
| Connection pooling | throughput by pool size, acquire timeout and FIFO vs LIFO, lifetime jitter, validation, leaks, transaction pooling |
| Latency percentiles and capacity planning | histogram error bounds, merging vs averaging, one 2 s stall measured five ways, the fan-out tail with hedging |
| Load shedding | the collapse timeline, an admission trace, the client throttle over time, the checkout leak and its fix |
| Graceful degradation | the deadline timeline, fallbacks per dependency, brownout levels by second, the expensive fallback collapse |
| Cell-based architecture | the timeline of a move and what its shortcuts break, what the next mover does after a crash, the load curve of one cell, customers hit by three bad releases |
| Control plane and data plane | the file that has the same size for 10 and 10,000 customers, what a server serves after a cold start, eight refused files, failed requests of five designs in an hour without a control plane |
| Tenant placement | 1,000 customers packed on 15 servers by CPU and connections, busy hours that do not meet, the slowest 1% beside a noisy neighbour, a move step by step with who accepts writes |
| Metastable failures | three loops as timelines after a short trigger, four maps of load against shock size with the predicted border, the recovery step by step beside eight other ways out |
| Model-serving capacity | a fixed against a running batch step by step, the batch size where useful words peak, a long prompt in pieces, a memory that fills up until the last one is put back, the three marks of four servers for one question, limits in requests against tokens |

## [Full systems](full-systems/README.md)

Eleven complete "design X" systems, each built end to end with its own load test and
capacity plan. Three more full systems are the deepened core lessons: the **Uber**
design is [Ride sharing](ride-sharing/README.md), the **YouTube** design is
[Video streaming](video-streaming/README.md) and the **Google Drive** design is
[File storage and sync](file-storage/README.md). [Photo feed](full-systems/photo-feed/README.md)
builds on [News feed](news-feed/README.md), and [Messaging app](full-systems/messaging-app/README.md)
builds on [Chat app](chat-app/README.md).

| Lesson | Language | Examples inside | Architecture |
|---|---|---|---|
| [Parking lot](full-systems/parking-lot/README.md) | Java 21 | Multi-site smart parking: fit rules and four allocation strategies; check-then-set vs CAS vs a per-floor lock; a ticket state machine; a pricing pipeline; idempotent exit payments; reservations; partitioning by site; eventually consistent search; offline gates; sensor debounce | [<img src="full-systems/parking-lot/docs/architecture.png" width="280" alt="Parking-lot architecture">](full-systems/parking-lot/docs/architecture.png) |
| [Elevator system](full-systems/elevator-system/README.md) | Rust | A 40-floor, 8-car group controller: nearest vs LOOK vs ETD vs destination dispatch, zoning and parking on 5 traffic patterns; ageing; breakdown, sensor fault, power loss, fire recall; failover with a lease and fencing and the split-brain bug; telemetry and predictive maintenance; a whole-day load test | [<img src="full-systems/elevator-system/docs/architecture.png" width="280" alt="Elevator-system architecture">](full-systems/elevator-system/docs/architecture.png) |
| [Food delivery (Zomato style)](full-systems/food-delivery/README.md) | Go | Search and a menu cache; cart pricing and coupons; an order saga with compensations; races (bug vs fix); greedy vs batched dispatch; ETA learning and tracking; load shedding; city partitioning; failure drills | [<img src="full-systems/food-delivery/docs/architecture.png" width="280" alt="Food-delivery architecture">](full-systems/food-delivery/docs/architecture.png) |
| [Ticket booking (BookMyShow style)](full-systems/ticket-booking/README.md) | Java 21 | Seat maps and the orphan-seat rule; five seat-hold strategies under a 10,000/s rush; hold TTL and a reaper; the expiry-vs-payment double-sell bug and its fix; a saga with idempotency keys; Ed25519 QR tickets verified offline; a flash sale for 1M people (waiting room, per-account limits, priority shedding, pushed seat deltas); a hot show split | [<img src="full-systems/ticket-booking/docs/architecture.png" width="280" alt="Ticket-booking architecture">](full-systems/ticket-booking/docs/architecture.png) |
| [Hotel booking](full-systems/hotel-booking/README.md) | Python 3.12 | Inventory per hotel, room type and night with the partial multi-night bug; the last room under 4 locking strategies; overbooking revenue vs walks; a stale search cache and read-your-writes; channel manager oversell vs allotments and central holds; hold, pay, confirm with idempotency, a cancellation policy and atomic modify | [<img src="full-systems/hotel-booking/docs/architecture.png" width="280" alt="Hotel-booking architecture">](full-systems/hotel-booking/docs/architecture.png) |
| [E-commerce cart and checkout](full-systems/ecommerce-checkout/README.md) | Node.js 22 | Cart merge and a stale-price re-check; promotions and per-line tax; holds with a TTL across warehouses and split shipments; an orchestrated saga with an outbox, compensations and idempotency (11 safety pieces removed one at a time); payment status queries and fallback; a flash sale of 10,000 units to 200,000 shoppers | [<img src="full-systems/ecommerce-checkout/docs/architecture.png" width="280" alt="E-commerce checkout architecture">](full-systems/ecommerce-checkout/docs/architecture.png) |
| [Photo feed (Instagram style)](full-systems/photo-feed/README.md) | Python 3.12 | Pre-signed upload and a media pipeline; push vs pull vs hybrid fan-out with hysteresis; ranking with a stable session cursor; sharded like counters; privacy at read time (blocks, private accounts, deletes with a CDN purge, signed URLs, stories TTL); 256 logical shards with Snowflake ids | [<img src="full-systems/photo-feed/docs/architecture.png" width="280" alt="Photo-feed architecture">](full-systems/photo-feed/docs/architecture.png) |
| [Messaging app (WhatsApp style)](full-systems/messaging-app/README.md) | Node.js 22 | End-to-end encryption with X3DH, the double ratchet and safety numbers; multi-device; groups by pairwise sessions vs sender keys; store-and-forward with dedupe, receipts, server order, disappearing messages; gateway fencing and reconnect storms with jitter; shard rebalancing; capacity at 20M, 200M and 2B users | [<img src="full-systems/messaging-app/docs/architecture.png" width="280" alt="Messaging-app architecture">](full-systems/messaging-app/docs/architecture.png) |
| [Collaborative editing (Google Docs style)](full-systems/collaborative-editing/README.md) | Go | OT transform and the TP1 bug; an RGA CRDT with tombstone GC; sessions (presence, offline rebase, per-user undo, permissions); an op log with snapshots, history and restore; failover with fencing; viral-document fan-out and partitioning | [<img src="full-systems/collaborative-editing/docs/architecture.png" width="280" alt="Collaborative-editing architecture">](full-systems/collaborative-editing/docs/architecture.png) |
| [Distributed job scheduler](full-systems/job-scheduler/README.md) | Go | Cron with DST; fencing against a double fire; retries and exactly-once effects; misfire handling and catch-up smear; tenant fairness and the midnight herd; DAG workflows; partitioning; a due index | [<img src="full-systems/job-scheduler/docs/architecture.png" width="280" alt="Job-scheduler architecture">](full-systems/job-scheduler/docs/architecture.png) |
| [Permission service (Google Zanzibar style)](full-systems/permission-service/README.md) | Go | One check through folders and nested groups; both forms of the new enemy with and without tokens; rounded versions; walking groups against an index; an index that falls behind; 1,000 checks at once on one group; a store outage that fails closed; hedged reads; a load simulation against an oracle | [<img src="full-systems/permission-service/docs/architecture.png" width="280" alt="Permission service architecture">](full-systems/permission-service/docs/architecture.png) |

| Lesson | Second image shows |
|---|---|
| Parking lot | two gates racing under three allocators, the ticket state machine, pricing on nine stays, a booking burst per allocator |
| Elevator system | the car state machine and refusals, wait per dispatcher and pattern, starvation and parking, why destination dispatch wins the up-peak |
| Food delivery | the order state machine, the saga timeline, the dispatch cost matrix, races vs atomic updates, prep-time learning |
| Ticket booking | hold p99 per strategy, the expiry timeline, the saga and gate verdicts, the orphan rule |
| Hotel booking | the multi-night bug, last-room contention, the overbooking curve, the saga and cancellation policy |
| E-commerce cart and checkout | the safety pieces table, payment processor cases, split shipment capture, cart merge |
| Photo feed | fan-out cost, ranking and the cursor, 16 counter rows, upload pipeline states |
| Messaging app | what a session thief can read, sender-key rotation, delivery and receipts, the reconnect storm and fencing |
| Collaborative editing | OT ties and TP1, the client state machine, RGA and safe vs naive GC, the op log |
| Distributed job scheduler | DST days, the fencing timeline, retry timelines, due-index cost |
| Permission service | who gets in after a removal with and without a token, which version a check uses, walking groups against the index, the lock table on a busy group |

## Running the tests

Every folder has the same targets. Run them from inside the folder:

```bash
cd system-design/<lesson>              # or system-design/<section>/<lesson>
make test-unit          # each example on its own
make test-integration   # examples together, including real HTTP on localhost
make test-regression    # golden JSON files + named bug regressions
make test               # all three
make golden             # regenerate the golden files (only for an intended change; review the diff)
make run                # run the main entry point (a server or a demo; each README's "How to run" has the details)
make run-all            # run every demo that finishes on its own, or start the server, check it answers and stop it
make load-test          # run the load test and print its numbers (each README's "Load test" section explains them)
```

Prerequisites per language. The Go, Node.js and Python folders need nothing
beyond the toolchain (and pytest). For the Java folders, Maven downloads its
plugins and the JUnit and Jackson test dependencies on the first run. For the
Rust folders, Cargo downloads `serde_json` (used only by the tests and the
golden generator) on the first run:

| Folder | Needs | Check with |
|---|---|---|
| `load-balancing`, `rate-limiting`, `consistent-hashing`, `distributed-cache`, `leader-election`, `web-crawler`, `patterns/circuit-breaker`, `patterns/retry-backoff`, `patterns/api-gateway`, `caching-layers/stampede-protection`, `caching-layers/cross-region-cache`, `databases/replication-read-replicas`, `messaging/back-pressure`, `scalability/sticky-sessions`, `scalability/load-shedding`, `scalability/cell-based-architecture`, `full-systems/food-delivery`, `full-systems/collaborative-editing`, `full-systems/job-scheduler`, `full-systems/permission-service` | Go 1.22+ (standard library only) | `go version` |
| `url-shortener`, `chat-app`, `file-storage`, `video-streaming`, `patterns/backend-for-frontend`, `patterns/strangler-fig`, `caching-layers/cdn-edge-cache`, `caching-layers/query-result-caching`, `architectures/event-driven`, `architectures/serverless`, `messaging/dead-letter-queues`, `scalability/stateless-services`, `scalability/tenant-placement`, `full-systems/ecommerce-checkout`, `full-systems/messaging-app` | Node.js 22+ (zero dependencies, `node:test`) | `node --version` |
| `caching`, `sharding`, `notification-service`, `news-feed`, `search-autocomplete`, `patterns/idempotency-keys`, `caching-layers/hot-keys`, `caching-layers/cache-consistency-checker`, `databases/sql-vs-nosql`, `databases/time-series-and-search`, `architectures/hexagonal`, `messaging/rabbitmq-routing`, `scalability/vertical-vs-horizontal`, `scalability/auto-scaling`, `scalability/latency-percentiles-capacity-planning`, `scalability/metastable-failures`, `scalability/model-serving-capacity`, `full-systems/hotel-booking`, `full-systems/photo-feed` | Python 3.12+ and pytest | `python3 -m pytest --version` |
| `event-sourcing-cqrs`, `message-queue`, `ride-sharing`, `payment-system`, `patterns/saga`, `patterns/transactional-outbox`, `caching-layers/write-policies`, `caching-layers/change-log-invalidation`, `databases/indexing-at-scale`, `architectures/microservices-vs-modular-monolith`, `messaging/kafka-partitions-consumer-groups`, `scalability/connection-pooling`, `scalability/graceful-degradation`, `scalability/control-plane-data-plane`, `full-systems/parking-lot`, `full-systems/ticket-booking` | JDK 21+ and Maven 3 (tested with 3.9) | `java -version`, `mvn -v` |
| `unique-id-generator`, `distributed-kv-store`, `patterns/bulkhead`, `patterns/sidecar`, `caching-layers/multi-level-cache`, `caching-layers/cost-aware-eviction`, `databases/cap-consistency-levels`, `architectures/multi-region-active-active`, `messaging/exactly-once`, `scalability/partitioning-rebalancing`, `full-systems/elevator-system` | Rust 1.82+ with Cargo (standard library only; `serde_json` is a test-only dependency) | `cargo --version` |

To run everything in this section (all 81 folders), from the repository root:

```bash
for d in $(dirname system-design/*/Makefile system-design/*/*/Makefile); do
  (cd "$d" && make test) || echo "FAILED: $d"
done
```

`make test-system-design` at the repository root runs the same 81 folders and
stops at the first failure.

## Regenerating the images

All 247 images (three per folder: `architecture`, `algorithms` and `scaling`;
from Metastable failures on also `deployment` and `lld`,
each written as PNG and SVG) are produced by one script,
[tools/render_diagrams.py](tools/render_diagrams.py).
It needs Python 3 with Pillow and the DejaVu fonts (`fonts-dejavu-core` on Debian/Ubuntu; another
font directory can be given with `DIAGRAM_FONT_DIR`). From the repository root:

```bash
python3 system-design/tools/render_diagrams.py                       # write every docs/*.png and docs/*.svg
python3 system-design/tools/render_diagrams.py --only sharding       # one core folder
python3 system-design/tools/render_diagrams.py --only patterns/saga  # one nested folder: <section>/<lesson>
python3 system-design/tools/render_diagrams.py --check               # validate layouts, write nothing
```

How it works:

* The first six folders' `architecture` and `algorithms` diagrams are defined in
  the script itself; every other image comes from a module in `tools/diagrams/`,
  which the script loads automatically (see
  [tools/diagrams/README.md](tools/diagrams/README.md)). Each module sets
  `PATTERN` to the folder it draws for and `DIAGRAMS` to its images.
  * The later core lessons have one module for their first two images (for
    example `consistent-hashing.py` or `chat_app.py`).
  * The third image of every core lesson comes from a second module named
    `<lesson>_scaling.py` (for example `caching_scaling.py` or
    `chat_app_scaling.py`), which adds `docs/scaling.png` to that folder. Two
    modules may never define the same image.
  * Each nested lesson has one module named `<section>_<lesson>.py` with
    underscores for hyphens (for example `patterns_saga.py` or
    `full_systems_photo_feed.py`), which draws all its images.
* Each diagram is described once as drawing operations; the same description is
  written out as SVG and drawn into a PNG, so the two always match.
* The output is deterministic (no randomness, dates or network), so re-running
  it without changes produces identical files.
* Numbers shown in the images come from the lessons themselves: worked examples
  are computed with the same rules as the code (smooth weighted round robin,
  the hash functions, the token bucket, the Snowflake bit layout), and measured
  results (key movement, hit ratios, write costs, snapshot costs, load-test
  tables) are read from each folder's `tests/regression/golden/*.json`. After
  `make golden`, re-run the script so the images stay in step.
* Before writing, the script checks every layout: text must fit in its box,
  stay on the canvas and not overlap other text. It exits with status 1 and
  lists the problems otherwise.

## Suggested order

1. **Load balancing** and **rate limiting**: the request path in front of any service.
2. **URL shortener**: a complete small service that uses IDs, encoding and a cache.
3. **Unique ID generator**: Snowflake, UUID v7, ULID and ticket servers in depth; the
   alternatives to the URL shortener's Snowflake IDs, clock jumps and ID ranges.
4. **Caching**: eviction, expiry, write policies and stampedes in depth.
5. **Sharding**: splitting data across machines and moving it safely.
6. **Consistent hashing**: the placement function behind sharding and caches, its variants
   (bounded load, rendezvous, jump) and replica placement.
7. **Distributed cache**: caching and consistent hashing combined into a cluster with
   replication, failover and a near cache.
8. **Distributed key-value store**: replication, quorums, vector clocks, hinted handoff and
   anti-entropy on top of the consistent-hash ring.
9. **Leader election**: choosing one node to act, Raft terms, leases and fencing tokens.
10. **Message queue**: decoupling producers from consumers; partitions, consumer groups,
    offsets and delivery guarantees (builds on sharding's partitioning by key).
11. **Event sourcing + CQRS**: storing history instead of state, and separate read models.
12. **Notification service**: an asynchronous pipeline with idempotency, per-user rate
    limits, priority queues, retries and a dead letter queue (builds on rate limiting and
    the message queue).
13. **News feed**: fan-out trade-offs (push, pull, hybrid), ranking and stable pagination;
    builds on caching.
14. **Search autocomplete**: a precomputed index (trie with top-k caches), time-decayed
    scores and prefix-range sharding; builds on sharding.
15. **Web crawler**: a worker pool, per-host queues and politeness, robots.txt, and
    de-duplication of URLs and content.
16. **Chat app**: ordering, delivery receipts, presence and offline sync for real-time
    messaging.
17. **File storage and sync**: content-addressed blocks, de-duplication, versions and
    conflicts (uses ideas from caching and event sourcing's optimistic concurrency).
18. **Video streaming**: a processing pipeline plus delivery at scale: segments, adaptive
    bitrate and CDN tiers (builds on caching).
19. **Ride sharing**: a location-heavy service; geospatial indexing, matching a scarce
    resource exactly once, and a state machine driven by several actors.
20. **Payment system**: correctness under retries and partial failure; idempotency,
    double-entry accounting, unknown outcomes, webhooks and reconciliation (builds on the
    state machines and append-only history of event sourcing).

Step 1 covers two lessons, so these 20 steps take in all 21 core lessons. Read each
core lesson's "Going deeper" part on a second pass, then work through the sections:

21. **[Patterns](patterns/README.md)**: the resilience and integration patterns the case
    studies lean on (retries, breakers, bulkheads, idempotency, sagas, the outbox).
22. **[Caching layers](caching-layers/README.md)**: the edge, write policies, several
    levels, stampedes, hot keys, change-log invalidation, query results, regions, checking
    and eviction by cost; builds on caching and the distributed cache.
23. **[Databases](databases/README.md)**: replication, data models, consistency levels,
    indexes, time-series and search stores; builds on the key-value store and sharding.
24. **[Messaging](messaging/README.md)**: Kafka and RabbitMQ internals, exactly-once,
    dead-letter queues and back-pressure; builds on the message queue.
25. **[Architectures](architectures/README.md)**: event-driven, monolith vs microservices,
    hexagonal, serverless and multi-region; uses the patterns and messaging sections.
26. **[Scalability](scalability/README.md)**: scaling out, stateless servers, pools,
    partitioning, percentiles, load shedding, degradation and cells.
27. **[Full systems](full-systems/README.md)**: eleven complete designs that combine
    everything above.
