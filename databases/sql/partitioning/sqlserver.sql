-- Partitioning: range (and list/hash emulated), pruning, adding and dropping partitions
-- (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/partitioning DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--
-- A partitioned table is one logical table stored as several physical pieces, chosen by a
-- partition key. Queries that filter on the key read only the pieces they need (partition
-- elimination), and old data leaves by switching or truncating a whole piece.
-- SQL Server builds it in three layers:
--   PARTITION FUNCTION  maps a key value to a partition NUMBER (boundaries only, RANGE only)
--   PARTITION SCHEME    maps each partition number to a filegroup (all to PRIMARY here;
--                       separate filegroups let old partitions sit on cheap, read-only disks)
--   the table (or index) is created ON scheme(column).
-- Partitions have numbers, not names, and N boundaries always make N + 1 partitions, so
-- some checks differ from the other databases (expected.sqlserver.json).

-- 1. RANGE partitioning by date. RANGE RIGHT: each boundary value belongs to the partition
--    on its right, so the boundaries are the first day of each period:
--    1: < 2024-07-01   2: 2024-07-01 ..   3: 2025-01-01 ..   4: >= 2026-01-01 (catch-all)
CREATE PARTITION FUNCTION pf_order_date (DATE)
AS RANGE RIGHT FOR VALUES ('2024-07-01', '2025-01-01', '2026-01-01');

CREATE PARTITION SCHEME ps_order_date
AS PARTITION pf_order_date ALL TO ([PRIMARY]);

-- A unique index (the primary key's) partitioned on the scheme must contain the partition
-- column (error 1908), because uniqueness is only checked inside a partition. (A unique
-- index created ON [PRIMARY] instead would be non-aligned: allowed, but it blocks
-- partition SWITCH.)
GO
-- expect-error
CREATE TABLE orders_bad (
    order_id   INT  NOT NULL,
    order_date DATE NOT NULL,
    CONSTRAINT pk_orders_bad PRIMARY KEY CLUSTERED (order_id)
) ON ps_order_date (order_date);
GO

CREATE TABLE orders_part (
    order_id    INT         NOT NULL,
    customer_id INT         NOT NULL,
    order_date  DATE        NOT NULL,
    status      VARCHAR(20) NOT NULL,
    CONSTRAINT pk_orders_part PRIMARY KEY CLUSTERED (order_id, order_date)
) ON ps_order_date (order_date);

-- Rows are routed to the right partition automatically.
INSERT INTO orders_part SELECT order_id, customer_id, order_date, status FROM orders;

-- Which partition holds which rows: $PARTITION.function(value) returns the partition number
-- a value maps to; sys.partitions lists every partition (empty ones too) and
-- sys.partition_range_values the boundaries (for RANGE RIGHT, partition n starts at
-- boundary n - 1).
-- check: range_rows_per_partition
SELECT p.partition_number, CAST(rv.value AS DATE) AS starts_at, COUNT(t.order_id) AS row_count,
       MIN(t.order_date) AS first_date, MAX(t.order_date) AS last_date
FROM sys.partitions p
JOIN sys.partition_functions pf ON pf.name = 'pf_order_date'
LEFT JOIN sys.partition_range_values rv
  ON rv.function_id = pf.function_id AND rv.boundary_id = p.partition_number - 1
LEFT JOIN orders_part t ON $PARTITION.pf_order_date(t.order_date) = p.partition_number
WHERE p.object_id = OBJECT_ID('dbo.orders_part') AND p.index_id = 1
GROUP BY p.partition_number, rv.value
ORDER BY p.partition_number;

-- 2. Partition elimination: the estimated plan shows a seek on the hidden partition id
--    (PtnId1000 >= 3). The actual execution plan's "Actual Partition Count" shows how
--    many were really read. SHOWPLAN_TEXT must be alone in its batch, hence the GO lines.
GO
SET SHOWPLAN_TEXT ON;
GO
-- show: pruning_plan
SELECT COUNT(*) FROM orders_part WHERE order_date >= '2025-01-01';
GO
SET SHOWPLAN_TEXT OFF;
GO

-- check: pruned_query_result
SELECT COUNT(*) AS orders_2025 FROM orders_part WHERE order_date >= '2025-01-01';

-- 3. There is always a last partition for values above the highest boundary, so a 2026
--    order is never rejected (unlike PostgreSQL, MySQL and Oracle): it would land in 4.
-- show: partition_for_2026
SELECT $PARTITION.pf_order_date('2026-02-01') AS partition_number;

-- Adding a partition is a SPLIT of the function at a new boundary; the scheme must first
-- be told which filegroup the new partition uses (NEXT USED). Split while the partition
-- being split is still empty: splitting a full one moves rows and is slow and logged.
ALTER PARTITION SCHEME ps_order_date NEXT USED [PRIMARY];
ALTER PARTITION FUNCTION pf_order_date() SPLIT RANGE ('2027-01-01');

INSERT INTO orders_part VALUES (25, 10, '2026-02-01', 'pending');

-- Dropping the oldest partition: TRUNCATE TABLE ... WITH (PARTITIONS (1)) empties it as
-- a metadata operation (2016+), then MERGE RANGE removes its boundary. (The classic way
-- is ALTER TABLE ... SWITCH PARTITION 1 TO an empty archive table.) Partition numbers
-- shift down afterwards: the old partition 2 is now partition 1.
TRUNCATE TABLE orders_part WITH (PARTITIONS (1));
ALTER PARTITION FUNCTION pf_order_date() MERGE RANGE ('2024-07-01');

-- check: range_after_add_and_drop
SELECT p.partition_number, CAST(rv.value AS DATE) AS starts_at, COUNT(t.order_id) AS row_count,
       MIN(t.order_date) AS first_date, MAX(t.order_date) AS last_date
FROM sys.partitions p
JOIN sys.partition_functions pf ON pf.name = 'pf_order_date'
LEFT JOIN sys.partition_range_values rv
  ON rv.function_id = pf.function_id AND rv.boundary_id = p.partition_number - 1
LEFT JOIN orders_part t ON $PARTITION.pf_order_date(t.order_date) = p.partition_number
WHERE p.object_id = OBJECT_ID('dbo.orders_part') AND p.index_id = 1
GROUP BY p.partition_number, rv.value
ORDER BY p.partition_number;

-- 4. LIST partitioning does not exist in SQL Server. The emulation is a RANGE function
--    with one boundary per value (RANGE RIGHT: each value starts its own partition).
--    Values in between ('Hungary' sorts after 'Germany') would share a partition, so the
--    table gets a CHECK constraint that allows only the listed values.
CREATE PARTITION FUNCTION pf_country (VARCHAR(50))
AS RANGE RIGHT FOR VALUES ('Germany', 'India', 'Norway', 'UK');

CREATE PARTITION SCHEME ps_country AS PARTITION pf_country ALL TO ([PRIMARY]);

CREATE TABLE customers_part (
    customer_id   INT          NOT NULL,
    customer_name VARCHAR(100) NOT NULL,
    country       VARCHAR(50)  NOT NULL,
    CONSTRAINT pk_customers_part PRIMARY KEY CLUSTERED (customer_id, country),
    CONSTRAINT ck_customers_part_country CHECK (country IN ('Germany', 'India', 'Norway', 'UK'))
) ON ps_country (country);

INSERT INTO customers_part SELECT customer_id, customer_name, country FROM customers;

-- check: list_rows_per_partition
SELECT p.partition_number, CAST(rv.value AS VARCHAR(50)) AS starts_at, COUNT(t.customer_id) AS row_count
FROM sys.partitions p
JOIN sys.partition_functions pf ON pf.name = 'pf_country'
LEFT JOIN sys.partition_range_values rv
  ON rv.function_id = pf.function_id AND rv.boundary_id = p.partition_number - 1
LEFT JOIN customers_part t ON $PARTITION.pf_country(t.country) = p.partition_number
WHERE p.object_id = OBJECT_ID('dbo.customers_part') AND p.index_id = 1
GROUP BY p.partition_number, rv.value
ORDER BY p.partition_number;

-- 5. HASH partitioning does not exist either. The emulation: a PERSISTED computed column
--    holding the bucket (order_id % 4) and a RANGE function on the bucket. RANGE LEFT
--    (0, 1, 2): bucket 0 -> 1, 1 -> 2, 2 -> 3, 3 -> 4. The bucket must be in the key.
CREATE PARTITION FUNCTION pf_bucket (INT) AS RANGE LEFT FOR VALUES (0, 1, 2);

CREATE PARTITION SCHEME ps_bucket AS PARTITION pf_bucket ALL TO ([PRIMARY]);

CREATE TABLE items_hash (
    order_id     INT NOT NULL,
    product_id   INT NOT NULL,
    quantity     INT NOT NULL,
    order_bucket AS (order_id % 4) PERSISTED NOT NULL,
    CONSTRAINT pk_items_hash PRIMARY KEY CLUSTERED (order_id, product_id, order_bucket)
) ON ps_bucket (order_bucket);

INSERT INTO items_hash (order_id, product_id, quantity)
SELECT order_id, product_id, quantity FROM order_items;

-- check: hash_summary
SELECT (SELECT COUNT(*) FROM sys.partitions
        WHERE object_id = OBJECT_ID('dbo.items_hash') AND index_id = 1) AS partitions,
       (SELECT COUNT(*) FROM items_hash) AS total_rows;

-- show: hash_spread
SELECT $PARTITION.pf_bucket(order_bucket) AS partition_number, COUNT(*) AS row_count
FROM items_hash GROUP BY $PARTITION.pf_bucket(order_bucket) ORDER BY 1;

-- check: hash_one_partition_per_key
SELECT MAX(parts) AS max_partitions_per_order
FROM (SELECT order_id, COUNT(DISTINCT $PARTITION.pf_bucket(order_bucket)) AS parts
      FROM items_hash GROUP BY order_id) q;

-- The catch of the emulation: the optimizer does not know that order_id 7 means bucket 3.
-- Only a filter on the bucket column itself eliminates partitions, so queries repeat it.
GO
SET SHOWPLAN_TEXT ON;
GO
-- show: hash_pruning_plan
SELECT * FROM items_hash WHERE order_id = 7 AND order_bucket = 7 % 4;
GO
SET SHOWPLAN_TEXT OFF;
GO

-- 6. The catalog: every partitioned table, its function type (always RANGE) and how many
--    partitions it has.
-- check: partitioned_tables
SELECT t.name AS table_name, pf.type_desc AS partitioning_type, COUNT(*) AS partitions
FROM sys.tables t
JOIN sys.indexes i ON i.object_id = t.object_id AND i.index_id = 1
JOIN sys.partition_schemes ps ON ps.data_space_id = i.data_space_id
JOIN sys.partition_functions pf ON pf.function_id = ps.function_id
JOIN sys.partitions p ON p.object_id = t.object_id AND p.index_id = 1
GROUP BY t.name, pf.type_desc
ORDER BY t.name;
