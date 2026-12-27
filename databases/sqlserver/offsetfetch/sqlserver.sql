-- TOP, OFFSET ... FETCH and keyset paging (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sqlserver/offsetfetch DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../../sql/seed/sqlserver.sql,sqlserver.sql
--
-- SQL Server has two ways to limit rows: its own TOP (n) and, since 2012, the standard
-- OFFSET ... FETCH. TOP has extras (WITH TIES, PERCENT, use in UPDATE/DELETE);
-- OFFSET ... FETCH is made for paging. Neither has a meaning without ORDER BY: "the first
-- 5 rows" of an unordered set are whatever rows the plan happens to produce first.

-- 1. TOP (n). Write the parentheses: TOP 5 still works for literals, but TOP (@n) and
--    TOP (expression) need them, and in INSERT/UPDATE/DELETE they are required.
-- check: top_n
SELECT TOP (5) first_name, salary
FROM employees
ORDER BY salary DESC, emp_id;

-- 2. WITH TIES returns the extra rows that tie with the last one on the ORDER BY
--    columns. Meera and Tom both earn 150000, so "top 5 earners" is really 6 people.
--    WITH TIES only looks at ORDER BY, so do not add a tie-breaker column here.
-- check: top_with_ties
SELECT TOP (5) WITH TIES first_name, salary
FROM employees
ORDER BY salary DESC;

-- 3. TOP (n) PERCENT rounds UP: 10 percent of 20 employees is 2, 12 percent (2.4) is 3.
-- check: top_percent
SELECT TOP (12) PERCENT first_name, salary
FROM employees
ORDER BY salary DESC, emp_id;

GO

-- A variable as the limit.
-- check: top_variable
DECLARE @n INT = 2;
SELECT TOP (@n) customer_name FROM customers ORDER BY signup_date DESC, customer_id;
GO

-- 4. OFFSET ... FETCH: skip n rows, return the next m. ORDER BY is mandatory; without it
--    the statement does not even parse.
-- expect-error
SELECT order_id FROM orders OFFSET 0 ROWS FETCH NEXT 5 ROWS ONLY;
GO

-- Page 3 with 5 rows per page: OFFSET (page - 1) * size.
-- check: page_3
SELECT order_id, order_date, status
FROM orders
ORDER BY order_date, order_id
OFFSET 10 ROWS FETCH NEXT 5 ROWS ONLY;

GO

-- With parameters, plus the total number of rows for the "page 3 of 5" label. The
-- COUNT(*) OVER () is computed before OFFSET removes rows, so it is the full total.
-- check: page_with_total
DECLARE @page INT = 5, @size INT = 5;
SELECT order_id, order_date,
       COUNT(*) OVER () AS total_rows,
       (COUNT(*) OVER () + @size - 1) / @size AS total_pages
FROM orders
ORDER BY order_date, order_id
OFFSET (@page - 1) * @size ROWS FETCH NEXT @size ROWS ONLY;
GO

-- 5. A unique ORDER BY. Order by a column with duplicates (status) and the order inside
--    each duplicate group is up to the plan, so the same row can show up on page 1 AND
--    page 2 while another never shows up. Always end the ORDER BY with a unique key.
--    TOP and OFFSET have the same problem; here the fixed version:
-- check: deterministic_pages
SELECT status, order_id
FROM orders
ORDER BY status, order_id
OFFSET 0 ROWS FETCH NEXT 6 ROWS ONLY;

-- 6. Keyset (seek) paging. OFFSET 100000 makes the server produce and throw away 100 000
--    rows to return 20, and the cost grows with every page. Keyset paging remembers the
--    last row of the previous page and asks for rows AFTER it, which an index on the
--    sort key answers with a seek, the same cost for page 1 and page 5000. It also does
--    not skip or repeat rows when other rows are inserted meanwhile. The price: no
--    "jump to page 37", only next/previous.
--    Mind how the condition is written. The textbook form
--        order_date > @d OR (order_date = @d AND order_id > @id)
--    is right but, with variables or parameters, SQL Server scans the index from its first
--    row and tests every row it passes: no cheaper than OFFSET. Say first where to start,
--    order_date >= @d AND (...), and it seeks there. On 1 000 000 rows, a page in the
--    middle: 1 185 page reads with the textbook form, 3 with the added bound.
CREATE INDEX ix_orders_date_id ON orders (order_date, order_id);

-- First page: plain TOP.
-- check: keyset_page_1
SELECT TOP (5) order_id, order_date
FROM orders
ORDER BY order_date, order_id;

GO

-- Next page: the client sends back the last (order_date, order_id) it saw.
-- check: keyset_page_2
DECLARE @last_date DATE = '2024-03-05', @last_id INT = 5;
SELECT TOP (5) order_id, order_date
FROM orders
WHERE order_date >= @last_date                              -- where the seek starts
  AND (order_date > @last_date OR order_id > @last_id)      -- past the last row of that date
ORDER BY order_date, order_id;
GO

-- Previous page: reverse the comparison and the sort, then flip the result back.
-- check: keyset_previous_page
DECLARE @first_date DATE = '2024-03-18', @first_id INT = 6;
SELECT order_id, order_date
FROM (SELECT TOP (5) order_id, order_date
      FROM orders
      WHERE order_date <= @first_date
        AND (order_date < @first_date OR order_id < @first_id)
      ORDER BY order_date DESC, order_id DESC) AS prev
ORDER BY order_date, order_id;
GO

-- The two ways to write the condition, on a table big enough to matter: 100 000 orders,
-- the page after row 50 000.
SELECT value AS order_id, DATEADD(MINUTE, value / 3, CAST('2024-01-01' AS DATETIME2(0))) AS placed_at
INTO big_orders FROM GENERATE_SERIES(1, 100000);
CREATE UNIQUE CLUSTERED INDEX ix_big_orders ON big_orders (placed_at, order_id);
GO
EXEC sp_executesql N'SELECT TOP (5) order_id AS textbook_form FROM big_orders
WHERE placed_at > @d OR (placed_at = @d AND order_id > @id) ORDER BY placed_at, order_id',
    N'@d DATETIME2(0), @id INT', @d = '2024-01-12 13:46', @id = 50000;
EXEC sp_executesql N'SELECT TOP (5) order_id AS with_start FROM big_orders
WHERE placed_at >= @d AND (placed_at > @d OR order_id > @id) ORDER BY placed_at, order_id',
    N'@d DATETIME2(0), @id INT', @d = '2024-01-12 13:46', @id = 50000;
GO

-- check: keyset_condition_cost
SELECT CASE WHEN t.text LIKE '%textbook[_]form%' THEN 'textbook form' ELSE 'with >= start' END AS condition,
       CASE WHEN s.last_logical_reads < 10 THEN 'seeks to the page' ELSE 'reads every row before it' END AS cost
FROM sys.dm_exec_query_stats s
CROSS APPLY sys.dm_exec_sql_text(s.sql_handle) AS t
CROSS APPLY sys.dm_exec_query_plan(s.plan_handle) AS p
WHERE p.dbid = DB_ID() AND t.text LIKE '%FROM big[_]orders%' AND t.text NOT LIKE '%dm[_]exec%'
ORDER BY condition;
GO

-- 7. TOP in data changes: delete or update in chunks to keep each transaction (and the
--    log) small. TOP in DELETE/UPDATE takes no ORDER BY, so to choose WHICH rows, put the
--    TOP and ORDER BY in a CTE and delete through the CTE.
SELECT * INTO order_archive FROM orders;
GO

DECLARE @deleted INT = 1, @rounds INT = 0;
WHILE @deleted > 0
BEGIN
    DELETE TOP (10) FROM order_archive WHERE order_date < '2025-01-01';
    SET @deleted = @@ROWCOUNT;
    SET @rounds += 1;
END;
SELECT @rounds AS delete_rounds INTO chunk_result;
GO

-- 19 old orders in chunks of 10: rounds of 10, 9 and a last round that deletes 0.
-- check: chunked_delete
SELECT delete_rounds, (SELECT COUNT(*) FROM order_archive) AS rows_left FROM chunk_result;

-- The oldest 2 remaining orders get marked, chosen by ORDER BY inside the CTE.
WITH oldest AS (
    SELECT TOP (2) * FROM order_archive ORDER BY order_date, order_id
)
UPDATE oldest SET status = 'archived';

-- check: update_through_cte
SELECT order_id, status FROM order_archive ORDER BY order_date, order_id;
