-- Views, updatable views, WITH CHECK OPTION and materialized views (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/views DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--
-- A view is a stored SELECT: it holds no data and is run again every time you query it,
-- so it is always current. SQL Server's version of a materialized view is the INDEXED
-- VIEW: a view WITH SCHEMABINDING plus a unique clustered index, which stores the rows and
-- is maintained in the same transaction as every change, so it is never stale.
-- CREATE VIEW must be the only statement in its batch, hence the GO lines.

-- 1. A plain view hides a join (and the salary column) behind a simple name.
CREATE VIEW v_employee_directory AS
SELECT e.emp_id, e.first_name, e.last_name, e.job_title, d.dept_name, d.location
FROM employees e
LEFT JOIN departments d ON d.dept_id = e.dept_id;
GO

-- check: directory
SELECT first_name, last_name, dept_name, location
FROM v_employee_directory
WHERE location = 'Pune' OR dept_name IS NULL
ORDER BY emp_id;
GO

-- 2. An updatable view: one base table, no aggregates, DISTINCT, GROUP BY or set
--    operators. An UPDATE through it is rewritten into an UPDATE of employees.
CREATE VIEW v_engineering AS
SELECT emp_id, first_name, dept_id, salary
FROM employees
WHERE dept_id IN (6, 7);
GO

UPDATE v_engineering SET salary = salary + 5000 WHERE emp_id = 9;

-- check: raise_through_view
SELECT emp_id, first_name, salary FROM employees WHERE emp_id = 9;
GO

-- 3. The "disappearing row": without CHECK OPTION a view accepts rows that its own WHERE
--    clause then hides. The row lands in products but is invisible through v_books.
CREATE VIEW v_books AS
SELECT product_id, product_name, category, unit_price
FROM products
WHERE category = 'Books';
GO

INSERT INTO v_books (product_id, product_name, category, unit_price)
VALUES (11, 'Bookshelf', 'Home', 150);

-- check: disappearing_row
SELECT (SELECT COUNT(*) FROM v_books  WHERE product_id = 11) AS seen_in_view,
       (SELECT COUNT(*) FROM products WHERE product_id = 11) AS stored_in_table;
GO

-- 4. WITH CHECK OPTION: every row written through the view must satisfy its WHERE clause,
--    for INSERT and for UPDATE (you cannot move a row out of the view either).
CREATE VIEW v_books_checked AS
SELECT product_id, product_name, category, unit_price
FROM products
WHERE category = 'Books'
WITH CHECK OPTION;
GO

-- expect-error
INSERT INTO v_books_checked (product_id, product_name, category, unit_price)
VALUES (12, 'Lamp Shade', 'Home', 20);
GO

-- expect-error
UPDATE v_books_checked SET category = 'Home' WHERE product_id = 1;
GO

INSERT INTO v_books_checked (product_id, product_name, category, unit_price)
VALUES (13, 'SQL Cookbook', 'Books', 50);

-- check: books_after_check_option
SELECT product_id, product_name, unit_price FROM v_books_checked ORDER BY product_id;
GO

-- 5. A view with GROUP BY is read-only: which product row would "cheapest = 1" change?
CREATE VIEW v_category_summary AS
SELECT category, COUNT(*) AS products, MIN(unit_price) AS cheapest
FROM products
GROUP BY category;
GO

-- expect-error
UPDATE v_category_summary SET cheapest = 1 WHERE category = 'Books';
GO

-- check: category_summary
SELECT category, products, cheapest FROM v_category_summary ORDER BY category;

-- 6. The indexed view. Rules: WITH SCHEMABINDING (the tables cannot be altered under it),
--    two-part names (dbo.table), no outer joins, no DISTINCT/TOP/subqueries, and with GROUP
--    BY it must include COUNT_BIG(*). SUM over a nullable expression is not allowed either.
--    It also needs these SET options (the defaults of modern drivers; old ones may not set
--    them, and then every INSERT into the base tables fails with error 1934).
SET ANSI_NULLS ON;
SET QUOTED_IDENTIFIER ON;
SET ARITHABORT ON;
GO
CREATE VIEW dbo.mv_category_sales
WITH SCHEMABINDING
AS
SELECT p.category,
       SUM(oi.quantity * oi.unit_price) AS revenue,
       COUNT_BIG(*)                      AS item_rows
FROM dbo.order_items oi
JOIN dbo.products p ON p.product_id = oi.product_id
GROUP BY p.category;
GO

-- The unique clustered index is what materializes it: from now on the rows are stored.
CREATE UNIQUE CLUSTERED INDEX ux_mv_category_sales ON dbo.mv_category_sales (category);
GO

-- WITH (NOEXPAND) reads the stored rows. Without it Standard edition expands the view into
-- its query; Enterprise/Developer may match the index on their own.
-- check: mv_initial
SELECT category, revenue, item_rows FROM dbo.mv_category_sales WITH (NOEXPAND) ORDER BY category;

-- 7. The staleness test: on the other databases the stored result is now out of date.
--    Here the INSERT itself updated the indexed view (that is the price: every write to
--    order_items or products also maintains the view), so it is already current.
INSERT INTO orders (order_id, customer_id, order_date, status)
VALUES (25, 10, '2025-03-10', 'pending');
INSERT INTO order_items (order_id, product_id, quantity, unit_price) VALUES (25, 3, 2, 120);

-- check: mv_before_refresh
SELECT category, revenue, item_rows FROM dbo.mv_category_sales WITH (NOEXPAND) ORDER BY category;

-- There is no REFRESH statement: nothing to do.
-- check: mv_after_refresh
SELECT category, revenue, item_rows FROM dbo.mv_category_sales WITH (NOEXPAND) ORDER BY category;

-- When a "refresh on demand" table IS wanted in SQL Server (an aggregate too heavy to
-- maintain on every write, or one that breaks the indexed view rules), use a summary table
-- and a procedure or SQL Server Agent job, as in the MySQL script.
-- show: indexed_views
SELECT v.name AS view_name, i.name AS index_name, i.type_desc
FROM sys.views v JOIN sys.indexes i ON i.object_id = v.object_id
ORDER BY v.name;

-- 8. The catalog: every view and whether it has a CHECK OPTION (CASCADED is the default
--    kind: the conditions of views it is built on are checked too; LOCAL checks only its own).
--    The indexed view is a view too; it is listed above, so it is left out here.
-- check: views_catalog
SELECT table_name AS view_name,
       CASE WHEN check_option = 'NONE' THEN 'no' ELSE 'yes' END AS has_check_option
FROM information_schema.views
WHERE table_schema = SCHEMA_NAME()
  AND table_name NOT LIKE 'mv[_]%'
ORDER BY table_name;

-- The stored definition is the original text, exactly as written (sp_helptext prints it too).
-- show: view_definition
SELECT OBJECT_DEFINITION(OBJECT_ID('dbo.v_books_checked')) AS definition;
