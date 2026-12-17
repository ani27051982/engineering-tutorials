# Partitioning: range, list and hash

Author: Animesh Kumar Dubey

A **partitioned table** is one logical table stored as several physical pieces, chosen row by row
by a **partition key**. Applications still query one table. The database uses the key to read
only the pieces a query can need (**partition pruning**, called partition elimination in SQL
Server), and old data leaves by dropping or truncating a whole piece, which is a metadata
operation instead of a `DELETE` of millions of rows. **Range** partitions hold intervals (dates),
**list** partitions hold named values (countries), **hash** partitions spread rows evenly.
PostgreSQL, MySQL and Oracle have all three; SQL Server has only range, and the lesson shows how
list and hash are emulated there.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../seed`](../seed) (orders, customers, order_items) copied into `orders_part`, `customers_part`, `items_hash` |
| Checked results | [`expected.json`](expected.json); SQL Server's numbered partitions in [`expected.sqlserver.json`](expected.sqlserver.json) |

## How it works

1. `orders_part` is range-partitioned by `order_date`: `p2024h1` (< 2024-07-01), `p2024h2`,
   `p2025`. The 24 orders split 11 / 8 / 5 (check `range_rows_per_partition`, read from where the
   rows physically are: `tableoid` in PostgreSQL, `PARTITION (name)` in MySQL, the ROWID's data
   object in Oracle, `$PARTITION.fn()` in SQL Server).
2. `EXPLAIN` of `WHERE order_date >= DATE '2025-01-01'` reads only `p2025` (shown, not checked:
   plans vary); a filter on `customer_id` reads every partition.
3. A 2026 order has no partition and is rejected; a `p2026` partition is added, the order goes in,
   and `p2024h1` is dropped with its 11 rows (`range_after_add_and_drop`).
4. `customers_part` is list-partitioned by country (UK, India, Germany + Norway), then a `DEFAULT`
   partition takes a Peruvian customer (PostgreSQL, Oracle; MySQL has none and rejects the row).
5. `items_hash` is hash-partitioned by `order_id` into 4. Each database hashes differently, so only
   the totals are checked; all items of one order always share a partition.
6. The catalog lists every partitioned table, its method and its partition count.

**The unique key rule.** In PostgreSQL, MySQL and SQL Server every primary key or unique index on
a partitioned table must include the partition key (each partition can only check uniqueness
inside itself), so the lesson's keys are `(order_id, order_date)`. Oracle alone accepts
`PRIMARY KEY (order_id)` by building a **global** (non-partitioned) index, which then has to be
maintained when partitions are dropped.

## Syntax side by side

| | PostgreSQL 17 | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Declare | `CREATE TABLE t (...) PARTITION BY RANGE (col)` then `CREATE TABLE p PARTITION OF t FOR VALUES FROM (a) TO (b)` | `PARTITION BY RANGE COLUMNS (col) (PARTITION p VALUES LESS THAN (...), ...)` | `PARTITION BY RANGE (col) (PARTITION p VALUES LESS THAN (...), ...)` | `CREATE PARTITION FUNCTION` + `CREATE PARTITION SCHEME ... ALL TO ([PRIMARY])` + `CREATE TABLE ... ON scheme(col)` |
| List | `PARTITION BY LIST`, `FOR VALUES IN (...)`, `DEFAULT` | `LIST COLUMNS`, `VALUES IN (...)`, no default | `PARTITION BY LIST`, `VALUES (...)`, `VALUES (DEFAULT)` | none: a range boundary per value + `CHECK` |
| Hash | `FOR VALUES WITH (MODULUS 4, REMAINDER 0)` | `PARTITION BY HASH (expr) PARTITIONS 4` (= `MOD(expr, 4)`); `KEY` uses an internal hash | `PARTITION BY HASH (col) PARTITIONS 4` | none: persisted computed bucket column + range |
| Automatic new partitions | no (pg_partman extension) | no | `INTERVAL (NUMTOYMINTERVAL(1,'MONTH'))` | no (always one catch-all partition) |
| Row outside all partitions | error (or `DEFAULT` partition) | error 1526 (or `MAXVALUE`) | ORA-14400 (or `MAXVALUE`, interval) | impossible: N boundaries make N + 1 partitions |
| Add | `CREATE TABLE ... PARTITION OF` | `ADD PARTITION`, `REORGANIZE PARTITION` | `ADD PARTITION`, `SPLIT PARTITION` | `NEXT USED` + `SPLIT RANGE` |
| Remove | `DETACH PARTITION [CONCURRENTLY]` + `DROP TABLE` | `DROP PARTITION`, `TRUNCATE PARTITION`, `EXCHANGE PARTITION` | `DROP PARTITION ... UPDATE GLOBAL INDEXES`, `EXCHANGE PARTITION` | `TRUNCATE ... WITH (PARTITIONS (1))` + `MERGE RANGE`, or `SWITCH` |
| Unique keys | must include the key | must include the key (error 1503) | global index allowed | must include the key if aligned (error 1908) |
| Foreign keys | yes | **not supported** (error 1506) | yes | yes |
| Show pruning | `EXPLAIN` lists the partitions scanned | `EXPLAIN` column `partitions` | `DBMS_XPLAN` columns `Pstart` / `Pstop` | plan: seek on `PtnId1000`, "Actual Partition Count" |
| Rows per partition | `tableoid`, `pg_inherits` | `SELECT ... FROM t PARTITION (p)`; `information_schema.partitions` (estimates) | `DBMS_ROWID.ROWID_OBJECT` + `USER_OBJECTS`; `USER_TAB_PARTITIONS` | `$PARTITION.fn(col)`, `sys.partitions` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/partitioning DB=oracle        # or postgresql, mysql, sqlserver
make check LESSON=sql/partitioning                # compare all four with the expected files
```

## Partitions versus sharding

| | Partitioning | Sharding |
|---|---|---|
| Where the pieces live | one database server | many servers, each a full database |
| Who routes a row | the database, by the partition key | the application or a router (Citus, Vitess, MongoDB, Oracle Globally Distributed Database) by the shard key |
| Transactions and joins across pieces | ordinary SQL | distributed transactions, cross-shard queries are expensive or unsupported |
| Main win | pruning, cheap archiving, smaller indexes per piece, maintenance per piece | scaling writes and storage beyond one machine |
| Main cost | the key must be in unique keys, queries without the key read everything | operational complexity, resharding, no global constraints |

Partition first; shard when one server can no longer take the write load or hold the data.
Both depend on choosing a key that most queries filter on.

## When to use it

- Large tables with a natural time key that are queried by recent periods and purged by age
  (orders, events, logs): range by month or day, drop old partitions.
- Data split by a low-cardinality attribute that queries filter on (region, tenant): list.
- Very large tables without a useful range, to cut index size and allow parallel work: hash.
- Not for small tables (a few million rows): an index does the job, and partitioning adds rules
  and planning overhead.

## Common mistakes

- Queries that do not filter on the partition key: every partition is read, often slower than
  one unpartitioned table.
- A partition key that is not in the primary key: the table cannot be created (PostgreSQL,
  MySQL, SQL Server), or Oracle builds a global index that makes partition maintenance slow.
- Forgetting to create next month's partition: inserts fail (PostgreSQL, MySQL, Oracle without
  `INTERVAL`) or pile up in the last partition (SQL Server, `MAXVALUE`).
- Splitting a SQL Server partition that already has rows: the move is fully logged and slow.
  Keep an empty partition at the end and split before data arrives.
- MySQL: expecting foreign keys on a partitioned table, or a `DEFAULT` list partition.
- SQL Server hash emulation: filtering on `order_id` alone does not eliminate partitions; the
  query must also filter on the bucket column.
- Thousands of tiny partitions: planning time and open-file overhead grow with the count.
