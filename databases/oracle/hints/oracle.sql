-- Execution plans, optimizer statistics and hints (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=oracle/hints DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../../sql/seed/oracle.sql, then @oracle.sql.
--
-- Oracle's cost-based optimizer picks a plan from statistics: how many rows a table has,
-- how many distinct values a column has, how the values are spread. EXPLAIN PLAN stores
-- the plan it would use in PLAN_TABLE and DBMS_XPLAN formats it. A hint is a comment
-- that starts with a plus sign, /*+ ... */, and tells the optimizer to take a certain
-- path. Plans depend on version, statistics and data, so in this lesson the plans are
-- only printed; the checks compare the query results, which must not change with the plan.
-- That is the point of the lesson: a hint changes HOW, never WHAT.

-- A fact table big enough for plans to matter: 50 000 sales over 500 customers.
CREATE TABLE sales_facts (
    sale_id     NUMBER       PRIMARY KEY,
    customer_id NUMBER       NOT NULL,
    product_id  NUMBER       NOT NULL,
    sale_date   DATE         NOT NULL,
    amount      NUMBER(10,2) NOT NULL
);

INSERT INTO sales_facts
SELECT LEVEL,
       MOD(LEVEL, 500) + 1,
       MOD(LEVEL, 10) + 1,
       DATE '2024-01-01' + MOD(LEVEL, 366),
       MOD(LEVEL * 37, 1000) + 0.5
FROM dual CONNECT BY LEVEL <= 50000;

CREATE TABLE big_customers (
    customer_id NUMBER PRIMARY KEY,
    segment     VARCHAR2(10) NOT NULL
);
INSERT INTO big_customers
SELECT LEVEL, CASE WHEN MOD(LEVEL, 50) = 0 THEN 'key' ELSE 'standard' END
FROM dual CONNECT BY LEVEL <= 500;
COMMIT;

CREATE INDEX ix_sales_customer ON sales_facts (customer_id);

-- 1. Statistics. Oracle gathers them automatically in a nightly maintenance window, and
--    (since 12c) during CREATE TABLE AS SELECT and direct-path loads, but not after a
--    normal INSERT like ours. Without them it guesses with dynamic sampling. After a big
--    load, gather them yourself. The defaults (AUTO_SAMPLE_SIZE, histograms where the
--    workload needs them) are right for almost everyone.
BEGIN
    DBMS_STATS.GATHER_TABLE_STATS(ownname => USER, tabname => 'SALES_FACTS', cascade => TRUE);
    DBMS_STATS.GATHER_TABLE_STATS(ownname => USER, tabname => 'BIG_CUSTOMERS');
END;
/

-- num_rows is exact for tables this size; distinct counts are what the optimizer uses
-- to estimate "customer_id = :x returns 50000 / 500 = 100 rows".
-- check: table_statistics
SELECT table_name, num_rows FROM user_tables
WHERE table_name IN ('SALES_FACTS', 'BIG_CUSTOMERS')
ORDER BY table_name;

-- check: column_statistics
SELECT column_name, num_distinct
FROM user_tab_col_statistics
WHERE table_name = 'SALES_FACTS' AND column_name IN ('CUSTOMER_ID', 'PRODUCT_ID')
ORDER BY column_name;

-- 2. EXPLAIN PLAN + DBMS_XPLAN.DISPLAY. Read the plan from the most indented line
--    outwards; Rows is the optimizer's estimate, Cost its relative price.
--    Surprise: 100 rows out of 50 000 and the optimizer still picks a full scan. The
--    100 rows of one customer are spread over every block of the table (customer_id is
--    MOD(sale_id, 500)), so the index would lead to ~100 single-block reads, more than a
--    multiblock scan of the whole small table. The index's CLUSTERING_FACTOR, close to
--    the number of rows instead of the number of blocks, is what tells it so.
EXPLAIN PLAN SET STATEMENT_ID = 'by_customer' FOR
SELECT SUM(amount) FROM sales_facts WHERE customer_id = 42;

-- show: plan_default
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY('PLAN_TABLE', 'by_customer', 'TYPICAL'));

-- show: clustering_factor
SELECT i.index_name, i.clustering_factor, t.blocks, t.num_rows
FROM user_indexes i JOIN user_tables t ON t.table_name = i.table_name
WHERE i.index_name = 'IX_SALES_CUSTOMER';

-- check: total_customer_42
SELECT COUNT(*) AS sales, SUM(amount) AS total FROM sales_facts WHERE customer_id = 42;

-- 3. FULL forces a full table scan, INDEX forces an index. The table is named by its
--    ALIAS in the hint when the query uses one: FULL(s), not FULL(sales_facts).
EXPLAIN PLAN SET STATEMENT_ID = 'full' FOR
SELECT /*+ FULL(s) */ SUM(amount) FROM sales_facts s WHERE customer_id = 42;

-- show: plan_full_hint
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY('PLAN_TABLE', 'full', 'BASIC +ROWS +COST'));

-- Same answer, different path.
-- check: total_with_full_hint
SELECT /*+ FULL(s) */ COUNT(*) AS sales, SUM(amount) AS total FROM sales_facts s WHERE customer_id = 42;

-- An unselective filter (every other row): the optimizer rightly prefers a full scan.
-- Forcing the index makes it visit the table 25 000 times, one block at a time.
EXPLAIN PLAN SET STATEMENT_ID = 'forced_index' FOR
SELECT /*+ INDEX(s ix_sales_customer) */ SUM(amount) FROM sales_facts s WHERE customer_id > 250;

-- show: plan_index_hint
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY('PLAN_TABLE', 'forced_index', 'BASIC +ROWS +COST'));

-- check: total_with_index_hint
SELECT /*+ INDEX(s ix_sales_customer) */ COUNT(*) AS sales, SUM(amount) AS total
FROM sales_facts s WHERE customer_id > 250;

-- 4. Join hints. LEADING(c s) fixes the join order (customers first), USE_NL(s) asks for
--    a nested loop into sales (good when few driving rows meet an index), USE_HASH(s) for
--    a hash join (good for big unsorted sets). Hints that cannot be honoured together are
--    silently dropped, which is why they need checking in the plan.
EXPLAIN PLAN SET STATEMENT_ID = 'nl' FOR
SELECT /*+ LEADING(c s) USE_NL(s) INDEX(s ix_sales_customer) */ c.segment, SUM(s.amount)
FROM big_customers c JOIN sales_facts s ON s.customer_id = c.customer_id
WHERE c.segment = 'key'
GROUP BY c.segment;

-- show: plan_nested_loops
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY('PLAN_TABLE', 'nl', 'BASIC +ROWS'));

EXPLAIN PLAN SET STATEMENT_ID = 'hash' FOR
SELECT /*+ LEADING(c s) USE_HASH(s) */ c.segment, SUM(s.amount)
FROM big_customers c JOIN sales_facts s ON s.customer_id = c.customer_id
GROUP BY c.segment;

-- show: plan_hash_join
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY('PLAN_TABLE', 'hash', 'BASIC +ROWS'));

-- check: join_nested_loops
SELECT /*+ LEADING(c s) USE_NL(s) INDEX(s ix_sales_customer) */ c.segment, COUNT(*) AS sales, SUM(s.amount) AS total
FROM big_customers c JOIN sales_facts s ON s.customer_id = c.customer_id
WHERE c.segment = 'key'
GROUP BY c.segment;

-- check: join_hash
SELECT /*+ LEADING(c s) USE_HASH(s) */ c.segment, COUNT(*) AS sales, SUM(s.amount) AS total
FROM big_customers c JOIN sales_facts s ON s.customer_id = c.customer_id
GROUP BY c.segment
ORDER BY c.segment;

-- 5. PARALLEL(s 4) asks for a degree of parallelism of 4. Oracle Database Free does not
--    include parallel execution, so here the plan stays serial; on Enterprise Edition
--    the plan gains PX COORDINATOR / PX BLOCK ITERATOR lines and the scan is split
--    between parallel server processes. Parallel queries are for big scans in reporting,
--    not for OLTP.
EXPLAIN PLAN SET STATEMENT_ID = 'px' FOR
SELECT /*+ PARALLEL(s 4) */ product_id, SUM(amount) FROM sales_facts s GROUP BY product_id;

-- show: plan_parallel
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY('PLAN_TABLE', 'px', 'BASIC +PARALLEL'));

-- check: totals_per_product
SELECT /*+ PARALLEL(s 4) */ product_id, COUNT(*) AS sales, SUM(amount) AS total
FROM sales_facts s
GROUP BY product_id
ORDER BY product_id;

-- 6. A hint with a typo, a wrong alias or a missing index is NOT an error: it is
--    ignored without a word. Since 19c the HINT_REPORT format says which hints were used
--    and which were not (and why).
EXPLAIN PLAN SET STATEMENT_ID = 'typo' FOR
SELECT /*+ INDEX(sales_facts ix_sales_customer) FULLL(s) */ SUM(amount) FROM sales_facts s WHERE customer_id = 42;

-- show: hint_report
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY('PLAN_TABLE', 'typo', 'BASIC +HINT_REPORT'));

-- 7. Estimated versus actual rows. EXPLAIN PLAN only predicts. To see what really
--    happened, run the query with GATHER_PLAN_STATISTICS and read the cursor's plan with
--    DISPLAY_CURSOR: E-Rows (estimate) next to A-Rows (actual). A big gap between the two
--    is the usual root cause of a bad plan, and the fix is better statistics (histograms,
--    extended statistics), not a hint.
-- check: actual_run
SELECT /*+ GATHER_PLAN_STATISTICS */ COUNT(*) AS key_sales
FROM sales_facts s JOIN big_customers c ON c.customer_id = s.customer_id
WHERE c.segment = 'key';

-- Here the estimate for segment = 'key' is 250 rows (500 rows / 2 distinct values)
-- while the real number is 10: the values are skewed and there is no histogram yet.
-- show: actual_vs_estimated
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY_CURSOR(NULL, NULL, 'ALLSTATS LAST'));

-- A frequency histogram on the skewed column fixes the estimate (normally the automatic
-- job adds it once the column shows up in WHERE clauses; here we ask for it).
BEGIN
    DBMS_STATS.GATHER_TABLE_STATS(ownname => USER, tabname => 'BIG_CUSTOMERS',
                                  method_opt => 'FOR COLUMNS segment SIZE 254');
END;
/

-- check: histogram
SELECT column_name, num_distinct, histogram
FROM user_tab_col_statistics
WHERE table_name = 'BIG_CUSTOMERS' AND column_name = 'SEGMENT';

-- check: actual_run_after_histogram
SELECT /*+ GATHER_PLAN_STATISTICS */ COUNT(*) AS key_sales
FROM sales_facts s JOIN big_customers c ON c.customer_id = s.customer_id
WHERE c.segment = 'key';

-- Now E-Rows for BIG_CUSTOMERS is 10, matching A-Rows.
-- show: estimate_after_histogram
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY_CURSOR(NULL, NULL, 'ALLSTATS LAST'));

-- Why hints are a last resort:
--  * they freeze one plan while the data keeps changing; the hint that helped at 10 000
--    rows hurts at 10 million;
--  * they are ignored silently when an index is renamed or an alias changes;
--  * they hide the real problem (missing or stale statistics, a missing index, a
--    function on an indexed column, an implicit type conversion).
-- Fix those first. If you must pin a plan without touching application code, use a SQL
-- plan baseline (DBMS_SPM) or a SQL patch (DBMS_SQLDIAG.CREATE_SQL_PATCH) instead.
