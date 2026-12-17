# System design

Twenty-one classic system-design patterns and case studies, each built as a
small, runnable, fully tested service rather than only a whiteboard sketch.
Unlike `dsa/` and `designpatterns/`, this section is **not** organised by language: every pattern
lives in one folder and is written in the language that suits it best.

Every pattern folder has the same shape:

* `README.md`: the problem, requirements, architecture (an image plus Mermaid
  diagrams), the 4-5 worked examples, real-world examples, trade-offs,
  back-of-the-envelope numbers, failure modes and how to run the tests.
* `docs/architecture.png|svg` and `docs/algorithms.png|svg`: rendered diagrams.
* The code, with comments that say *why*, plus unit, integration and regression
  tests behind the same `make` targets as the rest of the repository (see
  [../CONTRIBUTING.md](../CONTRIBUTING.md)).

## The patterns

| Pattern | Language | Examples inside | Architecture |
|---|---|---|---|
| [Load balancing](load-balancing/README.md) | Go | Round robin; smooth weighted round robin (nginx); least connections; consistent hash / IP hash; power of two choices; plus a reverse proxy with passive health checks | [<img src="load-balancing/docs/architecture.png" width="280" alt="Load-balancing architecture">](load-balancing/docs/architecture.png) |
| [Rate limiting](rate-limiting/README.md) | Go | Fixed window; sliding window log; sliding window counter; token bucket; leaky bucket; plus HTTP middleware with `429` and `Retry-After` | [<img src="rate-limiting/docs/architecture.png" width="280" alt="Rate-limiting architecture">](rate-limiting/docs/architecture.png) |
| [URL shortener](url-shortener/README.md) | Node.js 22 | Base62 encode/decode; Snowflake ID generator; cache-aside storage with an LRU; HTTP service (`POST /shorten`, `GET /:code`); click analytics | [<img src="url-shortener/docs/architecture.png" width="280" alt="URL-shortener architecture">](url-shortener/docs/architecture.png) |
| [Unique ID generator](unique-id-generator/README.md) | Rust | Snowflake (time, datacenter, worker, sequence); UUID v4 and v7; ULID (monotonic); Flickr-style ticket servers with segment caching and failover; plus an HTTP ID service | [<img src="unique-id-generator/docs/architecture.png" width="280" alt="Unique-ID-generator architecture">](unique-id-generator/docs/architecture.png) |
| [Caching](caching/README.md) | Python 3.12 | LRU; LFU in O(1); TTL with injected clock and jitter; cache-aside vs write-through vs write-back; stampede protection (single-flight) | [<img src="caching/docs/architecture.png" width="280" alt="Caching architecture">](caching/docs/architecture.png) |
| [Sharding](sharding/README.md) | Python 3.12 | Range sharding; hash mod N; consistent hashing with virtual nodes; directory-based; online rebalancing / resharding | [<img src="sharding/docs/architecture.png" width="280" alt="Sharding architecture">](sharding/docs/architecture.png) |
| [Consistent hashing](consistent-hashing/README.md) | Go | Hash ring with virtual nodes (load spread vs vnode count); key movement on add/remove vs hash mod N; replication to the next N distinct nodes; bounded-load consistent hashing; rendezvous hashing and jump consistent hash; plus an HTTP router service | [<img src="consistent-hashing/docs/architecture.png" width="280" alt="Consistent-hashing architecture">](consistent-hashing/docs/architecture.png) |
| [Distributed cache](distributed-cache/README.md) | Go | LRU + TTL store with injected clock; HTTP cache nodes; client-side sharding with consistent hashing; replication factor 2 with failover reads; near cache with version-based invalidation; cache-aside in front of a slow database with hit/miss stats | [<img src="distributed-cache/docs/architecture.png" width="280" alt="Distributed-cache architecture">](distributed-cache/docs/architecture.png) |
| [Distributed key-value store](distributed-kv-store/README.md) | Rust | Consistent-hash ring with virtual nodes; N, R and W quorums with a sloppy quorum and hinted handoff; vector clocks and siblings; read repair; Merkle-tree anti-entropy; plus an HTTP front end over a simulated cluster with failure injection | [<img src="distributed-kv-store/docs/architecture.png" width="280" alt="Distributed key-value store architecture">](distributed-kv-store/docs/architecture.png) |
| [Leader election](leader-election/README.md) | Go | Bully algorithm; Raft-style election (terms, RequestVote, randomized timeouts, one vote per term); simulated network with partitions and message loss; leases on a lock service with fencing tokens; plus an HTTP status endpoint per node | [<img src="leader-election/docs/architecture.png" width="280" alt="Leader-election architecture">](leader-election/docs/architecture.png) |
| [Message queue](message-queue/README.md) | Java 21 | Partitioned log with offsets and key-based partitioning; consumer groups with range and round-robin assignment and rebalancing; committed offsets and at-least-once redelivery; retention by size and age; SQS-style queue with visibility timeout, receive count and dead-letter queue | [<img src="message-queue/docs/architecture.png" width="280" alt="Message-queue architecture">](message-queue/docs/architecture.png) |
| [Event sourcing + CQRS](event-sourcing-cqrs/README.md) | Java 21 | Aggregate and events; append-only event store with optimistic concurrency; rebuild by replay; snapshots every N events; command handler + read-model projection | [<img src="event-sourcing-cqrs/docs/architecture.png" width="280" alt="Event sourcing and CQRS architecture">](event-sourcing-cqrs/docs/architecture.png) |
| [Notification service](notification-service/README.md) | Python 3.12 | One API for email, SMS and push with templates; preferences and opt-outs per channel and category; dedup by idempotency key; per-user rate limits and quiet hours (urgent bypasses); priority queue, retries with exponential back-off and a dead letter queue; HTTP API | [<img src="notification-service/docs/architecture.png" width="280" alt="Notification-service architecture">](notification-service/docs/architecture.png) |
| [News feed](news-feed/README.md) | Python 3.12 | Fan-out on write (push); fan-out on read (pull); hybrid that pulls celebrities and pushes everyone else, with work counts; ranking by an integer recency + affinity score; cursor pagination stable while posts arrive; HTTP API | [<img src="news-feed/docs/architecture.png" width="280" alt="News-feed architecture">](news-feed/docs/architecture.png) |
| [Search autocomplete](search-autocomplete/README.md) | Python 3.12 | Trie with top k cached at every node; query-log aggregation with time decay; ranked prefix suggestions; typo tolerance (one edit on the prefix); trie sharded by prefix ranges with a router; HTTP API | [<img src="search-autocomplete/docs/architecture.png" width="280" alt="Search-autocomplete architecture">](search-autocomplete/docs/architecture.png) |
| [Web crawler](web-crawler/README.md) | Go | URL normalisation and a seen set; robots.txt (Allow, Disallow, wildcards, Crawl-delay); a frontier with per-host politeness; exact and near-duplicate detection (content hash, SimHash); plus a worker-pool crawler with depth and page limits | [<img src="web-crawler/docs/architecture.png" width="280" alt="Web-crawler architecture">](web-crawler/docs/architecture.png) |
| [Chat app](chat-app/README.md) | Node.js 22 | One-to-one and group conversations with per-conversation sequence numbers and idempotent sends; sent / delivered / read receipts; presence from heartbeats; offline inbox sync with a per-device cursor; real-time push over Server-Sent Events | [<img src="chat-app/docs/architecture.png" width="280" alt="Chat-app architecture">](chat-app/docs/architecture.png) |
| [File storage and sync](file-storage/README.md) | Node.js 22 | Fixed-size blocks; content-defined chunking with a rolling hash; SHA-256 block store with de-duplication; versions and delta sync; conflicted copies and viewer / editor sharing; HTTP API | [<img src="file-storage/docs/architecture.png" width="280" alt="File-storage architecture">](file-storage/docs/architecture.png) |
| [Video streaming](video-streaming/README.md) | Node.js 22 | Upload and transcode pipeline with a renditions ladder; fixed-duration segments; HLS master and media playlists; adaptive bitrate from throughput and buffer; CDN edge caches with an origin shield; byte-range requests (`206`, `416`) | [<img src="video-streaming/docs/architecture.png" width="280" alt="Video-streaming architecture">](video-streaming/docs/architecture.png) |
| [Ride sharing](ride-sharing/README.md) | Java 21 | Geohash encoding and neighbour cells; driver index with nearest-k search (integer distance); matching with ETA and reservation; trip state machine; surge pricing per cell with an upfront fare | [<img src="ride-sharing/docs/architecture.png" width="280" alt="Ride-sharing architecture">](ride-sharing/docs/architecture.png) |
| [Payment system](payment-system/README.md) | Java 21 | Idempotency keys; double-entry ledger in integer minor units; payment state machine with retries and timeouts against a fake PSP; reconciliation against the settlement report; webhook HMAC-SHA256 verification with a timestamp tolerance | [<img src="payment-system/docs/architecture.png" width="280" alt="Payment-system architecture">](payment-system/docs/architecture.png) |

Each folder also has a second image, `docs/algorithms.png`, with a worked
example of its key idea:

| Pattern | Second image shows |
|---|---|
| Load balancing | the smooth weighted round robin table, a consistent-hash ring, least connections vs power of two choices |
| Rate limiting | a token bucket's level over time, and the fixed window's boundary burst vs the sliding log |
| URL shortener | a Snowflake ID split into its bit fields, its base62 encoding, and the cache-aside read path |
| Unique ID generator | a Snowflake ID split into its fields, a sequence overflow and a clock step, the UUID v7 and ULID layouts, ticket-server round trips by segment size, and the segment cache through an outage |
| Caching | a cache stampede with and without single-flight, LRU vs LFU hit ratios, database load per write policy |
| Sharding | a hash ring gaining a shard (which keys move), and keys moved by hash mod N vs consistent hashing |
| Consistent hashing | a small ring with virtual nodes and a replica walk, load spread against vnode count, keys moved by mod N vs ring vs rendezvous vs jump, and bounded load capping a hot node |
| Distributed cache | keys and primaries per node, reads with one and two nodes down, near-cache invalidation over time, and database time saved by cache-aside per cache size |
| Distributed key-value store | a small ring and its preference lists, quorum freshness and availability grids, a vector-clock shopping cart, the Merkle depth trade-off, and three failure stories (hinted handoff, read repair, sloppy quorum) |
| Leader election | the first Raft election on a tick timeline, election time against timeout spread and message loss, a paused lease holder with and without fencing, and leaders during a partition |
| Message queue | range vs round-robin assignment and a rebalance timeline, at-least-once redelivery after a crash, retention by size and by age |
| Event sourcing + CQRS | replay from a snapshot, golden snapshot costs, and an optimistic-concurrency conflict |
| Notification service | retry timelines with exponential back-off into the dead letter queue, queue order by priority and due time, and one day of sends, opt-outs, rate limits and quiet hours for three users |
| News feed | cache writes and timelines read for push, pull and hybrid, a sweep of the hybrid's celebrity threshold, one reader's posts ranked by recency + affinity, and cursor vs offset paging while new posts arrive |
| Search autocomplete | a small trie's top-k caches before and after a score drops, cached lookup vs subtree scan, a trend rising and fading under time decay, one-edit typo search, and keystroke load for equal-letter vs balanced shards |
| Web crawler | a politeness timeline for three hosts with different crawl delays, URL normalisation, and SimHash fingerprints of a page, its copy, its print version and an unrelated page |
| Chat app | per-conversation ordering with a retried send, the receipt grid of a group message, presence from heartbeats, and two devices' inbox cursors |
| File storage and sync | fixed-size vs content-defined blocks after an insert, bytes uploaded per edit, delta sync between two devices, de-duplicated storage, and a conflicted copy |
| Video streaming | the renditions ladder, a media playlist's segments, an adaptive-bitrate session over a network trace vs fixed renditions, origin load with and without a shield, and Range answers |
| Ride sharing | how a geohash is built, a nearest-k search next to a cell edge drawn to scale, and the matching and surge timelines |
| Payment system | one idempotency key's life, the ledger of one payment, every retry script on the clock, a day of reconciliation, the webhook checks |

## Running the tests

Every folder has the same targets. Run them from inside the folder:

```bash
cd system-design/<pattern>
make test-unit          # each example on its own
make test-integration   # examples together, including real HTTP on localhost
make test-regression    # golden JSON files + named bug regressions
make test               # all three
make golden             # regenerate the golden files (only for an intended change; review the diff)
make run                # run the main entry point (a server or a demo; each README's "How to run" has the details)
make run-all            # run every demo that finishes on its own, or start the server, check it answers and stop it
```

Prerequisites per language. The Go, Node.js and Python folders need nothing
beyond the toolchain (and pytest). For the Java folders, Maven downloads its
plugins and the JUnit and Jackson test dependencies on the first run. For the
Rust folders, Cargo downloads `serde_json` (used only by the tests and the
golden generator) on the first run:

| Folder | Needs | Check with |
|---|---|---|
| `load-balancing`, `rate-limiting`, `consistent-hashing`, `distributed-cache`, `leader-election`, `web-crawler` | Go 1.22+ (standard library only) | `go version` |
| `url-shortener`, `chat-app`, `file-storage`, `video-streaming` | Node.js 22+ (zero dependencies, `node:test`) | `node --version` |
| `caching`, `sharding`, `notification-service`, `news-feed`, `search-autocomplete` | Python 3.12+ and pytest | `python3 -m pytest --version` |
| `event-sourcing-cqrs`, `message-queue`, `ride-sharing`, `payment-system` | JDK 21+ and Maven 3 (tested with 3.9) | `java -version`, `mvn -v` |
| `unique-id-generator`, `distributed-kv-store` | Rust 1.82+ with Cargo (standard library only; `serde_json` is a test-only dependency) | `cargo --version` |

To run everything in this section:

```bash
for d in load-balancing rate-limiting url-shortener unique-id-generator caching sharding \
         consistent-hashing distributed-cache distributed-kv-store leader-election \
         message-queue event-sourcing-cqrs notification-service news-feed search-autocomplete \
         web-crawler chat-app file-storage video-streaming ride-sharing payment-system; do
  (cd system-design/$d && make test) || echo "FAILED: $d"
done
```

## Regenerating the images

All forty-two images (two per folder, each written as PNG and SVG) are
produced by one script, [tools/render_diagrams.py](tools/render_diagrams.py).
It needs Python 3 with Pillow and the DejaVu fonts (`fonts-dejavu-core` on Debian/Ubuntu; another
font directory can be given with `DIAGRAM_FONT_DIR`). From the repository root:

```bash
python3 system-design/tools/render_diagrams.py                  # write every docs/*.png and docs/*.svg
python3 system-design/tools/render_diagrams.py --only sharding  # one folder
python3 system-design/tools/render_diagrams.py --check          # validate layouts, write nothing
```

How it works:

* The first six folders' diagrams are defined in the script itself; every
  later folder has its own module in `tools/diagrams/` (for example
  `consistent-hashing.py` or `chat_app.py`), which the script loads
  automatically (see [tools/diagrams/README.md](tools/diagrams/README.md)).
* Each diagram is described once as drawing operations; the same description is
  written out as SVG and drawn into a PNG, so the two always match.
* The output is deterministic (no randomness, dates or network), so re-running
  it without changes produces identical files.
* Numbers shown in the images come from the lessons themselves: worked examples
  are computed with the same rules as the code (smooth weighted round robin,
  the hash functions, the token bucket, the Snowflake bit layout), and measured
  results (key movement, hit ratios, write costs, snapshot costs) are read
  from each folder's `tests/regression/golden/*.json`. After `make golden`,
  re-run the script so the images stay in step.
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
