-- Partition functions, partition schemes, SPLIT / MERGE RANGE and SWITCH (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sqlserver/partitionschemes DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../../sql/seed/sqlserver.sql,sqlserver.sql
--
-- SQL Server partitions a table in three layers:
--   partition FUNCTION  maps a value to a partition number (the boundaries),
--   partition SCHEME    maps each partition number to a filegroup (where it is stored),
--   the TABLE / INDEX   is created ON scheme(column).
-- Partitioning has been in every edition since 2016 SP1. It is a maintenance feature
-- first (load, archive and purge a whole range by moving metadata), and only
-- sometimes a query speed-up (partition elimination). Unlike Oracle there is no
-- automatic interval: new boundaries are added with SPLIT RANGE by a scheduled job.

-- 1. RANGE LEFT versus RANGE RIGHT: which side a boundary value itself belongs to.
--    LEFT:  each boundary is the UPPER end (inclusive) of the partition to its left.
--    RIGHT: each boundary is the LOWER end (inclusive) of the partition to its right.
--    n boundaries always make n + 1 partitions. For dates use RIGHT: "everything from
--    April 1st on" is what people mean, while LEFT would put midnight of April 1st in
--    the March partition.
CREATE PARTITION FUNCTION pf_quarter_left (DATE)
    AS RANGE LEFT  FOR VALUES ('2024-04-01', '2024-07-01', '2024-10-01', '2025-01-01');
CREATE PARTITION FUNCTION pf_quarter_right (DATE)
    AS RANGE RIGHT FOR VALUES ('2024-04-01', '2024-07-01', '2024-10-01', '2025-01-01');

-- $PARTITION.function(value) tells which partition a value goes to, without a table.
-- check: left_vs_right
SELECT v.d                             AS order_date,
       $PARTITION.pf_quarter_left(v.d)  AS left_partition,
       $PARTITION.pf_quarter_right(v.d) AS right_partition
FROM (VALUES (CAST('2024-03-31' AS DATE)), ('2024-04-01'), ('2024-04-02'),
             ('2024-12-31'), ('2025-01-01'), ('2030-06-01')) AS v (d)
ORDER BY v.d;

-- 2. The scheme: here every partition on PRIMARY. In production you might put old,
--    read-only quarters on a cheaper filegroup.
CREATE PARTITION SCHEME ps_quarter AS PARTITION pf_quarter_right ALL TO ([PRIMARY]);

-- 3. The partitioned table. The clustered index is created ON the scheme, partitioned
--    by order_date. A UNIQUE index (the primary key too) on a partitioned table must
--    contain the partitioning column, because uniqueness is checked inside each
--    partition. Hence the primary key (order_id, order_date).
CREATE TABLE orders_p (
    order_id    INT         NOT NULL,
    customer_id INT         NOT NULL,
    order_date  DATE        NOT NULL,
    status      VARCHAR(20) NOT NULL,
    CONSTRAINT pk_orders_p PRIMARY KEY CLUSTERED (order_id, order_date)
) ON ps_quarter (order_date);

INSERT INTO orders_p SELECT order_id, customer_id, order_date, status FROM orders;

-- An index created without ON lands on the same scheme: it is "aligned", partitioned
-- the same way as the table. Aligned indexes are what make SWITCH possible.
CREATE INDEX ix_orders_p_status ON orders_p (status);

GO
-- A unique index without the partitioning column cannot be aligned (error 1908).
-- expect-error
CREATE UNIQUE INDEX ux_orders_p_order_id ON orders_p (order_id);
GO

-- 4. Rows per partition, with each partition's lower boundary. sys.partitions has one
--    row per partition per index; sys.partition_range_values holds the boundaries
--    (for RANGE RIGHT, partition n starts at boundary n - 1). The row counts here are
--    exact for a table that is not being modified.
-- check: rows_per_partition
SELECT p.partition_number,
       CAST(rv.value AS DATE) AS starts_at,
       p.rows
FROM sys.partitions p
JOIN sys.indexes i            ON i.object_id = p.object_id AND i.index_id = p.index_id
JOIN sys.partition_schemes s  ON s.data_space_id = i.data_space_id
LEFT JOIN sys.partition_range_values rv
       ON rv.function_id = s.function_id AND rv.boundary_id = p.partition_number - 1
WHERE p.object_id = OBJECT_ID('orders_p') AND p.index_id = 1
ORDER BY p.partition_number;

-- Both indexes are partitioned the same way (5 partitions each).
-- check: aligned_indexes
SELECT i.name, i.type_desc, COUNT(*) AS partitions
FROM sys.indexes i
JOIN sys.partitions p ON p.object_id = i.object_id AND p.index_id = i.index_id
WHERE i.object_id = OBJECT_ID('orders_p')
GROUP BY i.name, i.type_desc
ORDER BY i.name;

-- Partition elimination: with a filter on order_date only the matching partitions are
-- read (the plan's "Actual Partition Count"). The query result is the same as always.
-- check: one_quarter
SELECT COUNT(*) AS orders_in_q3
FROM orders_p
WHERE order_date >= '2024-07-01' AND order_date < '2024-10-01';

-- 5. SWITCH a partition OUT: move Q1 2024 to an archive table. The target must be empty,
--    on the same filegroup, with the same columns and the same clustered index. No row
--    is copied: the partition's pages are simply re-assigned, so it takes milliseconds
--    for any size.
CREATE TABLE orders_archive_q1 (
    order_id    INT         NOT NULL,
    customer_id INT         NOT NULL,
    order_date  DATE        NOT NULL,
    status      VARCHAR(20) NOT NULL,
    CONSTRAINT pk_orders_archive_q1 PRIMARY KEY CLUSTERED (order_id, order_date)
) ON [PRIMARY];

ALTER TABLE orders_p SWITCH PARTITION 1 TO orders_archive_q1;

-- check: after_switch_out
SELECT (SELECT COUNT(*) FROM orders_archive_q1)                              AS archived,
       (SELECT COUNT(*) FROM orders_p)                                       AS still_in_table,
       (SELECT rows FROM sys.partitions
        WHERE object_id = OBJECT_ID('orders_p') AND index_id = 1 AND partition_number = 1) AS partition_1_rows;

-- A non-aligned index (here a unique index on order_id alone, stored on PRIMARY)
-- blocks SWITCH: the index would have to be rebuilt to stay correct (error 7733).
CREATE UNIQUE INDEX ux_orders_p_order_id ON orders_p (order_id) ON [PRIMARY];

CREATE TABLE orders_archive_q2 (
    order_id    INT         NOT NULL,
    customer_id INT         NOT NULL,
    order_date  DATE        NOT NULL,
    status      VARCHAR(20) NOT NULL,
    CONSTRAINT pk_orders_archive_q2 PRIMARY KEY CLUSTERED (order_id, order_date)
) ON [PRIMARY];

GO
-- expect-error
ALTER TABLE orders_p SWITCH PARTITION 2 TO orders_archive_q2;
GO

DROP INDEX ux_orders_p_order_id ON orders_p;

-- 6. MERGE RANGE removes a boundary and joins two neighbouring partitions. Merge only
--    EMPTY partitions (like partition 1 now): merging full ones moves rows, slowly and
--    fully logged. After the merge the partition numbers shift down by one.
ALTER PARTITION FUNCTION pf_quarter_right() MERGE RANGE ('2024-04-01');

-- check: after_merge_range
SELECT p.partition_number, CAST(rv.value AS DATE) AS starts_at, p.rows
FROM sys.partitions p
JOIN sys.indexes i            ON i.object_id = p.object_id AND i.index_id = p.index_id
JOIN sys.partition_schemes s  ON s.data_space_id = i.data_space_id
LEFT JOIN sys.partition_range_values rv
       ON rv.function_id = s.function_id AND rv.boundary_id = p.partition_number - 1
WHERE p.object_id = OBJECT_ID('orders_p') AND p.index_id = 1
ORDER BY p.partition_number;

-- 7. SPLIT RANGE adds a boundary, so a new quarter gets its own partition. First tell
--    the scheme which filegroup the new partition goes to (NEXT USED). Split an EMPTY
--    range (at the end, before data arrives): splitting a full partition moves rows.
--    Here we keep the last partition "open" and add Q2 2025 ahead of time.
ALTER PARTITION SCHEME ps_quarter NEXT USED [PRIMARY];
ALTER PARTITION FUNCTION pf_quarter_right() SPLIT RANGE ('2025-04-01');

-- 8. SWITCH IN: load the new quarter into a staging table, index it, then switch it in.
--    The staging table needs a trusted CHECK constraint proving every row fits the
--    target partition's range, or the switch is refused (error 4982).
CREATE TABLE orders_stage (
    order_id    INT         NOT NULL,
    customer_id INT         NOT NULL,
    order_date  DATE        NOT NULL,
    status      VARCHAR(20) NOT NULL,
    CONSTRAINT pk_orders_stage PRIMARY KEY CLUSTERED (order_id, order_date)
) ON [PRIMARY];
CREATE INDEX ix_orders_stage_status ON orders_stage (status);

INSERT INTO orders_stage VALUES
(25, 2, '2025-04-03', 'pending'),
(26, 5, '2025-05-19', 'pending'),
(27, 9, '2025-06-30', 'pending');

-- Without the constraint SQL Server cannot know the rows fit.
GO
-- expect-error
ALTER TABLE orders_stage SWITCH TO orders_p PARTITION 5;
GO

ALTER TABLE orders_stage WITH CHECK
    ADD CONSTRAINT ck_orders_stage_range CHECK (order_date >= '2025-04-01');

ALTER TABLE orders_stage SWITCH TO orders_p PARTITION 5;

-- check: after_split_and_switch_in
SELECT p.partition_number, CAST(rv.value AS DATE) AS starts_at, p.rows
FROM sys.partitions p
JOIN sys.indexes i            ON i.object_id = p.object_id AND i.index_id = p.index_id
JOIN sys.partition_schemes s  ON s.data_space_id = i.data_space_id
LEFT JOIN sys.partition_range_values rv
       ON rv.function_id = s.function_id AND rv.boundary_id = p.partition_number - 1
WHERE p.object_id = OBJECT_ID('orders_p') AND p.index_id = 1
ORDER BY p.partition_number;

-- 9. TRUNCATE a single partition (2016+): purge Q2 2024 without a DELETE.
TRUNCATE TABLE orders_p WITH (PARTITIONS (1));

-- check: after_truncate_partition
SELECT COUNT(*) AS orders_left, MIN(order_date) AS first_order, MAX(order_date) AS last_order FROM orders_p;
