-- Views, updatable views, WITH CHECK OPTION and materialized views (PostgreSQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/views DB=postgresql   (from databases/)
-- By hand: psql -f ../seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- A view is a stored SELECT: it holds no data and is run again every time you query it,
-- so it is always current. A materialized view stores the result like a table: fast to
-- read, but stale until it is refreshed. This lesson shows both, plus writing THROUGH a view.

-- 1. A plain view hides a join (and the salary column) behind a simple name.
CREATE VIEW v_employee_directory AS
SELECT e.emp_id, e.first_name, e.last_name, e.job_title, d.dept_name, d.location
FROM employees e
LEFT JOIN departments d ON d.dept_id = e.dept_id;

-- check: directory
SELECT first_name, last_name, dept_name, location
FROM v_employee_directory
WHERE location = 'Pune' OR dept_name IS NULL
ORDER BY emp_id;

-- 2. An updatable view: one base table, no aggregates, DISTINCT, GROUP BY or set
--    operators. An UPDATE through it is rewritten into an UPDATE of employees.
CREATE VIEW v_engineering AS
SELECT emp_id, first_name, dept_id, salary
FROM employees
WHERE dept_id IN (6, 7);

UPDATE v_engineering SET salary = salary + 5000 WHERE emp_id = 9;

-- check: raise_through_view
SELECT emp_id, first_name, salary FROM employees WHERE emp_id = 9;

-- 3. The "disappearing row": without CHECK OPTION a view accepts rows that its own WHERE
--    clause then hides. The row lands in products but is invisible through v_books.
CREATE VIEW v_books AS
SELECT product_id, product_name, category, unit_price
FROM products
WHERE category = 'Books';

INSERT INTO v_books (product_id, product_name, category, unit_price)
VALUES (11, 'Bookshelf', 'Home', 150);

-- check: disappearing_row
SELECT (SELECT COUNT(*) FROM v_books  WHERE product_id = 11) AS seen_in_view,
       (SELECT COUNT(*) FROM products WHERE product_id = 11) AS stored_in_table;

-- 4. WITH CHECK OPTION: every row written through the view must satisfy its WHERE clause,
--    for INSERT and for UPDATE (you cannot move a row out of the view either).
CREATE VIEW v_books_checked AS
SELECT product_id, product_name, category, unit_price
FROM products
WHERE category = 'Books'
WITH CHECK OPTION;

-- expect-error
INSERT INTO v_books_checked (product_id, product_name, category, unit_price)
VALUES (12, 'Lamp Shade', 'Home', 20);

-- expect-error
UPDATE v_books_checked SET category = 'Home' WHERE product_id = 1;

INSERT INTO v_books_checked (product_id, product_name, category, unit_price)
VALUES (13, 'SQL Cookbook', 'Books', 50);

-- check: books_after_check_option
SELECT product_id, product_name, unit_price FROM v_books_checked ORDER BY product_id;

-- 5. A view with GROUP BY is read-only: which product row would "cheapest = 1" change?
CREATE VIEW v_category_summary AS
SELECT category, COUNT(*) AS products, MIN(unit_price) AS cheapest
FROM products
GROUP BY category;

-- expect-error
UPDATE v_category_summary SET cheapest = 1 WHERE category = 'Books';

-- check: category_summary
SELECT category, products, cheapest FROM v_category_summary ORDER BY category;

-- 6. A materialized view runs the query once and stores the rows. Good for expensive
--    aggregates that are read often and may be a little out of date.
CREATE MATERIALIZED VIEW mv_category_sales AS
SELECT p.category,
       SUM(oi.quantity * oi.unit_price) AS revenue,
       COUNT(*)                          AS item_rows
FROM order_items oi
JOIN products p ON p.product_id = oi.product_id
GROUP BY p.category;

-- check: mv_initial
SELECT category, revenue, item_rows FROM mv_category_sales ORDER BY category;

-- 7. Staleness: a new order changes the base tables, not the stored result.
INSERT INTO orders (order_id, customer_id, order_date, status)
VALUES (25, 10, DATE '2025-03-10', 'pending');
INSERT INTO order_items (order_id, product_id, quantity, unit_price) VALUES (25, 3, 2, 120);

-- check: mv_before_refresh
SELECT category, revenue, item_rows FROM mv_category_sales ORDER BY category;

-- REFRESH re-runs the query and swaps the result in. A plain REFRESH locks the view
-- against readers while it runs; CONCURRENTLY lets reads continue but needs a UNIQUE index
-- on the materialized view (and cannot run inside a transaction block).
CREATE UNIQUE INDEX ux_mv_category_sales ON mv_category_sales (category);

REFRESH MATERIALIZED VIEW CONCURRENTLY mv_category_sales;

-- check: mv_after_refresh
SELECT category, revenue, item_rows FROM mv_category_sales ORDER BY category;

-- PostgreSQL has no automatic refresh: schedule REFRESH (cron, pg_cron) or refresh from a
-- trigger. ispopulated is false for a view created WITH NO DATA (it cannot be read yet).
-- show: matview_catalog
SELECT matviewname, ispopulated, hasindexes FROM pg_matviews WHERE schemaname = current_schema();

-- 8. The catalog: every view and whether it has a CHECK OPTION (CASCADED is the default
--    kind: the conditions of views it is built on are checked too; LOCAL checks only its own).
-- check: views_catalog
SELECT table_name AS view_name,
       CASE WHEN check_option = 'NONE' THEN 'no' ELSE 'yes' END AS has_check_option
FROM information_schema.views
WHERE table_schema = current_schema()
ORDER BY table_name;

-- The stored definition, as the database re-wrote it.
-- show: view_definition
SELECT pg_get_viewdef('v_books_checked'::regclass, true) AS definition;
