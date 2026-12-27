-- Views, updatable views, WITH CHECK OPTION and materialized views (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/views DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql.
--
-- A view is a stored SELECT: it holds no data and is run again every time you query it,
-- so it is always current. A materialized view stores the result like a table: fast to
-- read, but stale until it is refreshed. MySQL has NO materialized views, so the lesson
-- builds the usual replacement: a summary table refreshed by a procedure (and an event).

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
--    operators, and not ALGORITHM=TEMPTABLE. MySQL merges the view into the statement,
--    so an UPDATE through it becomes an UPDATE of employees.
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

-- 6. No CREATE MATERIALIZED VIEW in MySQL. The replacement is a real table that holds the
--    aggregate, plus a procedure that recomputes it. DELETE + INSERT inside one transaction
--    (not TRUNCATE, which commits implicitly) means readers see the old or the new rows,
--    never an empty table.
CREATE TABLE category_sales_summary (
    category     VARCHAR(50)   NOT NULL PRIMARY KEY,
    revenue      DECIMAL(12,2) NOT NULL,
    item_rows    INT           NOT NULL,
    refreshed_at DATETIME      NOT NULL
);

DELIMITER //
CREATE PROCEDURE refresh_category_sales()
BEGIN
    DECLARE EXIT HANDLER FOR SQLEXCEPTION
    BEGIN
        ROLLBACK;
        RESIGNAL;
    END;
    START TRANSACTION;
    DELETE FROM category_sales_summary;
    INSERT INTO category_sales_summary (category, revenue, item_rows, refreshed_at)
    SELECT p.category, SUM(oi.quantity * oi.unit_price), COUNT(*), NOW()
    FROM order_items oi
    JOIN products p ON p.product_id = oi.product_id
    GROUP BY p.category;
    COMMIT;
END //
DELIMITER ;

CALL refresh_category_sales();

-- check: mv_initial
SELECT category, revenue, item_rows FROM category_sales_summary ORDER BY category;

-- 7. Staleness: a new order changes the base tables, not the stored result.
INSERT INTO orders (order_id, customer_id, order_date, status)
VALUES (25, 10, DATE '2025-03-10', 'pending');
INSERT INTO order_items (order_id, product_id, quantity, unit_price) VALUES (25, 3, 2, 120);

-- check: mv_before_refresh
SELECT category, revenue, item_rows FROM category_sales_summary ORDER BY category;

CALL refresh_category_sales();

-- check: mv_after_refresh
SELECT category, revenue, item_rows FROM category_sales_summary ORDER BY category;

-- A refresh that fails halfway must leave the old rows in place. This order line makes the
-- revenue too large for DECIMAL(12,2), so the INSERT fails after the DELETE has already run;
-- the handler rolls the DELETE back and passes the error on to the caller.
INSERT INTO order_items (order_id, product_id, quantity, unit_price) VALUES (25, 4, 1000, 99999999.99);

-- expect-error
CALL refresh_category_sales();

-- check: summary_after_failed_refresh
SELECT category, revenue, item_rows FROM category_sales_summary ORDER BY category;

DELETE FROM order_items WHERE order_id = 25 AND product_id = 4;

-- The event scheduler can run the refresh on a timetable (it must be ON: SET GLOBAL
-- event_scheduler = ON, the default in 8.x). Created DISABLED here so it cannot fire
-- in the middle of the lesson; ALTER EVENT ... ENABLE switches it on.
CREATE EVENT ev_refresh_category_sales
    ON SCHEDULE EVERY 1 HOUR
    DISABLE
    DO CALL refresh_category_sales();

-- show: event_catalog
SELECT event_name, status, interval_value, interval_field
FROM information_schema.events
WHERE event_schema = DATABASE();

-- 8. The catalog: every view and whether it has a CHECK OPTION (CASCADED is the default
--    kind: the conditions of views it is built on are checked too; LOCAL checks only its own).
--    The summary table is a table, so it is not listed.
-- check: views_catalog
SELECT table_name AS view_name,
       CASE WHEN check_option = 'NONE' THEN 'no' ELSE 'yes' END AS has_check_option
FROM information_schema.views
WHERE table_schema = DATABASE()
ORDER BY table_name;

-- The stored definition, as the database re-wrote it (fully qualified, with backticks), and
-- whether MySQL itself considers each view updatable.
-- show: view_definition
SELECT table_name, is_updatable, view_definition
FROM information_schema.views
WHERE table_schema = DATABASE()
ORDER BY table_name;
