# System design

Six classic system-design patterns, each built as a small, runnable, fully
tested service rather than only a whiteboard sketch. Unlike `dsa/` and
`designpatterns/`, this section is **not** organised by language: every pattern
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
| [Caching](caching/README.md) | Python 3.12 | LRU; LFU in O(1); TTL with injected clock and jitter; cache-aside vs write-through vs write-back; stampede protection (single-flight) | [<img src="caching/docs/architecture.png" width="280" alt="Caching architecture">](caching/docs/architecture.png) |
| [Sharding](sharding/README.md) | Python 3.12 | Range sharding; hash mod N; consistent hashing with virtual nodes; directory-based; online rebalancing / resharding | [<img src="sharding/docs/architecture.png" width="280" alt="Sharding architecture">](sharding/docs/architecture.png) |
| [Event sourcing + CQRS](event-sourcing-cqrs/README.md) | Java 21 | Aggregate and events; append-only event store with optimistic concurrency; rebuild by replay; snapshots every N events; command handler + read-model projection | [<img src="event-sourcing-cqrs/docs/architecture.png" width="280" alt="Event sourcing and CQRS architecture">](event-sourcing-cqrs/docs/architecture.png) |

Each folder also has a second image, `docs/algorithms.png`, with a worked
example of its key idea:

| Pattern | Second image shows |
|---|---|
| Load balancing | the smooth weighted round robin table, a consistent-hash ring, least connections vs power of two choices |
| Rate limiting | a token bucket's level over time, and the fixed window's boundary burst vs the sliding log |
| URL shortener | a Snowflake ID split into its bit fields, its base62 encoding, and the cache-aside read path |
| Caching | a cache stampede with and without single-flight, LRU vs LFU hit ratios, database load per write policy |
| Sharding | a hash ring gaining a shard (which keys move), and keys moved by hash mod N vs consistent hashing |
| Event sourcing + CQRS | replay from a snapshot, golden snapshot costs, and an optimistic-concurrency conflict |

## Running the tests

Every folder has the same targets. Run them from inside the folder:

```bash
cd system-design/<pattern>
make test-unit          # each example on its own
make test-integration   # examples together, including real HTTP on localhost
make test-regression    # golden JSON files + named bug regressions
make test               # all three
make golden             # regenerate the golden files (only for an intended change; review the diff)
```

Prerequisites per language. The Go, Node.js and Python folders need nothing
beyond the toolchain (and pytest); for the Java folder Maven downloads its
plugins and the JUnit and Jackson test dependencies on the first run:

| Folder | Needs | Check with |
|---|---|---|
| `load-balancing`, `rate-limiting` | Go 1.22+ (standard library only) | `go version` |
| `url-shortener` | Node.js 22+ (zero dependencies, `node:test`) | `node --version` |
| `caching`, `sharding` | Python 3.12+ and pytest | `python3 -m pytest --version` |
| `event-sourcing-cqrs` | JDK 21+ and Maven 3 (tested with 3.9) | `java -version`, `mvn -v` |

To run everything in this section:

```bash
for d in load-balancing rate-limiting url-shortener caching sharding event-sourcing-cqrs; do
  (cd system-design/$d && make test) || echo "FAILED: $d"
done
```

## Regenerating the images

All twelve images are produced by one script,
[tools/render_diagrams.py](tools/render_diagrams.py). It needs Python 3 with
Pillow and the DejaVu fonts (`fonts-dejavu-core` on Debian/Ubuntu; another
font directory can be given with `DIAGRAM_FONT_DIR`). From the repository root:

```bash
python3 system-design/tools/render_diagrams.py                  # write every docs/*.png and docs/*.svg
python3 system-design/tools/render_diagrams.py --only sharding  # one folder
python3 system-design/tools/render_diagrams.py --check          # validate layouts, write nothing
```

How it works:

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
3. **Caching**: eviction, expiry, write policies and stampedes in depth.
4. **Sharding**: splitting data across machines and moving it safely.
5. **Event sourcing + CQRS**: storing history instead of state, and separate read models.
