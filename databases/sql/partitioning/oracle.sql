-- Partitioning: range, list and hash, pruning, adding and dropping partitions (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/partitioning DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
--
-- A partitioned table is one logical table stored as several physical pieces (segments),
-- chosen by a partition key. Queries that filter on the key read only the pieces they need
-- (pruning), and old data leaves by dropping a whole piece instead of DELETEing millions of
-- rows. Partitioning is an extra-cost option of Enterprise Edition; the Free edition used
-- here includes it.

-- 1. RANGE partitioning by date: each partition holds the rows below its VALUES LESS THAN
--    bound and at or above the previous partition's bound.
--    Unlike PostgreSQL, MySQL and SQL Server, Oracle accepts a primary key WITHOUT the
--    partition key: it builds a GLOBAL (non-partitioned) unique index. That works, but
--    dropping a partition then has to maintain the global index (UPDATE GLOBAL INDEXES).
CREATE TABLE orders_global (
    order_id   NUMBER(10) PRIMARY KEY,
    order_date DATE NOT NULL
)
PARTITION BY RANGE (order_date) (
    PARTITION p2025 VALUES LESS THAN (DATE '2026-01-01')
);

-- show: global_index
SELECT index_name, partitioned, uniqueness FROM user_indexes WHERE table_name = 'ORDERS_GLOBAL';

DROP TABLE orders_global PURGE;

-- With the partition key in the primary key, the index can be LOCAL: partitioned exactly
-- like the table, so each table partition has its own index partition.
CREATE TABLE orders_part (
    order_id    NUMBER(10)   NOT NULL,
    customer_id NUMBER(10)   NOT NULL,
    order_date  DATE         NOT NULL,
    status      VARCHAR2(20) NOT NULL,
    CONSTRAINT pk_orders_part PRIMARY KEY (order_id, order_date) USING INDEX LOCAL
)
PARTITION BY RANGE (order_date) (
    PARTITION p2024h1 VALUES LESS THAN (DATE '2024-07-01'),
    PARTITION p2024h2 VALUES LESS THAN (DATE '2025-01-01'),
    PARTITION p2025   VALUES LESS THAN (DATE '2026-01-01')
);

-- Rows are routed to the right partition automatically.
INSERT INTO orders_part SELECT order_id, customer_id, order_date, status FROM orders;
COMMIT;

-- Which partition holds which rows: a ROWID contains the data object id of the segment the
-- row is stored in, and USER_OBJECTS maps that id to the partition name. LEFT JOIN from
-- USER_TAB_PARTITIONS so empty partitions show up with 0.
-- check: range_rows_per_partition
SELECT LOWER(p.partition_name) AS partition_name, COUNT(t.data_obj) AS row_count,
       MIN(t.order_date) AS first_date, MAX(t.order_date) AS last_date
FROM user_tab_partitions p
JOIN user_objects o
  ON o.object_name = p.table_name AND o.subobject_name = p.partition_name
 AND o.object_type = 'TABLE PARTITION'
LEFT JOIN (SELECT DBMS_ROWID.ROWID_OBJECT(ROWID) AS data_obj, order_date FROM orders_part) t
  ON t.data_obj = o.data_object_id
WHERE p.table_name = 'ORDERS_PART'
GROUP BY p.partition_name
ORDER BY 1;

-- The catalog: names, positions and bounds (HIGH_VALUE is the LESS THAN expression).
-- show: range_bounds
SELECT partition_name, partition_position, high_value
FROM user_tab_partitions WHERE table_name = 'ORDERS_PART' ORDER BY partition_position;

-- The same answer, one partition at a time: PARTITION (name) reads only that segment.
-- show: one_partition
SELECT COUNT(*) AS rows_in_p2025 FROM orders_part PARTITION (p2025);

-- 2. Partition pruning: in the plan, PSTART/PSTOP give the partitions read (3 to 3 =
--    only p2025). KEY instead of a number means the partition is chosen at run time.
EXPLAIN PLAN FOR
SELECT COUNT(*) FROM orders_part WHERE order_date >= DATE '2025-01-01';

-- show: pruning_plan
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +PARTITION'));

-- Without a filter on the partition key: PARTITION RANGE ALL, every partition is read.
EXPLAIN PLAN FOR
SELECT COUNT(*) FROM orders_part WHERE customer_id = 1;

-- show: no_pruning_plan
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +PARTITION'));

-- check: pruned_query_result
SELECT COUNT(*) AS orders_2025 FROM orders_part WHERE order_date >= DATE '2025-01-01';

-- 3. A row above the last bound has nowhere to go: ORA-14400. A last partition
--    VALUES LESS THAN (MAXVALUE), or INTERVAL partitioning (section 8), would catch it.
-- expect-error
INSERT INTO orders_part VALUES (25, 10, DATE '2026-02-01', 'pending');

-- Adding a partition above the last bound is a metadata operation; one in the middle is
-- a SPLIT PARTITION.
ALTER TABLE orders_part ADD PARTITION p2026 VALUES LESS THAN (DATE '2027-01-01');

INSERT INTO orders_part VALUES (25, 10, DATE '2026-02-01', 'pending');
COMMIT;

-- Dropping a partition removes its rows at once. Dates before 2024-07-01 would now go into
-- p2024h2 (the lowest partition has no lower bound). UPDATE GLOBAL INDEXES keeps any
-- global index usable; local index partitions simply go with the table partition.
-- EXCHANGE PARTITION swaps a partition with a plain table (archive without copying).
ALTER TABLE orders_part DROP PARTITION p2024h1 UPDATE GLOBAL INDEXES;

-- check: range_after_add_and_drop
SELECT LOWER(p.partition_name) AS partition_name, COUNT(t.data_obj) AS row_count,
       MIN(t.order_date) AS first_date, MAX(t.order_date) AS last_date
FROM user_tab_partitions p
JOIN user_objects o
  ON o.object_name = p.table_name AND o.subobject_name = p.partition_name
 AND o.object_type = 'TABLE PARTITION'
LEFT JOIN (SELECT DBMS_ROWID.ROWID_OBJECT(ROWID) AS data_obj, order_date FROM orders_part) t
  ON t.data_obj = o.data_object_id
WHERE p.table_name = 'ORDERS_PART'
GROUP BY p.partition_name
ORDER BY 1;

-- 4. LIST partitioning: each partition holds named values of the key.
CREATE TABLE customers_part (
    customer_id   NUMBER(10)    NOT NULL,
    customer_name VARCHAR2(100) NOT NULL,
    country       VARCHAR2(50)  NOT NULL,
    CONSTRAINT pk_customers_part PRIMARY KEY (customer_id, country) USING INDEX LOCAL
)
PARTITION BY LIST (country) (
    PARTITION p_uk     VALUES ('UK'),
    PARTITION p_india  VALUES ('India'),
    PARTITION p_europe VALUES ('Germany', 'Norway')
);

INSERT INTO customers_part SELECT customer_id, customer_name, country FROM customers;
COMMIT;

-- check: list_rows_per_partition
SELECT LOWER(p.partition_name) AS partition_name, COUNT(t.data_obj) AS row_count
FROM user_tab_partitions p
JOIN user_objects o
  ON o.object_name = p.table_name AND o.subobject_name = p.partition_name
 AND o.object_type = 'TABLE PARTITION'
LEFT JOIN (SELECT DBMS_ROWID.ROWID_OBJECT(ROWID) AS data_obj FROM customers_part) t
  ON t.data_obj = o.data_object_id
WHERE p.table_name = 'CUSTOMERS_PART'
GROUP BY p.partition_name
ORDER BY 1;

-- 5. HASH partitioning spreads rows evenly by an internal hash of the key. Use a power of
--    two for the number of partitions, or the pieces come out uneven.
CREATE TABLE items_hash (
    order_id   NUMBER(10) NOT NULL,
    product_id NUMBER(10) NOT NULL,
    quantity   NUMBER(10) NOT NULL,
    CONSTRAINT pk_items_hash PRIMARY KEY (order_id, product_id) USING INDEX LOCAL
)
PARTITION BY HASH (order_id) (
    PARTITION items_h0, PARTITION items_h1, PARTITION items_h2, PARTITION items_h3
);

INSERT INTO items_hash SELECT order_id, product_id, quantity FROM order_items;
COMMIT;

-- Which rows land where depends on each database's hash function, so only the totals are
-- compared; the spread is shown.
-- check: hash_summary
SELECT (SELECT COUNT(*) FROM user_tab_partitions WHERE table_name = 'ITEMS_HASH') AS partitions,
       (SELECT COUNT(*) FROM items_hash) AS total_rows
FROM dual;

-- show: hash_spread
SELECT o.subobject_name AS partition_name, COUNT(*) AS row_count
FROM items_hash t
JOIN user_objects o ON o.data_object_id = DBMS_ROWID.ROWID_OBJECT(t.ROWID)
GROUP BY o.subobject_name
ORDER BY 1;

-- All items of one order share a hash value, so they live in the same partition, and an
-- equality filter on the key prunes to one partition.
-- check: hash_one_partition_per_key
SELECT MAX(parts) AS max_partitions_per_order
FROM (SELECT order_id, COUNT(DISTINCT DBMS_ROWID.ROWID_OBJECT(ROWID)) AS parts
      FROM items_hash GROUP BY order_id);

EXPLAIN PLAN FOR SELECT * FROM items_hash WHERE order_id = 7;

-- show: hash_pruning_plan
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC +PARTITION'));

-- 6. The catalog: every partitioned table, its type and how many partitions it has.
-- check: partitioned_tables
SELECT LOWER(table_name) AS table_name, partitioning_type, partition_count AS partitions
FROM user_part_tables
ORDER BY 1;

-- 7. A DEFAULT partition catches every value no other partition lists.
ALTER TABLE customers_part ADD PARTITION p_other VALUES (DEFAULT);
INSERT INTO customers_part VALUES (11, 'Lima Coffee', 'Peru');
COMMIT;

-- show: list_default_partition
SELECT o.subobject_name AS partition_name, t.customer_name, t.country
FROM customers_part t
JOIN user_objects o ON o.data_object_id = DBMS_ROWID.ROWID_OBJECT(t.ROWID)
WHERE t.country = 'Peru';

-- 8. INTERVAL partitioning (11g+): Oracle creates the next range partition by itself the
--    first time a row needs it, with a system name (SYS_Pnnn). No "no partition" errors and
--    no job to pre-create partitions.
CREATE TABLE sales_interval (
    sale_date DATE         NOT NULL,
    amount    NUMBER(10,2) NOT NULL
)
PARTITION BY RANGE (sale_date) INTERVAL (NUMTOYMINTERVAL(1, 'MONTH')) (
    PARTITION p_before_2025 VALUES LESS THAN (DATE '2025-01-01')
);

INSERT INTO sales_interval VALUES (DATE '2024-12-31', 10);
INSERT INTO sales_interval VALUES (DATE '2025-01-15', 20);
INSERT INTO sales_interval VALUES (DATE '2025-03-02', 30);
COMMIT;

-- show: interval_partitions
SELECT partition_name, partition_position, high_value, interval
FROM user_tab_partitions WHERE table_name = 'SALES_INTERVAL' ORDER BY partition_position;
