# HASH, KEY and LINEAR KEY partitioning, subpartitions and pruning

Author: Animesh Kumar Dubey

A partitioned table is one logical table stored as several physical pieces (in InnoDB, one
tablespace file per partition). RANGE and LIST partitioning place rows by value ranges or lists,
which suits time-based data you want to drop a month at a time. HASH and KEY partitioning instead
spread rows evenly over a fixed number of partitions by hashing a column, with no ranges to
maintain. This lesson compares HASH, KEY and LINEAR KEY, subpartitions a yearly RANGE table by
HASH, shows the rule that every unique key must contain the partitioning columns, and reads
partition pruning in `EXPLAIN`. Rows per partition are counted with `SELECT ... PARTITION (p0)`,
which reads exactly one partition and is therefore exact and repeatable.

| Script | [`mysql.sql`](mysql.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (orders) plus generated tables |
| Checked results | [`expected.json`](expected.json); plans and `TABLE_ROWS` estimates are printed with `-- show:` |

## How it works

| Method | Partition of a row | Column types | Pruning |
|---|---|---|---|
| `HASH (expr) PARTITIONS n` | `MOD(expr, n)` | integer expression | `=`, `IN`, short integer ranges |
| `KEY (cols) PARTITIONS n` | MySQL's internal hash of the values | any type except BLOB, TEXT, JSON and spatial; `KEY ()` = primary key | `=`, `IN` |
| `LINEAR HASH` / `LINEAR KEY` | powers-of-two folding instead of `MOD` | same as above | same |

- HASH over ids 1 to 100 in 4 partitions gives exactly 25 rows each, and `id = 42` lives in `p2`.
- KEY spreads 100 string keys 24 / 26 / 25 / 25: deterministic but not `MOD`-shaped.
- LINEAR KEY with 6 partitions hashes into 8 slots and folds slots 6 and 7 onto partitions 2 and
  3, so those two get about twice the rows. The benefit: `ADD`, `COALESCE`, split and merge move
  only the rows of the affected partitions, which matters for very large tables. With a power of
  two partitions the spread is even.
- `ALTER TABLE ... COALESCE PARTITION n` and `ADD PARTITION PARTITIONS n` change the number of
  HASH/KEY partitions and redistribute rows.
- `SELECT`, `DELETE`, `UPDATE` and `INSERT` accept `PARTITION (p0, p1)` to restrict the statement
  to named partitions.

### The unique key rule

Every `PRIMARY KEY` and `UNIQUE` key must include all columns used in the partitioning expression.
Each partition has its own index and can only enforce uniqueness inside itself; if the key did
not determine the partition, two equal values could land in different partitions. The lesson
shows error 1503 for `PRIMARY KEY (session_id)` with `PARTITION BY HASH (user_id)`. The fix is to
widen the key, which also weakens it: `(session_id, user_id)` no longer stops the same
`session_id` appearing for two users. Partitioned InnoDB tables also cannot have foreign keys
(error 1506) or be referenced by one.

### Subpartitioning

```sql
PARTITION BY RANGE (YEAR(order_date))
SUBPARTITION BY HASH (order_id) SUBPARTITIONS 2 (
    PARTITION p2024 VALUES LESS THAN (2025),
    PARTITION p2025 VALUES LESS THAN (2026),
    PARTITION pmax  VALUES LESS THAN MAXVALUE);
```

Only RANGE or LIST tables can be subpartitioned, and only by HASH or KEY. Subpartitions get
generated names (`p2024sp0`, `p2024sp1`) unless you name them. `EXPLAIN` lists pruned
subpartitions as `p2025_p2025sp1`.

### Pruning

The `partitions` column of `EXPLAIN` shows which partitions a query reads. A condition on the
partitioning column prunes; a query without one reads every partition, and on a hash-partitioned
table that is usually slower than the same query on an unpartitioned table, because N small
index trees are searched instead of one.

## Comparison with the other databases

| | MySQL 8.4 | PostgreSQL | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Hash partitioning | `HASH`, `KEY`, `LINEAR` variants | `PARTITION BY HASH`, each partition `FOR VALUES WITH (MODULUS 4, REMAINDER 0)` | `PARTITION BY HASH ... PARTITIONS 4` | none (partition function on a computed hash column) |
| Subpartitions | RANGE/LIST by HASH/KEY | any partition can itself be partitioned | composite (range-hash, list-hash, ...) | none |
| Unique keys must contain the partition key | yes | yes | no (global indexes) | yes for aligned indexes |
| Foreign keys | not supported | supported | supported (including reference partitioning) | supported |
| Select one partition | `FROM t PARTITION (p0)` | query the partition table directly | `FROM t PARTITION (p0)` | `WHERE $PARTITION.pf(col) = 1` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=mysql/keypartitioning DB=mysql
make check LESSON=mysql/keypartitioning
```

## When to use it

- HASH/KEY: to spread hot inserts or a very large table across files evenly when queries always
  filter on the key (sessions by session id, events by device id).
- RANGE (optionally subpartitioned): time series where whole periods are dropped or archived with
  `ALTER TABLE ... DROP PARTITION` instead of a huge `DELETE`.
- Do not partition just for speed: a good index on an unpartitioned table usually wins for queries
  that do not prune. Partitioning is mainly a data management tool.

## Common mistakes

- Designing the primary key first and finding later that the partitioning column is not in it.
- Expecting `information_schema.PARTITIONS.TABLE_ROWS` to be exact: it is an estimate, cached for
  `information_schema_stats_expiry` seconds.
- Queries that do not filter on the partitioning column, so every partition is searched.
- Using LINEAR with a partition count that is not a power of two and expecting an even spread.
- Planning foreign keys on a table that will be partitioned.
