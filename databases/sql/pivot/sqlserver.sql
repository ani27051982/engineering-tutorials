-- Pivot and unpivot: rows to columns and back (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/pivot DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--
-- To PIVOT is to turn the distinct values of one column into columns of their own
-- (one row per date, one column per region); to UNPIVOT is the reverse. SQL needs to
-- know every output column when it parses the query, so the values that become columns
-- must be written out in the query. Doing it for values you do not know in advance needs
-- dynamic SQL (see the README).
-- SQL Server (2005+) has PIVOT and UNPIVOT operators and CROSS APPLY (VALUES ...); the
-- portable CASE + GROUP BY form below works too. T-SQL has no DATE '...' literal and no
-- EXTRACT: YEAR(d) and DATEPART(quarter, d) instead.

-- 1. The portable pivot: GROUP BY the row key, and one conditional aggregate per output
--    column. A CASE without ELSE yields NULL for other rows, which SUM ignores, so each
--    column only adds up its own region. North sold nothing on the 4th and 5th: NULL,
--    not 0, which is honest ("no data") but often wanted as 0 (pattern 3).
-- check: sales_by_region
SELECT sale_date,
       SUM(CASE WHEN region = 'North' THEN amount END) AS north,
       SUM(CASE WHEN region = 'South' THEN amount END) AS south
FROM daily_sales
WHERE sale_date <= '2025-01-05'
GROUP BY sale_date
ORDER BY sale_date;

-- 2. Counting instead of summing: orders per status per year. COUNT(CASE ...) counts the
--    non-NULL results, so each column counts only its status, and missing combinations
--    are 0, never NULL.
-- check: status_by_year
SELECT YEAR(order_date) AS order_year,
       COUNT(CASE WHEN status = 'delivered' THEN 1 END) AS delivered,
       COUNT(CASE WHEN status = 'shipped'   THEN 1 END) AS shipped,
       COUNT(CASE WHEN status = 'pending'   THEN 1 END) AS pending,
       COUNT(CASE WHEN status = 'cancelled' THEN 1 END) AS cancelled,
       COUNT(*) AS total
FROM orders
GROUP BY YEAR(order_date)
ORDER BY order_year;

-- 3. The PIVOT operator. It groups by every column of its input that is NOT named in
--    the PIVOT clause, so feed it a derived table with exactly the columns you need (a
--    stray order_id would give one row per order). The IN list names the output columns
--    in [brackets] and must be fixed in the query. COUNT of a missing combination is 0.
-- check: status_by_year_native
SELECT order_year, [delivered], [shipped], [pending], [cancelled]
FROM (SELECT YEAR(order_date) AS order_year, status FROM orders) src
PIVOT (COUNT(status) FOR status IN ([delivered], [shipped], [pending], [cancelled])) p
ORDER BY order_year;

-- 4. A revenue matrix: category by quarter of 2024. COALESCE turns the empty cells into 0
--    for a report; leave it out when "no sales" and "zero sales" must stay different.
-- check: revenue_by_quarter
SELECT p.category,
       COALESCE(SUM(CASE WHEN DATEPART(quarter, o.order_date) = 1 THEN oi.quantity * oi.unit_price END), 0) AS q1,
       COALESCE(SUM(CASE WHEN DATEPART(quarter, o.order_date) = 2 THEN oi.quantity * oi.unit_price END), 0) AS q2,
       COALESCE(SUM(CASE WHEN DATEPART(quarter, o.order_date) = 3 THEN oi.quantity * oi.unit_price END), 0) AS q3,
       COALESCE(SUM(CASE WHEN DATEPART(quarter, o.order_date) = 4 THEN oi.quantity * oi.unit_price END), 0) AS q4
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p     ON p.product_id = oi.product_id
WHERE o.order_date >= '2024-01-01' AND o.order_date < '2025-01-01'
GROUP BY p.category
ORDER BY p.category;

-- 5. A dynamic pivot starts by asking the data which columns it needs. This query builds
--    the column list; pattern 8 builds the PIVOT IN list the same way and runs it.
--    (STRING_AGG ... WITHIN GROUP needs SQL Server 2017+.)
-- check: pivot_column_list
SELECT STRING_AGG(status, ', ') WITHIN GROUP (ORDER BY status) AS columns_needed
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

--    SQL Server's better way: CROSS APPLY (VALUES ...) builds the rows from each table
--    row in one pass, and unlike UNPIVOT it keeps the NULL target. It is also the only
--    form that can unpivot columns of different types (with a CAST in the VALUES list).
-- check: unpivot_keep_nulls
SELECT t.region, v.quarter, v.target
FROM quarterly_targets t
CROSS APPLY (VALUES ('Q1', t.q1), ('Q2', t.q2), ('Q3', t.q3), ('Q4', t.q4)) AS v(quarter, target)
ORDER BY t.region, v.quarter;

--    The UNPIVOT operator: "target FOR quarter IN (columns)" makes one row per listed
--    column. It ALWAYS drops rows whose value is NULL (there is no INCLUDE NULLS), all
--    listed columns must have the same type, and quarter holds the column NAME ('q1'),
--    hence the UPPER to match the other forms.
-- check: unpivot_drop_nulls
SELECT region, UPPER(quarter) AS quarter, target
FROM quarterly_targets
UNPIVOT (target FOR quarter IN (q1, q2, q3, q4)) u
ORDER BY region, quarter;

-- 7. A round trip: unpivot with CROSS APPLY, then PIVOT back, gives the original table.
--    MAX is the aggregate because there is exactly one value per cell.
-- check: round_trip
SELECT region, [Q1] AS q1, [Q2] AS q2, [Q3] AS q3, [Q4] AS q4
FROM (SELECT t.region, v.quarter, v.target
      FROM quarterly_targets t
      CROSS APPLY (VALUES ('Q1', t.q1), ('Q2', t.q2), ('Q3', t.q3), ('Q4', t.q4)) AS v(quarter, target)) long_form
PIVOT (MAX(target) FOR quarter IN ([Q1], [Q2], [Q3], [Q4])) p
ORDER BY region;
GO

-- 8. A dynamic pivot: one column per status that exists TODAY, whatever they are. The
--    IN list is built from the data with STRING_AGG, glued into a statement and run with
--    sp_executesql. QUOTENAME wraps each value in [brackets] (doubling any ] inside), so
--    a status like  x]); DROP TABLE orders; --  stays a name: never glue raw data into SQL
--    text. Variables live for one batch, so the whole block is one GO batch.
-- check: dynamic_pivot
DECLARE @cols NVARCHAR(MAX), @sql NVARCHAR(MAX);
SELECT @cols = STRING_AGG(QUOTENAME(status), ', ') WITHIN GROUP (ORDER BY status)
FROM (SELECT DISTINCT status FROM orders) s;
SET @sql = N'SELECT order_year, ' + @cols + N'
FROM (SELECT YEAR(order_date) AS order_year, status FROM orders) src
PIVOT (COUNT(status) FOR status IN (' + @cols + N')) p
ORDER BY order_year;';
EXEC sp_executesql @sql;
GO
