# Partitioning: interval, reference, automatic list, exchange

Author: Animesh Kumar Dubey

A partitioned table is one table to SQL and many segments on disk, one per partition.
Queries that filter on the partition key read only the partitions they need (**partition
pruning**), and maintenance works on whole partitions: drop a month of old data in a
second instead of running a huge `DELETE`, or swap in a month that was loaded and indexed
elsewhere. Oracle's partitioning is the richest of the four databases, and its most useful
kinds need no upkeep at all: **interval** partitions create themselves as data arrives,
**reference** partitioning lets a child table follow its parent, and **automatic list**
partitioning adds a partition per new value.

| Script | [`oracle.sql`](oracle.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (orders, order_items, customers) |
| Checked results | [`expected.json`](expected.json) (partition counts, rows per partition, pruning in the plan) |

Partitioning is included in Oracle Database Free, which this repo runs. On Enterprise
Edition it is a separately licensed option.

## How it works

- **Interval partitioning.** `PARTITION BY RANGE (order_date) INTERVAL
  (NUMTOYMINTERVAL(1, 'MONTH'))` with one starting partition. The first row for a new month
  creates that month's partition. The lesson's 15 months of orders produce 15 partitions
  (`INTERVAL = 'YES'` in `USER_TAB_PARTITIONS`) next to the one defined by hand. Their names
  are system-generated (`SYS_P1234`), so refer to them by value:
  `SELECT ... FROM orders_p PARTITION FOR (DATE '2024-03-15')`.
- **High values.** The upper bound of each partition is in `HIGH_VALUE`, a `LONG`; 23ai adds
  `HIGH_VALUE_CLOB` and `HIGH_VALUE_JSON`, which are easy to query.
- **Pruning.** `EXPLAIN PLAN` shows `PARTITION RANGE SINGLE` with `Pstart = Pstop` for a
  filter on `order_date`, `PARTITION RANGE ALL` for a filter on another column, and `KEY`
  when the value is a bind known only at run time.
- **Local indexes** (`CREATE INDEX ... LOCAL`) are partitioned like their table and follow
  new interval partitions. A primary key not on the partition key must be a global index.
- **Reference partitioning.** `PARTITION BY REFERENCE (fk_name)` on the child: each order line
  is stored in the partition of its order without a date column of its own, new parent
  partitions appear in the child, and partition maintenance on the parent (drop, split,
  merge) cascades to the child. The foreign key column must be `NOT NULL`.
- **Automatic list.** `PARTITION BY LIST (country) AUTOMATIC` creates a partition for each
  new country.
- **Exchange.** `ALTER TABLE t EXCHANGE PARTITION FOR (...) WITH TABLE stage` swaps segments
  by updating the dictionary, whatever the size. Two things around it do depend on the size:
  the check that every row fits the partition (skipped by `WITHOUT VALIDATION`) and `UPDATE
  GLOBAL INDEXES`, which changes a global index entry by entry (for 1 000 000 rows 0.7 s when
  they go out and 1.5 s when they come in, against 0.1 s without it). `CREATE TABLE stage FOR
  EXCHANGE WITH TABLE t` (12.2+) builds a staging table with the same columns. Use it to load
  and index new data off line and swap it in, or to move old data out to an archive table.
- **A staging table with rows needs the primary key too.** `FOR EXCHANGE` copies columns and
  `NOT NULL`, but no keys and no indexes. The lesson's archive table is empty, so the exchange
  goes through; with rows in it the same statement fails (`ORA-14097`, or `ORA-14130` when the
  column was declared `NOT NULL`). Add the key first: `ALTER TABLE stage ADD PRIMARY KEY
  (customer_id) DISABLE VALIDATE`. It builds no index that would get in the way of `INCLUDING
  INDEXES`, and a duplicate key is still refused, even `WITHOUT VALIDATION` (`ORA-00001`).
- **Purge.** `ALTER TABLE t DROP PARTITION FOR (...) UPDATE GLOBAL INDEXES` removes a whole
  month with no row-by-row undo and keeps global indexes usable.

## Syntax side by side

| | Oracle | PostgreSQL 17 | MySQL 8.4 | SQL Server |
|---|---|---|---|---|
| Kinds | range, list, hash, interval, reference, automatic list, composite | range, list, hash (declarative) | range, list, hash, key (+ subpartitions) | range only (function + scheme) |
| New partitions created automatically | interval, automatic list | no (pg_partman extension or a job) | no | no (`SPLIT RANGE` from a job) |
| Unique keys must include the partition key | only for local unique indexes | yes | yes, every unique key | yes, for aligned unique indexes |
| Swap a table in or out | `EXCHANGE PARTITION` | `ATTACH` / `DETACH PARTITION` | `EXCHANGE PARTITION` | `SWITCH` |
| Child follows parent | reference partitioning | no | no (no foreign keys on partitioned tables) | no |

The portable range / list / hash version is the core lesson
[`../../sql/partitioning`](../../sql/partitioning); SQL Server's functions and schemes are in
[`../../sqlserver/partitionschemes`](../../sqlserver/partitionschemes).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=oracle/partitioning DB=oracle     # also prints the partition list and a plan
make check LESSON=oracle/partitioning
```

## When to use it

- Large tables with a time key where old data is archived or purged by period: interval
  partitioning plus `DROP PARTITION` or exchange.
- Parent and child tables that are always loaded, queried and purged together: reference
  partitioning.
- Tables where queries almost always filter on the partition key, so pruning cuts the work.
- Not for small tables, and not as a substitute for an index when queries do not filter on
  the partition key: they then have to visit every partition.

## Common mistakes

- Choosing a partition key that queries do not filter on: no pruning, more work than an
  unpartitioned table.
- Wrapping the key in a function (`WHERE TRUNC(order_date, 'MM') = ...`): the optimizer
  may no longer prune. Filter with a range on the bare column.
- Hard-coding `SYS_P...` names in scripts: they differ between databases and runs; use
  `PARTITION FOR (value)`.
- Dropping or exchanging partitions without `UPDATE GLOBAL INDEXES`: global indexes become
  `UNUSABLE` and queries using them fail until rebuilt.
- `WITHOUT VALIDATION` on data nobody checked: a row of another month or country is taken in,
  and a query that prunes to the right partition never finds it.
- Exchanging without `INCLUDING INDEXES`: the partition's local indexes become `UNUSABLE`. Give
  the staging table the same indexes first (`FOR EXCHANGE` copies none).
- Creating a reference-partitioned child on a nullable foreign key (not allowed).
