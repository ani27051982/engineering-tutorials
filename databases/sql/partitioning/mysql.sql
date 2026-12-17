-- Partitioning: range, list and hash, pruning, adding and dropping partitions (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/partitioning DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql.
--
-- A partitioned table is one logical table stored as several physical pieces, chosen by a
-- partition key. Queries that filter on the key read only the pieces they need (pruning),
-- and old data leaves by dropping a whole piece instead of DELETEing millions of rows.
-- In MySQL the partitions are declared inside CREATE TABLE (InnoDB, up to 8192 of them).

-- 1. RANGE partitioning by date. RANGE COLUMNS compares the column itself (dates, strings,
--    several columns); plain RANGE needs an integer expression such as YEAR(order_date).
--    THE MySQL RULE: every unique key, primary key included, must contain every column of
--    the partition key (error 1503), because uniqueness is only checked inside a partition.
-- expect-error
CREATE TABLE orders_bad (
    order_id   INT  NOT NULL PRIMARY KEY,
    order_date DATE NOT NULL
)
PARTITION BY RANGE COLUMNS (order_date) (
    PARTITION p2025 VALUES LESS THAN ('2026-01-01')
);

-- The second rule: partitioned InnoDB tables cannot have foreign keys, in either
-- direction (error 1506). Integrity checks then belong to the application.
-- expect-error
CREATE TABLE orders_bad (
    order_id    INT  NOT NULL,
    customer_id INT  NOT NULL,
    order_date  DATE NOT NULL,
    PRIMARY KEY (order_id, order_date),
    FOREIGN KEY (customer_id) REFERENCES customers (customer_id)
)
PARTITION BY RANGE COLUMNS (order_date) (
    PARTITION p2025 VALUES LESS THAN ('2026-01-01')
);

CREATE TABLE orders_part (
    order_id    INT         NOT NULL,
    customer_id INT         NOT NULL,
    order_date  DATE        NOT NULL,
    status      VARCHAR(20) NOT NULL,
    CONSTRAINT pk_orders_part PRIMARY KEY (order_id, order_date)
)
PARTITION BY RANGE COLUMNS (order_date) (
    PARTITION p2024h1 VALUES LESS THAN ('2024-07-01'),
    PARTITION p2024h2 VALUES LESS THAN ('2025-01-01'),
    PARTITION p2025   VALUES LESS THAN ('2026-01-01')
);

-- Rows are routed to the right partition automatically.
INSERT INTO orders_part SELECT order_id, customer_id, order_date, status FROM orders;

-- Which partition holds which rows. MySQL has no "row lives in" column, but
-- FROM t PARTITION (name) reads exactly one partition, so the rows are counted where
-- they really are. (information_schema.partitions.TABLE_ROWS is only an estimate.)
-- check: range_rows_per_partition
SELECT 'p2024h1' AS partition_name, COUNT(*) AS row_count,
       MIN(order_date) AS first_date, MAX(order_date) AS last_date
FROM orders_part PARTITION (p2024h1)
UNION ALL
SELECT 'p2024h2', COUNT(*), MIN(order_date), MAX(order_date) FROM orders_part PARTITION (p2024h2)
UNION ALL
SELECT 'p2025', COUNT(*), MIN(order_date), MAX(order_date) FROM orders_part PARTITION (p2025)
ORDER BY partition_name;

-- The catalog: names, order and bounds of the partitions.
-- show: range_bounds
SELECT partition_name, partition_ordinal_position, partition_method, partition_description
FROM information_schema.partitions
WHERE table_schema = DATABASE() AND table_name = 'orders_part'
ORDER BY partition_ordinal_position;

-- 2. Partition pruning: EXPLAIN's "partitions" column lists what will be read (p2025 only).
-- show: pruning_plan
EXPLAIN SELECT COUNT(*) FROM orders_part WHERE order_date >= '2025-01-01';

-- Without a filter on the partition key every partition is read.
-- show: no_pruning_plan
EXPLAIN SELECT COUNT(*) FROM orders_part WHERE customer_id = 1;

-- check: pruned_query_result
SELECT COUNT(*) AS orders_2025 FROM orders_part WHERE order_date >= '2025-01-01';

-- 3. A row above the last bound has nowhere to go (error 1526). A last partition
--    VALUES LESS THAN (MAXVALUE) would catch everything.
-- expect-error
INSERT INTO orders_part VALUES (25, 10, '2026-02-01', 'pending');

-- Adding a partition at the top end is cheap (ADD PARTITION). Adding one in the middle
-- means REORGANIZE PARTITION, which copies the rows of the partition being split.
ALTER TABLE orders_part ADD PARTITION (PARTITION p2026 VALUES LESS THAN ('2027-01-01'));

INSERT INTO orders_part VALUES (25, 10, '2026-02-01', 'pending');

-- Dropping a partition deletes its rows instantly (no undo, no row-by-row DELETE). Note:
-- a RANGE partition only has an upper bound, so dates before 2024-07-01 would now go into
-- p2024h2. TRUNCATE PARTITION empties one and keeps it. EXCHANGE PARTITION swaps a
-- partition with a plain table (archive without copying).
ALTER TABLE orders_part DROP PARTITION p2024h1;

-- check: range_after_add_and_drop
SELECT 'p2024h2' AS partition_name, COUNT(*) AS row_count,
       MIN(order_date) AS first_date, MAX(order_date) AS last_date
FROM orders_part PARTITION (p2024h2)
UNION ALL
SELECT 'p2025', COUNT(*), MIN(order_date), MAX(order_date) FROM orders_part PARTITION (p2025)
UNION ALL
SELECT 'p2026', COUNT(*), MIN(order_date), MAX(order_date) FROM orders_part PARTITION (p2026)
ORDER BY partition_name;

-- 4. LIST partitioning: each partition holds named values of the key.
CREATE TABLE customers_part (
    customer_id   INT          NOT NULL,
    customer_name VARCHAR(100) NOT NULL,
    country       VARCHAR(50)  NOT NULL,
    CONSTRAINT pk_customers_part PRIMARY KEY (customer_id, country)
)
PARTITION BY LIST COLUMNS (country) (
    PARTITION p_uk     VALUES IN ('UK'),
    PARTITION p_india  VALUES IN ('India'),
    PARTITION p_europe VALUES IN ('Germany', 'Norway')
);

INSERT INTO customers_part SELECT customer_id, customer_name, country FROM customers;

-- check: list_rows_per_partition
SELECT 'p_europe' AS partition_name, COUNT(*) AS row_count FROM customers_part PARTITION (p_europe)
UNION ALL
SELECT 'p_india', COUNT(*) FROM customers_part PARTITION (p_india)
UNION ALL
SELECT 'p_uk', COUNT(*) FROM customers_part PARTITION (p_uk)
ORDER BY partition_name;

-- MySQL LIST partitioning has no DEFAULT partition: an unlisted value is an error (1526).
-- (INSERT IGNORE would silently drop the row instead.)
-- expect-error
INSERT INTO customers_part VALUES (11, 'Lima Coffee', 'Peru');

-- 5. HASH partitioning spreads rows evenly. MySQL's HASH(expr) is simply MOD(expr, n), so
--    order_id 7 goes to partition p3 (7 MOD 4 = 3); KEY partitioning uses an internal
--    hash instead and accepts non-integer columns. Partitions are named p0..p3.
CREATE TABLE items_hash (
    order_id   INT NOT NULL,
    product_id INT NOT NULL,
    quantity   INT NOT NULL,
    CONSTRAINT pk_items_hash PRIMARY KEY (order_id, product_id)
)
PARTITION BY HASH (order_id) PARTITIONS 4;

INSERT INTO items_hash SELECT order_id, product_id, quantity FROM order_items;

-- Which rows land where depends on each database's hash function, so only the totals are
-- compared; the spread is shown.
-- check: hash_summary
SELECT (SELECT COUNT(*) FROM information_schema.partitions
        WHERE table_schema = DATABASE() AND table_name = 'items_hash') AS partitions,
       (SELECT COUNT(*) FROM items_hash) AS total_rows;

-- show: hash_spread
SELECT 'p0' AS partition_name, COUNT(*) AS row_count FROM items_hash PARTITION (p0)
UNION ALL SELECT 'p1', COUNT(*) FROM items_hash PARTITION (p1)
UNION ALL SELECT 'p2', COUNT(*) FROM items_hash PARTITION (p2)
UNION ALL SELECT 'p3', COUNT(*) FROM items_hash PARTITION (p3);

-- All items of one order share a hash value, so they live in the same partition, and an
-- equality filter on the key prunes to one partition.
-- check: hash_one_partition_per_key
SELECT MAX(parts) AS max_partitions_per_order
FROM (SELECT order_id, COUNT(DISTINCT pname) AS parts
      FROM (SELECT order_id, 'p0' AS pname FROM items_hash PARTITION (p0)
            UNION ALL SELECT order_id, 'p1' FROM items_hash PARTITION (p1)
            UNION ALL SELECT order_id, 'p2' FROM items_hash PARTITION (p2)
            UNION ALL SELECT order_id, 'p3' FROM items_hash PARTITION (p3)) r
      GROUP BY order_id) q;

-- show: hash_pruning_plan
EXPLAIN SELECT * FROM items_hash WHERE order_id = 7;

-- 6. The catalog: every partitioned table, its method and how many partitions it has.
-- check: partitioned_tables
SELECT table_name,
       CASE WHEN partition_method LIKE 'RANGE%' THEN 'RANGE'
            WHEN partition_method LIKE 'LIST%'  THEN 'LIST'
            ELSE partition_method END AS partitioning_type,
       COUNT(*) AS partitions
FROM information_schema.partitions
WHERE table_schema = DATABASE() AND partition_name IS NOT NULL
GROUP BY table_name, partition_method
ORDER BY table_name;
