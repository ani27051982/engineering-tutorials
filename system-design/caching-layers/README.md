# Caching layers

Author: Animesh Kumar Dubey

Ten lessons on the cache tiers between a user and a database. The core
[Caching](../caching/README.md) and [Distributed cache](../distributed-cache/README.md)
lessons cover eviction, expiry and a cache cluster; this section looks at what goes
wrong once a cache is busy: a CDN in front of the origin, the race in each write
policy, two levels of cache that disagree, a key that expires under heavy load, and
one key that is far more popular than the rest. The last five go further: deletes that
come from the database's own log, cached lists that one write makes wrong, caches in
front of lagging regions, a monitor that proves the cache is right, and eviction that
knows what a miss costs. Each lesson measures the database
or origin load that the cache saves, and what it costs in stale reads.

Back to [the system-design index](../README.md).

## Lessons

| Lesson | Language | Summary |
|---|---|---|
| [CDN and edge cache](cdn-edge-cache/README.md) | Node.js 22 | HTTP caching rules, cache keys, shield tiers and request collapsing in a flash crowd, purges and edge functions |
| [Write policies](write-policies/README.md) | Java 21 | Cache-aside, read-through, write-through, write-back and refresh-ahead compared on races, crash loss and load |
| [Multi-level cache](multi-level-cache/README.md) | Rust | An in-process L1 in front of a shared L2: invalidation windows, version races, admission policies and sizing |
| [Stampede protection](stampede-protection/README.md) | Go | A cache stampede reproduced, then fixed with leases and fencing, stale-while-revalidate, XFetch and TTL jitter |
| [Hot keys](hot-keys/README.md) | Python 3.12 | Detecting a hot key, spreading it with copies (and why bounded load does not help), re-splitting with hysteresis, and what each fix costs in freshness |
| [Change-log invalidation](change-log-invalidation/README.md) | Java 21 | Cache keys deleted from the database commit log, so a crashed app server leaves nothing stale: batching, replay, versioned tombstones and dead cache nodes |
| [Query-result caching](query-result-caching/README.md) | Node.js 22 | Cached lists, counts and pages when one write changes many of them: row tags and the rows they miss, range tags with an index over cached queries, group versions, in-place updates and the store race |
| [Cross-region cache](cross-region-cache/README.md) | Go | Caches in front of lagging replicas: deletes that travel with the row, remote markers, freshness tokens that follow a user between regions, warming a cold region, and a region that is cut off |
| [Cache consistency checker](cache-consistency-checker/README.md) | Python 3.12 | A monitor beside a live cache: asks every replica like a client, tells slow from wrong at 1, 5 and 10 minutes, reports nines, names the bug from a short trace, and says "unknown" when it cannot see |
| [Cost-aware eviction](cost-aware-eviction/README.md) | Rust | Eviction when misses cost different things: SIEVE, S3-FIFO and GDSF against LRU and W-TinyLFU by database time, bytes and locks per hit, plus a simulated flash tier with a write budget |

Every lesson has the same three images in `docs/` (`architecture.png`,
`algorithms.png` and `scaling.png`) and serves its metrics at `GET /metrics`.

## Suggested order

1. **Write policies**: how the cache and the database stay in step, and the races when they do not.
2. **Stampede protection**: what happens when a popular key expires.
3. **Multi-level cache**: two caches in one request path and the invalidation between them.
4. **Hot keys**: one key that overloads one cache node.
5. **CDN and edge cache**: the same ideas at the edge of the network, over HTTP.
6. **Change-log invalidation**: deletes that survive a crashed app server.
7. **Query-result caching**: which cached answers one write makes wrong.
8. **Cross-region cache**: a cache in front of a database copy that is still behind.
9. **Cache consistency checker**: measuring how often the cache is wrong, and why.
10. **Cost-aware eviction**: keeping what is expensive to rebuild.

## How to run

Each lesson is a folder on its own. From the repository root:

```bash
cd system-design/caching-layers/write-policies     # or any other lesson folder
make test          # unit, integration and regression tests
make load-test     # the load test with its numbers
make run-all       # every demo, or start the server, check it answers and stop it
```

Each lesson's README has a **How to run** section with its own commands, and
[../README.md](../README.md#running-the-tests) lists the toolchain each language needs.

## Related core lessons

* [Caching](../caching/README.md): eviction, expiry, write policies and single-flight in one process.
* [Distributed cache](../distributed-cache/README.md): a cache cluster with replication and a near cache.
* [Consistent hashing](../consistent-hashing/README.md) and [Sharding](../sharding/README.md):
  how keys are placed on cache nodes.
* [Transactional outbox](../patterns/transactional-outbox/README.md): the commit log that change-log
  invalidation reads.
* [Multi-region active-active](../architectures/multi-region-active-active/README.md): the regions behind
  the cross-region cache.
* [Video streaming](../video-streaming/README.md): CDN tiers and an origin shield in a full system.
