-- Partitioning: range, list and hash, pruning, adding and dropping partitions (PostgreSQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/partitioning DB=postgresql   (from databases/)
-- By hand: psql -f ../seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- A partitioned table is one logical table stored as several physical pieces, chosen by a
-- partition key. Queries that filter on the key read only the pieces they need (pruning),
-- and old data leaves by dropping a whole piece instead of DELETEing millions of rows.
-- PostgreSQL uses declarative partitioning (10+): the parent holds no rows, and every
-- partition is a real table created with PARTITION OF.

-- 1. RANGE partitioning by date: each partition holds an interval [FROM, TO).
--    A primary key (or any unique constraint) on a partitioned table must include the
--    partition key, because each partition can only check uniqueness within itself.
-- expect-error
CREATE TABLE orders_bad (
    order_id   INTEGER PRIMARY KEY,
    order_date DATE NOT NULL
) PARTITION BY RANGE (order_date);

CREATE TABLE orders_part (
    order_id    INTEGER     NOT NULL,
    customer_id INTEGER     NOT NULL,
    order_date  DATE        NOT NULL,
    status      VARCHAR(20) NOT NULL,
    CONSTRAINT pk_orders_part PRIMARY KEY (order_id, order_date)
) PARTITION BY RANGE (order_date);

CREATE TABLE p2024h1 PARTITION OF orders_part FOR VALUES FROM (MINVALUE) TO ('2024-07-01');
CREATE TABLE p2024h2 PARTITION OF orders_part FOR VALUES FROM ('2024-07-01') TO ('2025-01-01');
CREATE TABLE p2025   PARTITION OF orders_part FOR VALUES FROM ('2025-01-01') TO ('2026-01-01');

-- Rows are routed to the right partition automatically.
INSERT INTO orders_part SELECT order_id, customer_id, order_date, status FROM orders;

-- Which partition holds which rows: tableoid is the physical table a row lives in, and
-- pg_inherits lists the partitions (so empty ones show up with 0).
-- check: range_rows_per_partition
SELECT c.relname AS partition_name, COUNT(t.order_id) AS row_count,
       MIN(t.order_date) AS first_date, MAX(t.order_date) AS last_date
FROM pg_inherits i
JOIN pg_class c ON c.oid = i.inhrelid
LEFT JOIN orders_part t ON t.tableoid = c.oid
WHERE i.inhparent = 'orders_part'::regclass
GROUP BY c.relname
ORDER BY c.relname;

-- The bounds as the catalog stores them.
-- show: range_bounds
SELECT c.relname, pg_get_expr(c.relpartbound, c.oid) AS bounds
FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid
WHERE i.inhparent = 'orders_part'::regclass
ORDER BY c.relname;

-- 2. Partition pruning: a filter on the key reads only p2025 (the plan names one partition).
--    Pruning also works at run time for parameters and joins ("Subplans Removed").
-- show: pruning_plan
EXPLAIN (COSTS OFF)
SELECT COUNT(*) FROM orders_part WHERE order_date >= DATE '2025-01-01';

-- Without a filter on the partition key every partition is scanned.
-- show: no_pruning_plan
EXPLAIN (COSTS OFF)
SELECT COUNT(*) FROM orders_part WHERE customer_id = 1;

-- check: pruned_query_result
SELECT COUNT(*) AS orders_2025 FROM orders_part WHERE order_date >= DATE '2025-01-01';

-- 3. A row outside every range has nowhere to go (a DEFAULT partition would catch it).
-- expect-error
INSERT INTO orders_part VALUES (25, 10, DATE '2026-02-01', 'pending');

-- Adding a partition: just create the next one (often done ahead of time by a job,
-- or by the pg_partman extension).
CREATE TABLE p2026 PARTITION OF orders_part FOR VALUES FROM ('2026-01-01') TO ('2027-01-01');

INSERT INTO orders_part VALUES (25, 10, DATE '2026-02-01', 'pending');

-- Dropping a partition: archive the oldest half-year in one cheap metadata operation.
-- DETACH first (CONCURRENTLY avoids blocking queries, PostgreSQL 14+), then DROP or keep
-- the detached table as an archive.
ALTER TABLE orders_part DETACH PARTITION p2024h1;
DROP TABLE p2024h1;

-- check: range_after_add_and_drop
SELECT c.relname AS partition_name, COUNT(t.order_id) AS row_count,
       MIN(t.order_date) AS first_date, MAX(t.order_date) AS last_date
FROM pg_inherits i
JOIN pg_class c ON c.oid = i.inhrelid
LEFT JOIN orders_part t ON t.tableoid = c.oid
WHERE i.inhparent = 'orders_part'::regclass
GROUP BY c.relname
ORDER BY c.relname;

-- 4. LIST partitioning: each partition holds named values of the key.
CREATE TABLE customers_part (
    customer_id   INTEGER      NOT NULL,
    customer_name VARCHAR(100) NOT NULL,
    country       VARCHAR(50)  NOT NULL,
    CONSTRAINT pk_customers_part PRIMARY KEY (customer_id, country)
) PARTITION BY LIST (country);

CREATE TABLE p_uk     PARTITION OF customers_part FOR VALUES IN ('UK');
CREATE TABLE p_india  PARTITION OF customers_part FOR VALUES IN ('India');
CREATE TABLE p_europe PARTITION OF customers_part FOR VALUES IN ('Germany', 'Norway');

INSERT INTO customers_part SELECT customer_id, customer_name, country FROM customers;

-- check: list_rows_per_partition
SELECT c.relname AS partition_name, COUNT(t.customer_id) AS row_count
FROM pg_inherits i
JOIN pg_class c ON c.oid = i.inhrelid
LEFT JOIN customers_part t ON t.tableoid = c.oid
WHERE i.inhparent = 'customers_part'::regclass
GROUP BY c.relname
ORDER BY c.relname;

-- 5. HASH partitioning spreads rows evenly by a hash of the key: no natural ranges, just
--    smaller pieces (and parallel work). Every partition is MODULUS m, REMAINDER r.
CREATE TABLE items_hash (
    order_id   INTEGER NOT NULL,
    product_id INTEGER NOT NULL,
    quantity   INTEGER NOT NULL,
    CONSTRAINT pk_items_hash PRIMARY KEY (order_id, product_id)
) PARTITION BY HASH (order_id);

CREATE TABLE items_h0 PARTITION OF items_hash FOR VALUES WITH (MODULUS 4, REMAINDER 0);
CREATE TABLE items_h1 PARTITION OF items_hash FOR VALUES WITH (MODULUS 4, REMAINDER 1);
CREATE TABLE items_h2 PARTITION OF items_hash FOR VALUES WITH (MODULUS 4, REMAINDER 2);
CREATE TABLE items_h3 PARTITION OF items_hash FOR VALUES WITH (MODULUS 4, REMAINDER 3);

INSERT INTO items_hash SELECT order_id, product_id, quantity FROM order_items;

-- Which rows land where depends on each database's hash function, so only the totals are
-- compared; the spread is shown.
-- check: hash_summary
SELECT (SELECT COUNT(*) FROM pg_inherits WHERE inhparent = 'items_hash'::regclass) AS partitions,
       (SELECT COUNT(*) FROM items_hash) AS total_rows;

-- show: hash_spread
SELECT tableoid::regclass AS partition_name, COUNT(*) AS row_count
FROM items_hash GROUP BY tableoid ORDER BY 1;

-- All items of one order share a hash value, so they live in the same partition, and an
-- equality filter on the key prunes to one partition.
-- check: hash_one_partition_per_key
SELECT MAX(parts) AS max_partitions_per_order
FROM (SELECT order_id, COUNT(DISTINCT tableoid) AS parts FROM items_hash GROUP BY order_id) q;

-- show: hash_pruning_plan
EXPLAIN (COSTS OFF) SELECT * FROM items_hash WHERE order_id = 7;

-- 6. The catalog: every partitioned table, its strategy (r = range, l = list, h = hash)
--    and how many partitions it has.
-- check: partitioned_tables
SELECT c.relname AS table_name,
       CASE p.partstrat WHEN 'r' THEN 'RANGE' WHEN 'l' THEN 'LIST' WHEN 'h' THEN 'HASH' END
           AS partitioning_type,
       (SELECT COUNT(*) FROM pg_inherits i WHERE i.inhparent = c.oid) AS partitions
FROM pg_partitioned_table p
JOIN pg_class c ON c.oid = p.partrelid
WHERE c.relnamespace = current_schema()::regnamespace
ORDER BY c.relname;

-- 7. A DEFAULT partition catches every value no other partition lists (PostgreSQL 11+).
--    Keep it small: adding a partition later must scan it for rows that now belong elsewhere.
CREATE TABLE p_other PARTITION OF customers_part DEFAULT;
INSERT INTO customers_part VALUES (11, 'Lima Coffee', 'Peru');

-- show: list_default_partition
SELECT tableoid::regclass AS partition_name, customer_name, country
FROM customers_part WHERE country = 'Peru';
