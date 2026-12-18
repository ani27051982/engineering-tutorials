# Databases

Author: Animesh Kumar Dubey

Five lessons on what happens inside and between database servers. They answer the
questions a design review asks about storage: how replicas stay in step and what a
read from one can miss, which consistency level a quorum actually gives, which data
model fits the access patterns, what an index costs on every write, and how
time-series and search stores differ from row stores. Each lesson builds the
mechanism in code and measures it, so the trade-offs come with numbers.
The SQL and NoSQL lessons on real database servers are in the repository's
[../../databases/](../../databases/README.md) section; these lessons are about the
design behind them.

Back to [the system-design index](../README.md).

## Lessons

| Lesson | Language | Summary |
|---|---|---|
| [Replication and read replicas](replication-read-replicas/README.md) | Go | Commit modes and durability, read-your-writes and monotonic reads, fencing a partitioned primary, catch-up and cascading replicas |
| [SQL vs NoSQL](sql-vs-nosql/README.md) | Python 3.12 | One shop modelled four ways (relational, document, single table, graph) and compared per access pattern, consistency and scaling |
| [CAP and consistency levels](cap-consistency-levels/README.md) | Rust | Quorum overlap, a linearizability checker, session guarantees, CP vs AP conflict handling, hinted handoff and anti-entropy |
| [Indexing at scale](indexing-at-scale/README.md) | Java 21 | B+ trees vs LSM trees, composite and covering indexes, a cost-based planner, index build and write cost, local vs global indexes on shards |
| [Time-series and search stores](time-series-and-search/README.md) | Python 3.12 | Gorilla compression and cardinality limits for metrics, segments, refresh and scoring across shards for search |

Every lesson has the same three images in `docs/` (`architecture.png`,
`algorithms.png` and `scaling.png`) and serves its metrics at `GET /metrics`.

## Suggested order

1. **Replication and read replicas**: one primary and its copies, and what a replica read can return.
2. **CAP and consistency levels**: leaderless quorums and what each level guarantees.
3. **SQL vs NoSQL**: choosing a data model from the access patterns.
4. **Indexing at scale**: the structures behind fast reads and their write cost.
5. **Time-series and search stores**: two specialised stores built on the same ideas.

## How to run

Each lesson is a folder on its own. From the repository root:

```bash
cd system-design/databases/replication-read-replicas     # or any other lesson folder
make test          # unit, integration and regression tests
make load-test     # the load test with its numbers
make run-all       # every demo, or start the server, check it answers and stop it
```

Each lesson's README has a **How to run** section with its own commands, and
[../README.md](../README.md#running-the-tests) lists the toolchain each language needs.

## Related core lessons

* [Distributed key-value store](../distributed-kv-store/README.md): quorums, vector clocks,
  read repair and an LSM storage engine.
* [Sharding](../sharding/README.md) and [Consistent hashing](../consistent-hashing/README.md):
  splitting data across servers.
* [Leader election](../leader-election/README.md): choosing the primary that replication depends on.
* [Search autocomplete](../search-autocomplete/README.md): a prefix index sharded by range.
