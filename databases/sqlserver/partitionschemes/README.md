# Partition functions, partition schemes, SPLIT / MERGE RANGE and SWITCH

Author: Animesh Kumar Dubey

SQL Server partitions a table in three layers. A **partition function** maps a value to a
partition number (the boundaries). A **partition scheme** maps each partition number to a
filegroup (where it is stored). The **table** and its indexes are created `ON
scheme(column)`. Partitioning is in every edition since 2016 SP1, and it is first of all a
maintenance tool: whole ranges are loaded, archived and purged by moving metadata with
`SWITCH`, `SPLIT RANGE`, `MERGE RANGE` and `TRUNCATE ... WITH (PARTITIONS ...)`. Unlike
Oracle there is no automatic interval: a job adds future boundaries.

| Script | [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (24 orders over five quarters) |
| Checked results | [`expected.json`](expected.json), including rows per partition from `sys.partitions` |

## How it works

- **RANGE LEFT versus RANGE RIGHT** decides which side a boundary value belongs to. With
  boundaries `'2024-04-01', ...`, `$PARTITION.pf_quarter_left('2024-04-01')` is 1 (LEFT: the
  boundary is the inclusive upper end) and `$PARTITION.pf_quarter_right('2024-04-01')` is 2
  (RIGHT: the boundary is the inclusive lower end). For dates use RIGHT, so each partition
  starts exactly at midnight of its first day. n boundaries make n + 1 partitions.
- **Scheme:** `CREATE PARTITION SCHEME ps AS PARTITION pf ALL TO ([PRIMARY])`, or one
  filegroup per partition.
- **Table:** `CREATE TABLE ... ON ps_quarter (order_date)`. A unique index (the primary key
  too) must contain the partitioning column, because uniqueness is checked per partition
  (error 1908 otherwise); hence the key `(order_id, order_date)`.
- **Aligned indexes** are partitioned on the same scheme; an index created without `ON` on a
  partitioned table is aligned automatically. A non-aligned index (stored on a plain
  filegroup) blocks `SWITCH` (error 7733).
- **Rows per partition** come from `sys.partitions` (one row per partition per index), the
  boundaries from `sys.partition_range_values` (for RANGE RIGHT partition n starts at
  boundary n - 1).
- **SWITCH out:** `ALTER TABLE orders_p SWITCH PARTITION 1 TO orders_archive_q1` moves a
  whole quarter to an empty table with the same columns and clustered index on the same
  filegroup. No row is copied.
- **MERGE RANGE** removes a boundary and joins two neighbouring partitions; do it on empty
  partitions only. Partition numbers shift down.
- **SPLIT RANGE** adds a boundary; first `ALTER PARTITION SCHEME ps NEXT USED [PRIMARY]`. Split
  only empty ranges (keep an empty partition at the end) or rows have to move.
- **SWITCH in:** load the staging table, index it like the target, add a trusted `CHECK`
  constraint proving the rows fit the target partition (error 4982 without it), then
  `ALTER TABLE orders_stage SWITCH TO orders_p PARTITION 5`.
- **`TRUNCATE TABLE t WITH (PARTITIONS (1))`** (2016+) empties one partition without a `DELETE`.

## Syntax side by side

| | SQL Server | Oracle | PostgreSQL 17 | MySQL 8.4 |
|---|---|---|---|---|
| Define ranges | partition function + scheme | `PARTITION BY RANGE` in `CREATE TABLE` | `PARTITION BY RANGE` + `CREATE TABLE ... PARTITION OF` | `PARTITION BY RANGE` in `CREATE TABLE` |
| Which partition holds a value | `$PARTITION.pf(value)` | `PARTITION FOR (value)` | `tableoid::regclass` per row | `EXPLAIN` partitions column |
| Add a boundary | `SPLIT RANGE` | `SPLIT PARTITION`, or automatic with `INTERVAL` | create a new partition | `REORGANIZE PARTITION` |
| Remove a boundary | `MERGE RANGE` | `MERGE PARTITIONS` | `DETACH` + recreate | `REORGANIZE PARTITION` |
| Swap data in or out | `SWITCH` | `EXCHANGE PARTITION` | `ATTACH` / `DETACH PARTITION` | `EXCHANGE PARTITION` |
| Empty one partition | `TRUNCATE ... WITH (PARTITIONS (n))` | `TRUNCATE PARTITION` | `TRUNCATE` the partition table | `TRUNCATE PARTITION` |

Range, list and hash partitioning on all four databases: [`../../sql/partitioning`](../../sql/partitioning).
Oracle's interval and reference partitioning: [`../../oracle/partitioning`](../../oracle/partitioning).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sqlserver/partitionschemes DB=sqlserver
make check LESSON=sqlserver/partitionschemes
```

## When to use it

- Large fact or history tables with a sliding window: switch in the new period, switch out
  or truncate the oldest, in seconds and with minimal logging.
- Different storage for hot and cold data (filegroups on different disks, read-only old
  filegroups that are backed up once).
- Not as a general speed-up: queries that do not filter on the partitioning column must
  visit every partition, and a good index usually helps more.

## Common mistakes

- RANGE LEFT on dates, so midnight of the first day lands in the previous partition.
- Splitting or merging partitions that hold data: slow, fully logged, and blocking.
- Forgetting `NEXT USED` before `SPLIT RANGE`.
- Non-aligned indexes that make `SWITCH` impossible.
- A staging table without a trusted `CHECK` constraint (added `WITH CHECK`) for `SWITCH` in.
- Running out of boundaries: with no future boundary every new row piles into the last
  partition, which then has to be split while full.
