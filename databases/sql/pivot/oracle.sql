-- Pivot and unpivot: rows to columns and back (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/pivot DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
--
-- To PIVOT is to turn the distinct values of one column into columns of their own
-- (one row per date, one column per region); to UNPIVOT is the reverse. SQL needs to
-- know every output column when it parses the query, so the values that become columns
-- must be written out in the query. Doing it for values you do not know in advance needs
-- dynamic SQL (see the README).
-- Oracle (11g+) has PIVOT and UNPIVOT operators; the portable CASE + GROUP BY form
-- below works too.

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

-- 3. The PIVOT operator. It groups by every column of its input that is NOT named in
--    the PIVOT clause, so feed it a subquery with exactly the columns you need (a stray
--    order_id would give one row per order). The IN list must be literals: Oracle has to
--    know the output columns at parse time. COUNT(*) of a missing combination is 0.
-- check: status_by_year_native
SELECT order_year, delivered, shipped, pending, cancelled
FROM (SELECT EXTRACT(YEAR FROM order_date) AS order_year, status FROM orders)
PIVOT (COUNT(*) FOR status IN ('delivered' AS delivered, 'shipped' AS shipped,
                               'pending' AS pending, 'cancelled' AS cancelled))
ORDER BY order_year;

-- 4. A revenue matrix: category by quarter of 2024. COALESCE turns the empty cells into 0
--    for a report; leave it out when "no sales" and "zero sales" must stay different.
--    TO_CHAR(date, 'Q') is the quarter as text ('1' to '4').
-- check: revenue_by_quarter
SELECT p.category,
       COALESCE(SUM(CASE WHEN TO_CHAR(o.order_date, 'Q') = '1' THEN oi.quantity * oi.unit_price END), 0) AS q1,
       COALESCE(SUM(CASE WHEN TO_CHAR(o.order_date, 'Q') = '2' THEN oi.quantity * oi.unit_price END), 0) AS q2,
       COALESCE(SUM(CASE WHEN TO_CHAR(o.order_date, 'Q') = '3' THEN oi.quantity * oi.unit_price END), 0) AS q3,
       COALESCE(SUM(CASE WHEN TO_CHAR(o.order_date, 'Q') = '4' THEN oi.quantity * oi.unit_price END), 0) AS q4
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p     ON p.product_id = oi.product_id
WHERE o.order_date >= DATE '2024-01-01' AND o.order_date < DATE '2025-01-01'
GROUP BY p.category
ORDER BY p.category;

-- 5. A dynamic pivot starts by asking the data which columns it needs. This query builds
--    the column list; pattern 8 builds the PIVOT IN list the same way and runs it.
-- check: pivot_column_list
SELECT LISTAGG(status, ', ') WITHIN GROUP (ORDER BY status) AS columns_needed
FROM (SELECT DISTINCT status FROM orders);

-- 6. Unpivot: a wide table with one column per quarter, turned into one row per quarter.
--    South has no Q4 target yet (NULL).
CREATE TABLE quarterly_targets (
    region VARCHAR(20) PRIMARY KEY,
    q1 INTEGER, q2 INTEGER, q3 INTEGER, q4 INTEGER
);
INSERT INTO quarterly_targets VALUES ('North', 1000, 1100, 1200, 1500);
INSERT INTO quarterly_targets VALUES ('South', 800, 850, 900, NULL);
COMMIT;

--    The portable way: one SELECT per column, glued with UNION ALL. It reads the table
--    once per column, which is fine for small tables and works everywhere.
-- check: unpivot_union_all
SELECT region, 'Q1' AS quarter, q1 AS target FROM quarterly_targets
UNION ALL SELECT region, 'Q2', q2 FROM quarterly_targets
UNION ALL SELECT region, 'Q3', q3 FROM quarterly_targets
UNION ALL SELECT region, 'Q4', q4 FROM quarterly_targets
ORDER BY region, quarter;

--    The UNPIVOT operator: "target FOR quarter IN (column AS label, ...)" makes one row
--    per listed column, the value in target and the label in quarter. By default it
--    EXCLUDES rows whose value is NULL; INCLUDE NULLS keeps them.
-- check: unpivot_keep_nulls
SELECT region, quarter, target
FROM quarterly_targets
UNPIVOT INCLUDE NULLS (target FOR quarter IN (q1 AS 'Q1', q2 AS 'Q2', q3 AS 'Q3', q4 AS 'Q4'))
ORDER BY region, quarter;

--    The default (EXCLUDE NULLS): South's missing Q4 target silently disappears.
-- check: unpivot_drop_nulls
SELECT region, quarter, target
FROM quarterly_targets
UNPIVOT (target FOR quarter IN (q1 AS 'Q1', q2 AS 'Q2', q3 AS 'Q3', q4 AS 'Q4'))
ORDER BY region, quarter;

-- 7. A round trip: UNPIVOT, then PIVOT back, gives the original table. MAX is the
--    aggregate because there is exactly one value per cell.
-- check: round_trip
SELECT region, q1, q2, q3, q4
FROM (SELECT region, quarter, target
      FROM quarterly_targets
      UNPIVOT INCLUDE NULLS (target FOR quarter IN (q1 AS 'Q1', q2 AS 'Q2', q3 AS 'Q3', q4 AS 'Q4')))
PIVOT (MAX(target) FOR quarter IN ('Q1' AS q1, 'Q2' AS q2, 'Q3' AS q3, 'Q4' AS q4))
ORDER BY region;

-- 8. A dynamic pivot: one column per status that exists TODAY, whatever they are. The
--    IN list is built from the data with LISTAGG, and EXECUTE IMMEDIATE runs the finished
--    statement; here it creates a view so a plain SELECT can read the result.
--    DBMS_ASSERT.ENQUOTE_LITERAL makes each value a safe string literal and
--    DBMS_ASSERT.ENQUOTE_NAME a safe column name: never glue raw data into SQL text.
--    (Oracle also has PIVOT XML ... IN (ANY), which is dynamic but returns one XML column.)
DECLARE
    cols VARCHAR2(4000);
BEGIN
    SELECT LISTAGG(DBMS_ASSERT.ENQUOTE_LITERAL(status) || ' AS ' || DBMS_ASSERT.ENQUOTE_NAME(status, FALSE), ', ')
               WITHIN GROUP (ORDER BY status)
      INTO cols
      FROM (SELECT DISTINCT status FROM orders);
    EXECUTE IMMEDIATE
        'CREATE VIEW status_pivot AS
         SELECT * FROM (SELECT EXTRACT(YEAR FROM order_date) AS order_year, status FROM orders)
         PIVOT (COUNT(*) FOR status IN (' || cols || '))';
END;
/

-- check: dynamic_pivot
SELECT * FROM status_pivot ORDER BY order_year;
