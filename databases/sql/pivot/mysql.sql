-- Pivot and unpivot: rows to columns and back (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/pivot DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql.
--
-- To PIVOT is to turn the distinct values of one column into columns of their own
-- (one row per date, one column per region); to UNPIVOT is the reverse. SQL needs to
-- know every output column when it parses the query, so the values that become columns
-- must be written out in the query. Doing it for values you do not know in advance needs
-- dynamic SQL (see the README).
-- MySQL has no PIVOT or UNPIVOT keyword and no FILTER clause: CASE + GROUP BY is the
-- way, plus two MySQL shortcuts shown below (boolean SUM and LATERAL VALUES ROW).

-- 1. The portable pivot: GROUP BY the row key, and one conditional aggregate per output
--    column. A CASE without ELSE yields NULL for other rows, which SUM ignores, so each
--    column only adds up its own region. North sold nothing on the 4th and 5th: NULL,
--    not 0, which is honest ("no data") but often wanted as 0 (pattern 3).
-- check: sales_by_region
SELECT sale_date,
       SUM(CASE WHEN region = 'North' THEN amount END) AS north,
       SUM(CASE WHEN region = 'South' THEN amount END) AS south
FROM daily_sales
WHERE sale_date <= DATE '2025-01-05'
GROUP BY sale_date
ORDER BY sale_date;

-- 2. Counting instead of summing: orders per status per year. COUNT(CASE ...) counts the
--    non-NULL results, so each column counts only its status, and missing combinations
--    are 0, never NULL.
-- check: status_by_year
SELECT EXTRACT(YEAR FROM order_date) AS order_year,
       COUNT(CASE WHEN status = 'delivered' THEN 1 END) AS delivered,
       COUNT(CASE WHEN status = 'shipped'   THEN 1 END) AS shipped,
       COUNT(CASE WHEN status = 'pending'   THEN 1 END) AS pending,
       COUNT(CASE WHEN status = 'cancelled' THEN 1 END) AS cancelled,
       COUNT(*) AS total
FROM orders
GROUP BY EXTRACT(YEAR FROM order_date)
ORDER BY order_year;

-- 3. A MySQL shortcut: a comparison is 1 or 0 in MySQL, so SUM(status = 'delivered')
--    counts the matching rows. Short, but MySQL-only (and SQLite); prefer CASE in code
--    that must move. Oracle and SQL Server use their PIVOT operator for this check.
-- check: status_by_year_native
SELECT EXTRACT(YEAR FROM order_date) AS order_year,
       SUM(status = 'delivered') AS delivered,
       SUM(status = 'shipped')   AS shipped,
       SUM(status = 'pending')   AS pending,
       SUM(status = 'cancelled') AS cancelled
FROM orders
GROUP BY EXTRACT(YEAR FROM order_date)
ORDER BY order_year;

-- 4. A revenue matrix: category by quarter of 2024. COALESCE turns the empty cells into 0
--    for a report; leave it out when "no sales" and "zero sales" must stay different.
-- check: revenue_by_quarter
SELECT p.category,
       COALESCE(SUM(CASE WHEN EXTRACT(QUARTER FROM o.order_date) = 1 THEN oi.quantity * oi.unit_price END), 0) AS q1,
       COALESCE(SUM(CASE WHEN EXTRACT(QUARTER FROM o.order_date) = 2 THEN oi.quantity * oi.unit_price END), 0) AS q2,
       COALESCE(SUM(CASE WHEN EXTRACT(QUARTER FROM o.order_date) = 3 THEN oi.quantity * oi.unit_price END), 0) AS q3,
       COALESCE(SUM(CASE WHEN EXTRACT(QUARTER FROM o.order_date) = 4 THEN oi.quantity * oi.unit_price END), 0) AS q4
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p     ON p.product_id = oi.product_id
WHERE o.order_date >= DATE '2024-01-01' AND o.order_date < DATE '2025-01-01'
GROUP BY p.category
ORDER BY p.category;

-- 5. A dynamic pivot starts by asking the data which columns it needs. This query builds
--    the column list; pattern 8 builds the whole CASE list the same way and runs it.
-- check: pivot_column_list
SELECT GROUP_CONCAT(status ORDER BY status SEPARATOR ', ') AS columns_needed
FROM (SELECT DISTINCT status FROM orders) s;

-- 6. Unpivot: a wide table with one column per quarter, turned into one row per quarter.
--    South has no Q4 target yet (NULL).
CREATE TABLE quarterly_targets (
    region VARCHAR(20) PRIMARY KEY,
    q1 INTEGER, q2 INTEGER, q3 INTEGER, q4 INTEGER
);
INSERT INTO quarterly_targets VALUES ('North', 1000, 1100, 1200, 1500);
INSERT INTO quarterly_targets VALUES ('South', 800, 850, 900, NULL);

--    The portable way: one SELECT per column, glued with UNION ALL. It reads the table
--    once per column, which is fine for small tables and works everywhere.
-- check: unpivot_union_all
SELECT region, 'Q1' AS quarter, q1 AS target FROM quarterly_targets
UNION ALL SELECT region, 'Q2', q2 FROM quarterly_targets
UNION ALL SELECT region, 'Q3', q3 FROM quarterly_targets
UNION ALL SELECT region, 'Q4', q4 FROM quarterly_targets
ORDER BY region, quarter;

--    MySQL's better way (8.0.19+ for VALUES, 8.0.14+ for LATERAL): a LATERAL table value
--    constructor builds the rows from each table row in one pass. MySQL spells each row
--    ROW(...). Unlike UNPIVOT in Oracle and SQL Server it keeps the NULL target.
-- check: unpivot_keep_nulls
SELECT t.region, v.quarter, v.target
FROM quarterly_targets t
CROSS JOIN LATERAL (VALUES ROW('Q1', t.q1), ROW('Q2', t.q2), ROW('Q3', t.q3), ROW('Q4', t.q4)) AS v(quarter, target)
ORDER BY t.region, v.quarter;

--    Oracle's UNPIVOT (by default) and SQL Server's UNPIVOT (always) DROP rows whose value
--    is NULL. Here the same result comes from the classic pre-LATERAL method: CROSS JOIN
--    every row with a small list of keys, pick the matching column with CASE, and filter
--    out the NULLs.
-- check: unpivot_drop_nulls
SELECT region, quarter, target
FROM (SELECT t.region,
             k.quarter,
             CASE k.quarter WHEN 'Q1' THEN t.q1 WHEN 'Q2' THEN t.q2
                            WHEN 'Q3' THEN t.q3 WHEN 'Q4' THEN t.q4 END AS target
      FROM quarterly_targets t
      CROSS JOIN (SELECT 'Q1' AS quarter UNION ALL SELECT 'Q2'
                  UNION ALL SELECT 'Q3' UNION ALL SELECT 'Q4') k) long_form
WHERE target IS NOT NULL
ORDER BY region, quarter;

-- 7. A round trip: unpivot, then pivot back with CASE, gives the original table.
--    The unpivot inside uses the CROSS JOIN method on purpose: on MySQL 8.4.13, the
--    version this lesson was tested with, the LATERAL VALUES form returned WRONG rows
--    when nested in a derived table that is then grouped (every region got the last
--    region's values). Test such queries on your own version before relying on them.
-- check: round_trip
SELECT region,
       MAX(CASE WHEN quarter = 'Q1' THEN target END) AS q1,
       MAX(CASE WHEN quarter = 'Q2' THEN target END) AS q2,
       MAX(CASE WHEN quarter = 'Q3' THEN target END) AS q3,
       MAX(CASE WHEN quarter = 'Q4' THEN target END) AS q4
FROM (SELECT t.region,
             k.quarter,
             CASE k.quarter WHEN 'Q1' THEN t.q1 WHEN 'Q2' THEN t.q2
                            WHEN 'Q3' THEN t.q3 WHEN 'Q4' THEN t.q4 END AS target
      FROM quarterly_targets t
      CROSS JOIN (SELECT 'Q1' AS quarter UNION ALL SELECT 'Q2'
                  UNION ALL SELECT 'Q3' UNION ALL SELECT 'Q4') k) long_form
GROUP BY region
ORDER BY region;

-- 8. A dynamic pivot: one column per status that exists TODAY, whatever they are. The
--    column list is built from the data into a user variable, glued into a statement and
--    run with PREPARE / EXECUTE. QUOTE() turns the value into a safe string literal and
--    the backticks (with any backtick inside doubled) make it a safe column name: never
--    glue raw data into SQL text. GROUP_CONCAT stops at group_concat_max_len (1024 bytes
--    by default): raise it for long column lists.
SET SESSION group_concat_max_len = 100000;
SET @cols = (
    SELECT GROUP_CONCAT(CONCAT('SUM(status = ', QUOTE(status), ') AS `', REPLACE(status, '`', '``'), '`')
                        ORDER BY status SEPARATOR ', ')
    FROM (SELECT DISTINCT status FROM orders) s
);
SET @sql = CONCAT('SELECT EXTRACT(YEAR FROM order_date) AS order_year, ', @cols,
                  ' FROM orders GROUP BY EXTRACT(YEAR FROM order_date) ORDER BY order_year');
PREPARE dynamic_pivot FROM @sql;

-- check: dynamic_pivot
EXECUTE dynamic_pivot;

DEALLOCATE PREPARE dynamic_pivot;
