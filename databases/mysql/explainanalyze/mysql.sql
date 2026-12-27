-- Reading MySQL execution plans: EXPLAIN in three formats, EXPLAIN ANALYZE, optimizer
-- hints and invisible indexes
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=mysql/explainanalyze DB=mysql   (from databases/)
-- By hand: mysql -u root -p lesson_db < ../../sql/seed/mysql.sql, then the same with mysql.sql.
--
-- EXPLAIN shows the plan the optimizer chose without running the query; EXPLAIN ANALYZE runs
-- it and reports what actually happened (rows and time per step). Plans depend on table
-- statistics, versions and settings, so every plan below is printed (-- show:) and only
-- the query RESULTS are checked: a hint or an index must change the plan, never the answer.

-- Two tables big enough for the optimizer to care: 50 stores and 20,000 sales. Neither
-- join column is indexed yet. The data is generated from a counter, so it is identical on
-- every run.
SET SESSION cte_max_recursion_depth = 20000;

CREATE TABLE stores (
    store_id INT NOT NULL,
    region   VARCHAR(10) NOT NULL,
    city     VARCHAR(30) NOT NULL
);

INSERT INTO stores (store_id, region, city)
WITH RECURSIVE s (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM s WHERE n < 50)
SELECT n, ELT(1 + n % 4, 'North', 'South', 'East', 'West'), CONCAT('City ', n) FROM s;

CREATE TABLE sales (
    sale_id   INT PRIMARY KEY,
    store_id  INT NOT NULL,
    sale_date DATE NOT NULL,
    amount    DECIMAL(10, 2) NOT NULL
);

INSERT INTO sales (sale_id, store_id, sale_date, amount)
WITH RECURSIVE s (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM s WHERE n < 20000)
SELECT n, 1 + (n * 7) % 50, DATE '2025-01-01' + INTERVAL (n % 365) DAY, 10 + (n * 13) % 90 FROM s;

ANALYZE TABLE stores, sales;

-- 1. Traditional EXPLAIN: one row per table. Read type (ALL = full scan, ref/eq_ref = index
--    lookup, range, const), key (the index used), rows (estimated rows examined) and Extra.
--    With no usable index on either join column the join is a hash join (MySQL 8.0.18+):
--    build a hash table from the smaller input, probe it with the other ("Using join
--    buffer (hash join)" in Extra).
-- show: explain_traditional_no_index
EXPLAIN
SELECT st.region, SUM(sa.amount) AS total
FROM stores st JOIN sales sa ON sa.store_id = st.store_id
WHERE st.city = 'City 7'
GROUP BY st.region;

-- 2. FORMAT=TREE shows the iterator tree the executor really runs, innermost step last,
--    with estimated cost and rows per step.
-- show: explain_tree_no_index
EXPLAIN FORMAT=TREE
SELECT st.region, SUM(sa.amount) AS total
FROM stores st JOIN sales sa ON sa.store_id = st.store_id
WHERE st.city = 'City 7'
GROUP BY st.region;

-- 3. EXPLAIN ANALYZE executes the query and adds "actual time=first..last rows=N loops=L"
--    to every iterator. Compare estimated rows with actual rows to find bad estimates.
--    It really executes the query and takes as long as the query itself, so be careful
--    with slow queries on a busy production server.
-- show: explain_analyze_no_index
EXPLAIN ANALYZE
SELECT st.region, SUM(sa.amount) AS total
FROM stores st JOIN sales sa ON sa.store_id = st.store_id
WHERE st.city = 'City 7'
GROUP BY st.region;

-- check: total_for_city_7
SELECT st.region, SUM(sa.amount) AS total, COUNT(*) AS n
FROM stores st JOIN sales sa ON sa.store_id = st.store_id
WHERE st.city = 'City 7'
GROUP BY st.region;

-- 4. Add a primary key to stores and indexes on the join and filter columns: the plan
--    becomes a nested loop that finds the one store by city and then looks up only its
--    400 sales (type ref on idx_sales_store).
ALTER TABLE stores ADD PRIMARY KEY (store_id);
CREATE INDEX idx_sales_store ON sales (store_id);
CREATE INDEX idx_stores_city ON stores (city);

-- show: explain_tree_with_index
EXPLAIN FORMAT=TREE
SELECT st.region, SUM(sa.amount) AS total
FROM stores st JOIN sales sa ON sa.store_id = st.store_id
WHERE st.city = 'City 7'
GROUP BY st.region;

-- show: explain_analyze_with_index
EXPLAIN ANALYZE
SELECT st.region, SUM(sa.amount) AS total
FROM stores st JOIN sales sa ON sa.store_id = st.store_id
WHERE st.city = 'City 7'
GROUP BY st.region;

-- Same answer as before the index.
-- check: total_for_city_7_indexed
SELECT st.region, SUM(sa.amount) AS total, COUNT(*) AS n
FROM stores st JOIN sales sa ON sa.store_id = st.store_id
WHERE st.city = 'City 7'
GROUP BY st.region;

-- 5. FORMAT=JSON has the most detail (cost_info per table, used_columns, attached_condition).
--    EXPLAIN ... INTO @var (MySQL 8.1+) stores it in a variable so JSON functions can pick
--    out parts of it.
-- show: explain_json
EXPLAIN FORMAT=JSON
SELECT sale_id, amount FROM sales WHERE store_id = 7 AND sale_date >= DATE '2025-12-01';

EXPLAIN FORMAT=JSON INTO @plan
SELECT sale_id, amount FROM sales WHERE store_id = 7 AND sale_date >= DATE '2025-12-01';

-- show: explain_json_fields
SELECT JSON_EXTRACT(@plan, '$.query_block.cost_info.query_cost')  AS query_cost,
       JSON_EXTRACT(@plan, '$.query_block.table.access_type')     AS access_type,
       JSON_EXTRACT(@plan, '$.query_block.table.key')             AS index_used;

-- check: december_sales_store_7
SELECT COUNT(*) AS n, SUM(amount) AS total
FROM sales WHERE store_id = 7 AND sale_date >= DATE '2025-12-01';

-- 6. Optimizer hints live in a /*+ ... */ comment right after SELECT. They are scoped to
--    one query (unlike session settings) and ignored, with a warning, if they cannot apply.
--    NO_INDEX forbids an index; INDEX forces the choice among indexes (MySQL 8.0.20+).
-- show: hint_no_index
EXPLAIN FORMAT=TREE
SELECT /*+ NO_INDEX(sa idx_sales_store) */ COUNT(*) FROM sales sa WHERE sa.store_id = 7;

CREATE INDEX idx_sales_date ON sales (sale_date);

-- show: hint_force_index
EXPLAIN FORMAT=TREE
SELECT /*+ INDEX(sa idx_sales_date) */ COUNT(*) FROM sales sa
WHERE sa.store_id = 7 AND sa.sale_date >= DATE '2025-12-01';

-- check: hinted_count
SELECT /*+ INDEX(sa idx_sales_date) */ COUNT(*) AS n FROM sales sa
WHERE sa.store_id = 7 AND sa.sale_date >= DATE '2025-12-01';

-- 7. Join order hints: JOIN_ORDER(a, b) asks for a before b; JOIN_PREFIX / JOIN_SUFFIX fix
--    the start or the end. Leading with sales means scanning all 20,000 rows first.
-- show: hint_join_order_sales_first
EXPLAIN FORMAT=TREE
SELECT /*+ JOIN_ORDER(sa, st) */ st.region, COUNT(*) AS n
FROM stores st JOIN sales sa ON sa.store_id = st.store_id
WHERE st.city = 'City 7'
GROUP BY st.region;

-- check: join_order_same_result
SELECT /*+ JOIN_ORDER(sa, st) */ st.region, COUNT(*) AS n
FROM stores st JOIN sales sa ON sa.store_id = st.store_id
WHERE st.city = 'City 7'
GROUP BY st.region;

-- Other useful hints: BNL / NO_BNL (since 8.0.20 they switch hash joins on and off; the
-- older HASH_JOIN hint no longer has any effect), BKA / NO_BKA, MAX_EXECUTION_TIME(ms) for
-- SELECT, and SET_VAR(variable = value) to change a session variable for one statement.
-- check: set_var_hint
SELECT /*+ SET_VAR(sort_buffer_size = 1048576) MAX_EXECUTION_TIME(5000) */ COUNT(*) AS n
FROM sales WHERE amount > 95;

-- 8. Invisible indexes (MySQL 8.0+): the index is still maintained on every write, but the
--    optimizer ignores it. Use it to test "what if I dropped this index?" safely: making it
--    visible again is instant, re-creating a dropped index is not.
ALTER TABLE sales ALTER INDEX idx_sales_store INVISIBLE;

-- check: index_visibility
SELECT index_name, is_visible
FROM information_schema.STATISTICS
WHERE table_schema = DATABASE() AND table_name = 'sales' AND index_name <> 'PRIMARY'
ORDER BY index_name;

-- show: plan_with_invisible_index
EXPLAIN FORMAT=TREE SELECT COUNT(*) FROM sales WHERE store_id = 7;

-- A session can let the optimizer see invisible indexes, to test before switching back.
SET SESSION optimizer_switch = 'use_invisible_indexes=on';

-- show: plan_invisible_index_allowed
EXPLAIN FORMAT=TREE SELECT COUNT(*) FROM sales WHERE store_id = 7;

SET SESSION optimizer_switch = 'use_invisible_indexes=off';

-- An optimizer hint naming an invisible index is ignored (with a warning); the older
-- FORCE INDEX syntax naming it is an error.
-- check: count_store_7
SELECT /*+ INDEX(sales idx_sales_store) */ COUNT(*) AS n FROM sales WHERE store_id = 7;

-- expect-error
SELECT COUNT(*) FROM sales FORCE INDEX (idx_sales_store) WHERE store_id = 7;

-- The primary key can never be invisible.
-- expect-error
ALTER TABLE sales ALTER INDEX `PRIMARY` INVISIBLE;

ALTER TABLE sales ALTER INDEX idx_sales_store VISIBLE;

-- 9. Histograms give the optimizer the value distribution of a column that has no index
--    (for row estimates of WHERE conditions and join order). They are stored in the
--    data dictionary and refreshed only by ANALYZE TABLE ... UPDATE HISTOGRAM, unless the
--    statement ends with AUTO UPDATE (8.4+): then a plain ANALYZE TABLE refreshes them too.
ANALYZE TABLE sales UPDATE HISTOGRAM ON amount WITH 16 BUCKETS;

-- check: histogram_exists
SELECT column_name, JSON_UNQUOTE(JSON_EXTRACT(histogram, '$."histogram-type"')) AS histogram_type,
       JSON_EXTRACT(histogram, '$."number-of-buckets-specified"') AS buckets
FROM information_schema.COLUMN_STATISTICS
WHERE schema_name = DATABASE() AND table_name = 'sales';

-- show: estimate_with_histogram
EXPLAIN SELECT COUNT(*) FROM sales WHERE amount > 95;
