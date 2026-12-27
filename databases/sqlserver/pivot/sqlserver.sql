-- PIVOT, UNPIVOT and dynamic PIVOT (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sqlserver/pivot DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../../sql/seed/sqlserver.sql,sqlserver.sql
--
-- PIVOT turns the distinct values of one column into columns (rows -> columns), with an
-- aggregate filling the cells; UNPIVOT does the reverse (columns -> rows). SQL Server
-- has had both operators since 2005 (Oracle has them too since 11g; PostgreSQL and
-- MySQL do not, and use SUM(CASE ...) or FILTER instead). The catch: the list of new
-- columns must be written in the query, so a list that depends on the data needs
-- dynamic SQL (section 6).

-- A view with the facts we pivot: revenue per line, with country, category and quarter.
CREATE VIEW sales_lines AS
SELECT o.order_id,
       c.country,
       p.category,
       CONCAT('Q', DATEPART(QUARTER, o.order_date)) AS qtr,
       YEAR(o.order_date)                          AS yr,
       oi.quantity * oi.unit_price                 AS revenue
FROM orders o
JOIN customers c   ON c.customer_id = o.customer_id
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p    ON p.product_id = oi.product_id
WHERE o.status <> 'cancelled';
GO

-- 1. The basic PIVOT: 2024 revenue per category, one column per quarter.
--    FOR qtr IN ([Q1], ...) lists the values that become columns (as identifiers, so in
--    brackets); SUM(revenue) fills each cell. Every source column that is neither
--    aggregated nor pivoted (here: category) becomes the row grouping.
-- check: pivot_quarters
SELECT category, [Q1], [Q2], [Q3], [Q4]
FROM (SELECT category, qtr, revenue FROM sales_lines WHERE yr = 2024) AS src
PIVOT (SUM(revenue) FOR qtr IN ([Q1], [Q2], [Q3], [Q4])) AS pvt
ORDER BY category;

-- 2. The number one PIVOT mistake: pivoting a source with extra columns. order_id is
--    neither aggregated nor pivoted, so it silently becomes part of the grouping and
--    you get one row per category AND order, mostly NULLs. Always pivot from a derived
--    table or CTE that selects exactly the columns you need.
-- check: pivot_extra_column_trap
SELECT COUNT(*) AS rows_returned
FROM (SELECT order_id, category, qtr, revenue FROM sales_lines WHERE yr = 2024) AS src
PIVOT (SUM(revenue) FOR qtr IN ([Q1], [Q2], [Q3], [Q4])) AS pvt;

-- 3. Missing combinations are NULL, not 0 (no row to aggregate). Wrap the pivoted
--    columns in ISNULL in the outer select list; a row total is just an addition.
-- check: pivot_countries_with_zeros
SELECT country,
       ISNULL([Books], 0)       AS books,
       ISNULL([Electronics], 0) AS electronics,
       ISNULL([Home], 0)        AS home,
       ISNULL([Books], 0) + ISNULL([Electronics], 0) + ISNULL([Home], 0) AS total
FROM (SELECT country, category, revenue FROM sales_lines) AS src
PIVOT (SUM(revenue) FOR category IN ([Books], [Electronics], [Home])) AS pvt
ORDER BY total DESC, country;

-- 4. PIVOT takes exactly one aggregate. For two (revenue AND number of orders per
--    category) use conditional aggregation, which also works on every database and is
--    often easier to read. This returns the same revenue as section 3, plus counts.
-- check: conditional_aggregation
SELECT country,
       SUM(CASE WHEN category = 'Books'       THEN revenue ELSE 0 END) AS books,
       SUM(CASE WHEN category = 'Electronics' THEN revenue ELSE 0 END) AS electronics,
       SUM(CASE WHEN category = 'Home'        THEN revenue ELSE 0 END) AS home,
       COUNT(DISTINCT order_id)                                        AS orders
FROM sales_lines
GROUP BY country
ORDER BY SUM(revenue) DESC, country;

-- 5. UNPIVOT: columns back to rows. A quarterly table as a spreadsheet would store it:
SELECT category, [Q1], [Q2], [Q3], [Q4]
INTO quarterly
FROM (SELECT category, qtr, revenue FROM sales_lines WHERE yr = 2024) AS src
PIVOT (SUM(revenue) FOR qtr IN ([Q1], [Q2], [Q3], [Q4])) AS pvt;

-- Books sold nothing in Q3 2024, so that cell is NULL (see section 1).

-- UNPIVOT names the new value column (revenue) and the new name column (qtr). Two
-- rules: all unpivoted columns must have the same type and length, and NULL cells are
-- dropped silently. Books has three rows, not four.
-- check: unpivot
SELECT category, qtr, revenue
FROM quarterly
UNPIVOT (revenue FOR qtr IN ([Q1], [Q2], [Q3], [Q4])) AS u
ORDER BY category, qtr;

-- CROSS APPLY (VALUES ...) does the same and keeps the NULL (see the apply lesson).
-- check: unpivot_with_values_keeps_nulls
SELECT q.category, v.qtr, v.revenue
FROM quarterly q
CROSS APPLY (VALUES ('Q1', q.[Q1]), ('Q2', q.[Q2]), ('Q3', q.[Q3]), ('Q4', q.[Q4])) AS v (qtr, revenue)
WHERE q.category = 'Books'
ORDER BY v.qtr;

-- PIVOT then UNPIVOT is not a round trip: the aggregate cannot be undone, and
-- UNPIVOT cannot tell a NULL that PIVOT produced from one that was there.
GO

-- 6. Dynamic PIVOT. When the column values are not known in advance (new categories, a
--    new year), build the IN list from the data. STRING_AGG (2017+) with QUOTENAME makes
--    a safe, bracketed, comma separated list in one step; WITHIN GROUP fixes the column
--    order. Then run the statement with sp_executesql, passing the filter as a real
--    parameter. QUOTENAME is what keeps a category named "x]; DROP TABLE ..." harmless.
-- check: dynamic_pivot
DECLARE @cols NVARCHAR(MAX), @select_cols NVARCHAR(MAX), @sql NVARCHAR(MAX);

SELECT @cols        = STRING_AGG(QUOTENAME(category), N', ') WITHIN GROUP (ORDER BY category),
       @select_cols = STRING_AGG(N'ISNULL(' + QUOTENAME(category) + N', 0) AS ' + QUOTENAME(LOWER(category)), N', ')
                      WITHIN GROUP (ORDER BY category)
FROM (SELECT DISTINCT category FROM products) AS c;

SET @sql = N'
SELECT yr, ' + @select_cols + N'
FROM (SELECT yr, category, revenue FROM sales_lines WHERE yr >= @from_year) AS src
PIVOT (SUM(revenue) FOR category IN (' + @cols + N')) AS pvt
ORDER BY yr;';

EXEC sp_executesql @sql, N'@from_year INT', @from_year = 2024;
GO

-- The generated column list, for reference.
-- check: generated_column_list
SELECT STRING_AGG(QUOTENAME(category), N', ') WITHIN GROUP (ORDER BY category) AS in_list
FROM (SELECT DISTINCT category FROM products) AS c;

-- A new category shows up as a new column the next time the dynamic query runs.
INSERT INTO products VALUES (11, 'Data Visualisation Course', 'Training', 300);
INSERT INTO order_items VALUES (24, 11, 1, 300);
GO

-- check: dynamic_pivot_new_column
DECLARE @cols NVARCHAR(MAX), @sql NVARCHAR(MAX);
SELECT @cols = STRING_AGG(QUOTENAME(category), N', ') WITHIN GROUP (ORDER BY category)
FROM (SELECT DISTINCT category FROM products) AS c;
SET @sql = N'SELECT * FROM (SELECT yr, category, revenue FROM sales_lines) AS src
PIVOT (SUM(revenue) FOR category IN (' + @cols + N')) AS pvt ORDER BY yr;';
EXEC sp_executesql @sql;
GO
