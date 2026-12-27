-- HASH, KEY and LINEAR KEY partitioning in MySQL, subpartitions, the unique key rule and
-- partition pruning
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=mysql/keypartitioning DB=mysql   (from databases/)
-- By hand: mysql -u root -p lesson_db < ../../sql/seed/mysql.sql, then the same with mysql.sql.
--
-- A partitioned table is one logical table stored as several physical pieces. RANGE and
-- LIST put each row where a value range or list says; HASH and KEY spread rows evenly over
-- N partitions by hashing a column, which balances data without any value ranges to
-- maintain. Every row's partition is computed, so it is deterministic: the lesson counts
-- rows per partition with SELECT ... PARTITION (p0), which reads exactly that partition.
-- Plans are printed (-- show:); information_schema row counts are estimates, so they are
-- printed too.

SET SESSION cte_max_recursion_depth = 1000;

-- 1. PARTITION BY HASH(expr): the partition number is MOD(expr, N). The expression must be
--    an integer. Ids 1..100 over 4 partitions: id 4, 8, ... go to p0, id 1, 5, ... to p1.
CREATE TABLE events_hash (
    id         INT NOT NULL,
    created_on DATE NOT NULL,
    PRIMARY KEY (id)
)
PARTITION BY HASH (id) PARTITIONS 4;

INSERT INTO events_hash (id, created_on)
WITH RECURSIVE s (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM s WHERE n < 100)
SELECT n, DATE '2025-01-01' + INTERVAL (n % 60) DAY FROM s;

-- check: hash_rows_per_partition
SELECT 'p0' AS part, COUNT(*) AS n, MIN(id) AS first_id FROM events_hash PARTITION (p0)
UNION ALL SELECT 'p1', COUNT(*), MIN(id) FROM events_hash PARTITION (p1)
UNION ALL SELECT 'p2', COUNT(*), MIN(id) FROM events_hash PARTITION (p2)
UNION ALL SELECT 'p3', COUNT(*), MIN(id) FROM events_hash PARTITION (p3);

-- Partition selection also works for writes: this delete can only touch p2.
DELETE FROM events_hash PARTITION (p2) WHERE id <= 10;

-- check: delete_in_one_partition
SELECT id FROM events_hash WHERE id <= 12 ORDER BY id;

-- 2. PARTITION BY KEY(columns): MySQL hashes the column values with its own internal hash
--    function (NDB Cluster uses MD5 instead). Any column type except BLOB, TEXT, JSON and the
--    spatial types works, strings and dates included, and KEY() with no column uses the primary key.
CREATE TABLE sessions_key (
    session_id VARCHAR(20) NOT NULL,
    user_id    INT NOT NULL,
    PRIMARY KEY (session_id)
)
PARTITION BY KEY () PARTITIONS 4;

INSERT INTO sessions_key (session_id, user_id)
WITH RECURSIVE s (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM s WHERE n < 100)
SELECT CONCAT('sess-', LPAD(n, 4, '0')), 1 + n % 10 FROM s;

-- The split is deterministic (same data, same partitions) but not MOD-shaped.
-- check: key_rows_per_partition
SELECT 'p0' AS part, COUNT(*) AS n FROM sessions_key PARTITION (p0)
UNION ALL SELECT 'p1', COUNT(*) FROM sessions_key PARTITION (p1)
UNION ALL SELECT 'p2', COUNT(*) FROM sessions_key PARTITION (p2)
UNION ALL SELECT 'p3', COUNT(*) FROM sessions_key PARTITION (p3);

-- 3. LINEAR KEY (and LINEAR HASH) use a powers-of-two algorithm instead of MOD. Adding,
--    dropping, splitting or merging partitions then moves far fewer rows (only the
--    partitions being split), at the price of a less even spread when N is not a power of
--    two. Here: 6 partitions, the same 100 sessions.
CREATE TABLE sessions_linear (
    session_id VARCHAR(20) NOT NULL,
    user_id    INT NOT NULL,
    PRIMARY KEY (session_id)
)
PARTITION BY LINEAR KEY () PARTITIONS 6;

INSERT INTO sessions_linear SELECT * FROM sessions_key;

-- With 6 partitions the linear algorithm hashes into 8 slots and folds slots 6 and 7 back
-- onto partitions 2 and 3, so those two hold about twice as many rows as the others.

-- check: linear_key_rows_per_partition
SELECT 'p0' AS part, COUNT(*) AS n FROM sessions_linear PARTITION (p0)
UNION ALL SELECT 'p1', COUNT(*) FROM sessions_linear PARTITION (p1)
UNION ALL SELECT 'p2', COUNT(*) FROM sessions_linear PARTITION (p2)
UNION ALL SELECT 'p3', COUNT(*) FROM sessions_linear PARTITION (p3)
UNION ALL SELECT 'p4', COUNT(*) FROM sessions_linear PARTITION (p4)
UNION ALL SELECT 'p5', COUNT(*) FROM sessions_linear PARTITION (p5);

-- Reducing HASH/KEY partitions: COALESCE PARTITION n removes n partitions and
-- redistributes their rows; ADD PARTITION PARTITIONS n adds n.
ALTER TABLE sessions_linear COALESCE PARTITION 2;

-- check: after_coalesce
SELECT partition_name, partition_method
FROM information_schema.PARTITIONS
WHERE table_schema = DATABASE() AND table_name = 'sessions_linear'
ORDER BY partition_ordinal_position;

-- check: no_rows_lost
SELECT COUNT(*) AS n FROM sessions_linear;

-- 4. The unique key rule: every PRIMARY KEY and UNIQUE key must include every column of the
--    partitioning expression, because each partition enforces uniqueness on its own and
--    cannot check the others. Partitioning by user_id with a primary key on session_id only:
-- expect-error
CREATE TABLE sessions_bad (
    session_id VARCHAR(20) NOT NULL,
    user_id    INT NOT NULL,
    PRIMARY KEY (session_id)
)
PARTITION BY HASH (user_id) PARTITIONS 4;

-- The fix is to widen the key. Note what that means: session_id alone is no longer unique
-- in the database's eyes.
CREATE TABLE sessions_by_user (
    session_id VARCHAR(20) NOT NULL,
    user_id    INT NOT NULL,
    PRIMARY KEY (session_id, user_id)
)
PARTITION BY HASH (user_id) PARTITIONS 4;

-- Foreign keys are not supported on partitioned InnoDB tables (in either direction).
-- expect-error
CREATE TABLE order_events (
    id       INT NOT NULL PRIMARY KEY,
    order_id INT NOT NULL,
    FOREIGN KEY (order_id) REFERENCES orders (order_id)
)
PARTITION BY HASH (id) PARTITIONS 2;

-- 5. Subpartitioning: RANGE or LIST partitions, each split again by HASH or KEY. Here:
--    one range partition per year, each with 2 hash subpartitions on order_id.
CREATE TABLE orders_by_year (
    order_id    INT NOT NULL,
    customer_id INT NOT NULL,
    order_date  DATE NOT NULL,
    status      VARCHAR(20) NOT NULL,
    PRIMARY KEY (order_id, order_date)
)
PARTITION BY RANGE (YEAR(order_date))
SUBPARTITION BY HASH (order_id) SUBPARTITIONS 2 (
    PARTITION p2024 VALUES LESS THAN (2025),
    PARTITION p2025 VALUES LESS THAN (2026),
    PARTITION pmax  VALUES LESS THAN MAXVALUE
);

INSERT INTO orders_by_year SELECT order_id, customer_id, order_date, status FROM orders;

-- check: subpartition_names
SELECT partition_name, subpartition_name, partition_method, subpartition_method,
       partition_expression, subpartition_expression
FROM information_schema.PARTITIONS
WHERE table_schema = DATABASE() AND table_name = 'orders_by_year'
ORDER BY partition_ordinal_position, subpartition_ordinal_position;

-- A partition name selects all its subpartitions; a subpartition name selects one.
-- check: rows_per_subpartition
SELECT 'p2024' AS part, COUNT(*) AS n FROM orders_by_year PARTITION (p2024)
UNION ALL SELECT 'p2024sp0', COUNT(*) FROM orders_by_year PARTITION (p2024sp0)
UNION ALL SELECT 'p2024sp1', COUNT(*) FROM orders_by_year PARTITION (p2024sp1)
UNION ALL SELECT 'p2025',    COUNT(*) FROM orders_by_year PARTITION (p2025)
UNION ALL SELECT 'pmax',     COUNT(*) FROM orders_by_year PARTITION (pmax);

-- 6. Pruning: the optimizer reads only partitions that can hold matching rows; the
--    "partitions" column of EXPLAIN lists them. HASH on an integer prunes equality, IN
--    lists and short ranges; KEY prunes equality and IN only.
-- show: prune_hash_equality
EXPLAIN SELECT * FROM events_hash WHERE id = 42;

-- show: prune_hash_small_range
EXPLAIN SELECT * FROM events_hash WHERE id BETWEEN 41 AND 42;

-- show: prune_key_equality
EXPLAIN SELECT * FROM sessions_key WHERE session_id = 'sess-0042';

-- No condition on the partitioning column: every partition is read.
-- show: no_pruning
EXPLAIN SELECT * FROM sessions_key WHERE user_id = 3;

-- Range plus subpartitions: a year condition prunes to one range partition (both of its
-- subpartitions); adding the order id narrows it to one subpartition.
-- show: prune_year
EXPLAIN SELECT * FROM orders_by_year WHERE order_date >= DATE '2025-01-01' AND order_date < DATE '2026-01-01';

-- show: prune_year_and_id
EXPLAIN SELECT * FROM orders_by_year WHERE order_date = DATE '2025-01-21' AND order_id = 21;

-- check: pruned_query_result
SELECT order_id, customer_id, status FROM orders_by_year
WHERE order_date >= DATE '2025-01-01' AND order_date < DATE '2026-01-01'
ORDER BY order_id;

-- 7. information_schema.PARTITIONS.TABLE_ROWS is an InnoDB estimate, refreshed by
--    ANALYZE TABLE and cached for information_schema_stats_expiry seconds. Fine for a
--    dashboard, not for exact counts (use COUNT(*) ... PARTITION (...) as above).
ANALYZE TABLE events_hash, sessions_key;
SET SESSION information_schema_stats_expiry = 0;

-- show: table_rows_estimates
SELECT table_name, partition_name, table_rows
FROM information_schema.PARTITIONS
WHERE table_schema = DATABASE() AND table_name IN ('events_hash', 'sessions_key')
ORDER BY table_name, partition_ordinal_position;
