-- Pivot and unpivot: rows to columns and back (PostgreSQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/pivot DB=postgresql   (from databases/)
-- By hand: psql -f ../seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- To PIVOT is to turn the distinct values of one column into columns of their own
-- (one row per date, one column per region); to UNPIVOT is the reverse. SQL needs to
-- know every output column when it parses the query, so the values that become columns
-- must be written out in the query. Doing it for values you do not know in advance needs
-- dynamic SQL (see the README).
-- PostgreSQL has no PIVOT keyword. The portable CASE + GROUP BY form below works
-- everywhere, and PostgreSQL's FILTER clause is a tidier spelling of it.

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

-- 3. The same pivot with the SQL-standard FILTER clause, which PostgreSQL supports
--    (Oracle does from 23.26.1, the 26ai release; MySQL and SQL Server do not). It reads as
--    "count the rows where ...".
--    Oracle and SQL Server use their PIVOT operator for this check.
-- check: status_by_year_native
SELECT EXTRACT(YEAR FROM order_date) AS order_year,
       COUNT(*) FILTER (WHERE status = 'delivered') AS delivered,
       COUNT(*) FILTER (WHERE status = 'shipped')   AS shipped,
       COUNT(*) FILTER (WHERE status = 'pending')   AS pending,
       COUNT(*) FILTER (WHERE status = 'cancelled') AS cancelled
FROM orders
GROUP BY EXTRACT(YEAR FROM order_date)
ORDER BY order_year;

-- 4. A revenue matrix: category by quarter of 2024. COALESCE turns the empty cells into 0
--    for a report; leave it out when "no sales" and "zero sales" must stay different.
--    (PostgreSQL's tablefunc extension also has crosstab(), which takes the source query
--    as a string; it needs CREATE EXTENSION and a column definition list, so most people
--    use the CASE or FILTER form.)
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
--    the column list; real code would build the whole CASE list the same way and run it
--    with EXECUTE in a PL/pgSQL function (the README explains why that has to be dynamic).
-- check: pivot_column_list
SELECT STRING_AGG(status, ', ' ORDER BY status) AS columns_needed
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

--    PostgreSQL's better way: a LATERAL VALUES list builds the rows from each table row
--    in one pass. Unlike UNPIVOT in Oracle and SQL Server it keeps the NULL target.
-- check: unpivot_keep_nulls
SELECT t.region, v.quarter, v.target
FROM quarterly_targets t
CROSS JOIN LATERAL (VALUES ('Q1', t.q1), ('Q2', t.q2), ('Q3', t.q3), ('Q4', t.q4)) AS v(quarter, target)
ORDER BY t.region, v.quarter;

--    Oracle's UNPIVOT (by default) and SQL Server's UNPIVOT (always) DROP rows whose value
--    is NULL. To get the same result here, filter them out.
-- check: unpivot_drop_nulls
SELECT t.region, v.quarter, v.target
FROM quarterly_targets t
CROSS JOIN LATERAL (VALUES ('Q1', t.q1), ('Q2', t.q2), ('Q3', t.q3), ('Q4', t.q4)) AS v(quarter, target)
WHERE v.target IS NOT NULL
ORDER BY t.region, v.quarter;

-- 7. A round trip: unpivot, then pivot back with CASE, gives the original table.
-- check: round_trip
SELECT region,
       MAX(CASE WHEN quarter = 'Q1' THEN target END) AS q1,
       MAX(CASE WHEN quarter = 'Q2' THEN target END) AS q2,
       MAX(CASE WHEN quarter = 'Q3' THEN target END) AS q3,
       MAX(CASE WHEN quarter = 'Q4' THEN target END) AS q4
FROM (SELECT t.region, v.quarter, v.target
      FROM quarterly_targets t
      CROSS JOIN LATERAL (VALUES ('Q1', t.q1), ('Q2', t.q2), ('Q3', t.q3), ('Q4', t.q4)) AS v(quarter, target)) long_form
GROUP BY region
ORDER BY region;

-- 8. A dynamic pivot: one column per status that exists TODAY, whatever they are. The
--    column list is built from the data, then the finished SQL is run with EXECUTE.
--    Here the generated SQL creates a view, so a plain SELECT can read the result.
--    format() with %L (quoted literal) and %I (quoted identifier) is what keeps a status
--    value like  x'); DROP TABLE orders; --  from becoming code: never glue raw data
--    into SQL text.
DO $$
DECLARE
    cols text;
BEGIN
    SELECT STRING_AGG(format('COUNT(*) FILTER (WHERE status = %L) AS %I', status, status),
                      ', ' ORDER BY status)
      INTO cols
      FROM (SELECT DISTINCT status FROM orders) s;
    EXECUTE format('CREATE VIEW status_pivot AS
                    SELECT EXTRACT(YEAR FROM order_date) AS order_year, %s
                    FROM orders
                    GROUP BY EXTRACT(YEAR FROM order_date)', cols);
END
$$;

-- check: dynamic_pivot
SELECT * FROM status_pivot ORDER BY order_year;
