-- Partitioning: interval, reference, automatic list, pruning, partition exchange (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=oracle/partitioning DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../../sql/seed/oracle.sql, then @oracle.sql.
--          Partitioning is included in Oracle Database Free; on Enterprise Edition it is a
--          separately licensed option, so check before using it at work.
--
-- A partitioned table is one table to SQL and many segments on disk, one per partition.
-- Queries that filter on the partition key read only the partitions they need
-- ("partition pruning"), and maintenance works on a whole partition at a time: drop a
-- month of old data in a second instead of a huge DELETE, or swap in a month loaded
-- elsewhere. Oracle's partitioning is the richest of the big databases; this lesson
-- covers the kinds that need no manual upkeep.

-- 1. Interval partitioning: a RANGE partitioned table where Oracle creates the next
--    partition by itself the first time a row arrives for it. You define one starting
--    partition (the "transition point") and the interval. No more nightly job to add
--    next month's partition, and no more ORA-14400 when someone forgets.
CREATE TABLE orders_p (
    order_id    NUMBER(10)   NOT NULL,
    customer_id NUMBER(10)   NOT NULL,
    order_date  DATE         NOT NULL,
    status      VARCHAR2(20) NOT NULL,
    CONSTRAINT pk_orders_p PRIMARY KEY (order_id)
)
PARTITION BY RANGE (order_date)
INTERVAL (NUMTOYMINTERVAL(1, 'MONTH'))
(PARTITION p_before_2024 VALUES LESS THAN (DATE '2024-01-01'));

-- Only the starting partition exists so far.
-- check: partitions_before_load
SELECT COUNT(*) AS partitions FROM user_tab_partitions WHERE table_name = 'ORDERS_P';

-- The seed's orders run from January 2024 to March 2025: 15 months.
INSERT INTO orders_p SELECT order_id, customer_id, order_date, status FROM orders;
COMMIT;

-- 1 starting partition + 15 created automatically. INTERVAL = 'YES' marks them.
-- check: partitions_after_load
SELECT interval, COUNT(*) AS partitions
FROM user_tab_partitions
WHERE table_name = 'ORDERS_P'
GROUP BY interval
ORDER BY interval;

-- The automatic partitions get system names (SYS_P1234), which differ on every run, so
-- refer to them by a value instead: PARTITION FOR (date). The upper bound of each
-- partition is in HIGH_VALUE (a LONG; 23ai adds HIGH_VALUE_CLOB and HIGH_VALUE_JSON).
-- show: partition_names
SELECT partition_position, partition_name, interval, DBMS_LOB.SUBSTR(high_value_clob, 80, 1) AS high_value
FROM user_tab_partitions
WHERE table_name = 'ORDERS_P'
ORDER BY partition_position;

-- check: rows_in_one_partition
SELECT order_id, order_date
FROM orders_p PARTITION FOR (DATE '2024-03-15')
ORDER BY order_id;

-- Gather statistics so NUM_ROWS per partition is filled in.
BEGIN
    DBMS_STATS.GATHER_TABLE_STATS(USER, 'ORDERS_P');
END;
/

-- check: rows_per_partition
SELECT partition_position, num_rows
FROM user_tab_partitions
WHERE table_name = 'ORDERS_P'
ORDER BY partition_position;

-- 2. Partition pruning. The plan's Pstart/Pstop columns show which partitions are read:
--    a filter on order_date reads one partition; a filter on status reads all of them
--    (PARTITION RANGE ALL). Use KEY when the value is only known at run time (binds).
EXPLAIN PLAN SET STATEMENT_ID = 'pruned' FOR
SELECT COUNT(*) FROM orders_p WHERE order_date >= DATE '2024-11-01' AND order_date < DATE '2024-12-01';

-- show: plan_pruned
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY('PLAN_TABLE', 'pruned', 'BASIC +PARTITION'));

-- The same information, checkable: the partition range operation and its bounds.
-- check: pruning_in_plan
SELECT operation, options, partition_start, partition_stop
FROM plan_table
WHERE statement_id = 'pruned' AND operation LIKE 'PARTITION%';

EXPLAIN PLAN SET STATEMENT_ID = 'all' FOR
SELECT COUNT(*) FROM orders_p WHERE status = 'pending';

-- check: no_pruning_in_plan
SELECT operation, options
FROM plan_table
WHERE statement_id = 'all' AND operation LIKE 'PARTITION%';

-- 3. Local indexes are partitioned the same way as their table, one index partition per
--    table partition, and Oracle keeps that true as interval partitions appear. The
--    primary key index above is global (it must be: order_id is not the partition key).
CREATE INDEX ix_orders_p_customer ON orders_p (customer_id) LOCAL;

-- check: local_index_partitions
SELECT index_name, partitioning_type, locality,
       (SELECT COUNT(*) FROM user_ind_partitions p WHERE p.index_name = i.index_name) AS partitions
FROM user_part_indexes i
WHERE table_name = 'ORDERS_P'
ORDER BY index_name;

-- 4. Reference partitioning: the child table inherits the parent's partitioning through
--    a foreign key, without having the parent's partition key column. Every order line
--    lands in the partition of its order, new interval partitions of the parent appear
--    in the child too, and partition-wise joins become possible. The foreign key column
--    must be NOT NULL.
CREATE TABLE order_items_p (
    order_id   NUMBER(10)   NOT NULL,
    product_id NUMBER(10)   NOT NULL,
    quantity   NUMBER(10)   NOT NULL,
    unit_price NUMBER(10,2) NOT NULL,
    CONSTRAINT pk_order_items_p PRIMARY KEY (order_id, product_id),
    CONSTRAINT fk_items_p_order FOREIGN KEY (order_id) REFERENCES orders_p (order_id)
)
PARTITION BY REFERENCE (fk_items_p_order);

INSERT INTO order_items_p SELECT order_id, product_id, quantity, unit_price FROM order_items;
COMMIT;

-- check: reference_partitions
SELECT table_name, partitioning_type, interval, ref_ptn_constraint_name
FROM user_part_tables
WHERE table_name IN ('ORDERS_P', 'ORDER_ITEMS_P')
ORDER BY table_name;

-- An order from a month that had no partition yet creates one in BOTH tables.
INSERT INTO orders_p VALUES (25, 4, DATE '2025-06-10', 'pending');
INSERT INTO order_items_p VALUES (25, 3, 1, 120);
COMMIT;

-- check: child_follows_parent
SELECT table_name, COUNT(*) AS partitions
FROM user_tab_partitions
WHERE table_name IN ('ORDERS_P', 'ORDER_ITEMS_P')
GROUP BY table_name
ORDER BY table_name;

-- The lines of March 2024 orders, read from the child partition "for" a date the child
-- does not even have as a column: the partition is found through the parent.
-- check: child_partition_rows
SELECT oi.order_id, oi.product_id, oi.quantity
FROM order_items_p oi
JOIN orders_p o ON o.order_id = oi.order_id
WHERE o.order_date >= DATE '2024-03-01' AND o.order_date < DATE '2024-04-01'
ORDER BY oi.order_id, oi.product_id;

-- 5. Automatic list partitioning (12.2+): LIST partitions where a new value creates its
--    own partition, the list version of interval partitioning.
CREATE TABLE customers_p (
    customer_id   NUMBER(10)    PRIMARY KEY,
    customer_name VARCHAR2(100) NOT NULL,
    country       VARCHAR2(50)  NOT NULL
)
PARTITION BY LIST (country) AUTOMATIC
(PARTITION p_uk VALUES ('UK'));

INSERT INTO customers_p SELECT customer_id, customer_name, country FROM customers;
COMMIT;

-- check: automatic_list
SELECT DBMS_LOB.SUBSTR(high_value_clob, 40, 1) AS country_list,
       CASE WHEN partition_name = 'P_UK' THEN 'defined' ELSE 'automatic' END AS created
FROM user_tab_partitions
WHERE table_name = 'CUSTOMERS_P'
ORDER BY 1;

-- 6. Partition exchange: swap the segment of a partition with the segment of an
--    ordinary table. Only data dictionary entries change, so the swap itself takes the
--    same time for ten rows or ten billion. Two options decide whether that stays so:
--    * WITHOUT VALIDATION trusts you that every row fits the partition. A row that does not
--      is taken in and then missing from queries that prune. The default, WITH VALIDATION,
--      reads the rows and refuses (ORA-14099). Here the incoming table is empty.
--    * UPDATE GLOBAL INDEXES keeps the primary key index usable, entry by entry: for
--      1 000 000 rows 0.7 s going out and 1.5 s coming in, against 0.1 s without it. A
--      table with only local indexes avoids that.
--    Typical uses: load and index a month in a staging table and
--    swap it in, or swap an old month out into an archive table.
--    CREATE TABLE ... FOR EXCHANGE WITH TABLE (12.2+) builds a staging table with exactly
--    the matching columns, but without the primary key. That is enough here, where the
--    archive table is empty. A staging table with rows needs the key first (ORA-14097
--    otherwise): ALTER TABLE ... ADD PRIMARY KEY (customer_id) DISABLE VALIDATE.
--    We archive the customers of Norway this way.
CREATE TABLE customers_archive FOR EXCHANGE WITH TABLE customers_p;

ALTER TABLE customers_p EXCHANGE PARTITION FOR ('Norway') WITH TABLE customers_archive
    WITHOUT VALIDATION UPDATE GLOBAL INDEXES;

-- The Norway partition is now empty and its row lives in the archive table.
-- check: after_exchange
SELECT (SELECT COUNT(*) FROM customers_p WHERE country = 'Norway') AS norway_in_table,
       (SELECT COUNT(*) FROM customers_archive)                    AS rows_in_archive,
       (SELECT COUNT(*) FROM customers_p)                          AS rows_in_table
FROM dual;

-- 7. Purging by partition. Dropping the January 2024 partition removes its rows without
--    a DELETE (no undo, no redo per row), and UPDATE GLOBAL INDEXES keeps the global
--    primary key index usable. Partition maintenance on a reference-partitioned parent
--    cascades: the matching ORDER_ITEMS_P partition is dropped with it.
ALTER TABLE orders_p DROP PARTITION FOR (DATE '2024-01-15') UPDATE GLOBAL INDEXES;

-- check: after_purge
SELECT (SELECT COUNT(*) FROM orders_p)      AS orders_left,
       (SELECT MIN(order_date) FROM orders_p) AS first_order,
       (SELECT COUNT(*) FROM order_items_p) AS lines_left,
       (SELECT COUNT(*) FROM user_tab_partitions WHERE table_name = 'ORDER_ITEMS_P') AS child_partitions
FROM dual;

-- check: pk_index_still_valid
SELECT index_name, status FROM user_indexes WHERE index_name = 'PK_ORDERS_P';
