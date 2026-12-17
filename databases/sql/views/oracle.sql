-- Views, updatable views, WITH CHECK OPTION and materialized views (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/views DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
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

-- 2. An updatable view: no aggregates, DISTINCT, GROUP BY or set operators. Oracle can
--    even update a JOIN view, for the columns of a "key-preserved" table (one whose primary
--    key is still unique in the join result); USER_UPDATABLE_COLUMNS lists them.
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
       (SELECT COUNT(*) FROM products WHERE product_id = 11) AS stored_in_table
FROM dual;

-- 4. WITH CHECK OPTION: every row written through the view must satisfy its WHERE clause,
--    for INSERT and for UPDATE (you cannot move a row out of the view either): ORA-01402.
--    Oracle stores the option as a constraint of type 'V' on the view.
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

-- 6. A materialized view runs the query once and stores the rows in a real table.
--    BUILD IMMEDIATE fills it now; REFRESH COMPLETE ON DEMAND means "re-run the whole
--    query, but only when asked". ENABLE QUERY REWRITE (not used here) would let the
--    optimizer answer matching queries on the base tables from the MV automatically.
CREATE MATERIALIZED VIEW mv_category_sales
BUILD IMMEDIATE
REFRESH COMPLETE ON DEMAND
AS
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
COMMIT;

-- check: mv_before_refresh
SELECT category, revenue, item_rows FROM mv_category_sales ORDER BY category;

-- USER_MVIEWS tracks whether the MV is out of date (STALENESS is STALE or NEEDS_COMPILE once the
-- base tables changed after the last refresh, FRESH after it; the exact value varies).
-- show: mv_status_before
SELECT mview_name, refresh_mode, refresh_method, staleness FROM user_mviews ORDER BY mview_name;

-- DBMS_MVIEW.REFRESH re-runs it: method 'C' = complete, 'F' = fast (needs MV logs),
-- '?' = fast if possible. It commits. In production a scheduler job calls it.
BEGIN
    DBMS_MVIEW.REFRESH('MV_CATEGORY_SALES', method => 'C');
END;
/

-- check: mv_after_refresh
SELECT category, revenue, item_rows FROM mv_category_sales ORDER BY category;

-- 7b. REFRESH FAST ON COMMIT keeps an MV current automatically: a MATERIALIZED VIEW LOG
--     records every change to the base table, and each COMMIT applies just those changes
--     to the MV (no full re-run). A fast-refreshable aggregate needs COUNT(*) and a
--     COUNT(col) next to every SUM(col), so Oracle can subtract deleted rows too.
CREATE MATERIALIZED VIEW LOG ON employees
WITH ROWID, SEQUENCE (dept_id, salary) INCLUDING NEW VALUES;

CREATE MATERIALIZED VIEW mv_dept_payroll
REFRESH FAST ON COMMIT
AS
SELECT dept_id, COUNT(*) AS headcount, SUM(salary) AS payroll, COUNT(salary) AS salary_count
FROM employees
GROUP BY dept_id;

INSERT INTO employees (emp_id, first_name, last_name, email, dept_id, manager_id,
                       job_title, salary, hire_date)
VALUES (21, 'Zoe', 'Park', 'zoe.park@example.com', 6, 5, 'Engineer', 90000, DATE '2025-03-03');

-- Not committed yet: the MV still shows the old numbers (even to this session).
-- check: on_commit_pending
SELECT dept_id, headcount, payroll FROM mv_dept_payroll WHERE dept_id = 6;

COMMIT;

-- check: on_commit_committed
SELECT dept_id, headcount, payroll FROM mv_dept_payroll WHERE dept_id = 6;

-- 8. The catalog: every view and whether it has a CHECK OPTION (CASCADED is the default
--    kind: the conditions of views it is built on are checked too; LOCAL checks only its own).
--    Materialized views are listed in USER_MVIEWS, not here.
-- check: views_catalog
SELECT LOWER(v.view_name) AS view_name,
       CASE WHEN EXISTS (SELECT 1 FROM user_constraints c
                         WHERE c.table_name = v.view_name AND c.constraint_type = 'V')
            THEN 'yes' ELSE 'no' END AS has_check_option
FROM user_views v
ORDER BY 1;

-- Which view columns can be written (the join view's columns from departments cannot).
-- show: updatable_columns
SELECT table_name, column_name, updatable, insertable, deletable
FROM user_updatable_columns
WHERE table_name IN ('V_EMPLOYEE_DIRECTORY', 'V_CATEGORY_SUMMARY')
ORDER BY table_name, column_name;

-- The stored definition (TEXT_VC is the VARCHAR2 copy of the LONG column TEXT).
-- show: view_definition
SELECT view_name, text_vc FROM user_views WHERE view_name = 'V_BOOKS_CHECKED';
