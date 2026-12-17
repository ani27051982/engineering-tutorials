-- DISTINCT ON in PostgreSQL: the first row of each group, compared with ROW_NUMBER
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=postgresql/distincton DB=postgresql   (from databases/)
-- By hand: psql -f ../../sql/seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- SELECT DISTINCT ON (expr, ...) keeps exactly one row for every distinct value of the
-- expressions: the first row of that group in the query's ORDER BY. It is PostgreSQL's
-- shortest way to ask for "the latest order per customer" or "the best-paid employee per
-- department", and it can return every column of that row, which GROUP BY cannot.

-- 1. Latest order per customer. ORDER BY must start with the DISTINCT ON expressions;
--    what follows decides which row of the group comes first (newest date, and the
--    highest order_id as a tie-breaker).
-- check: latest_order_per_customer
SELECT DISTINCT ON (customer_id)
       customer_id, order_id, order_date, status
FROM orders
ORDER BY customer_id, order_date DESC, order_id DESC;

-- 2. The same result with ROW_NUMBER, the portable way (MySQL, Oracle, SQL Server).
-- check: latest_order_row_number
SELECT customer_id, order_id, order_date, status
FROM (
    SELECT o.*, ROW_NUMBER() OVER (PARTITION BY customer_id ORDER BY order_date DESC, order_id DESC) AS rn
    FROM orders o
) ranked
WHERE rn = 1
ORDER BY customer_id;

-- 3. If ORDER BY does not start with the DISTINCT ON expressions, PostgreSQL refuses:
--    otherwise "first row of the group" would have no meaning.
-- expect-error
SELECT DISTINCT ON (customer_id) customer_id, order_id
FROM orders
ORDER BY order_date DESC;

-- 4. To present the result in another order, wrap it: the inner query picks the rows,
--    the outer query sorts them. Here: each customer's latest order, newest first.
-- check: resort_outside
SELECT *
FROM (
    SELECT DISTINCT ON (customer_id) customer_id, order_id, order_date
    FROM orders
    ORDER BY customer_id, order_date DESC, order_id DESC
) latest
ORDER BY order_date DESC, customer_id;

-- 5. Highest salary per department. Without a tie-breaker the row chosen among equal
--    salaries is arbitrary and can change after a VACUUM or a new plan; emp_id fixes it.
-- check: top_earner_per_department
SELECT DISTINCT ON (dept_id) dept_id, first_name, salary
FROM employees
WHERE dept_id IS NOT NULL
ORDER BY dept_id, salary DESC, emp_id;

-- 6. DISTINCT ON keeps ONE row per group, never ties. When ties must all be returned,
--    use RANK (or DENSE_RANK) instead. Lowest salary per department, ties kept (Sara and
--    Fatima both earn 95000 in department 6), then the DISTINCT ON version that drops Fatima:
-- check: lowest_paid_with_ties
SELECT dept_id, first_name, salary
FROM (
    SELECT e.*, RANK() OVER (PARTITION BY dept_id ORDER BY salary) AS rnk
    FROM employees e
    WHERE dept_id IN (6, 7)
) r
WHERE rnk = 1
ORDER BY dept_id, emp_id;

-- check: lowest_paid_distinct_on
SELECT DISTINCT ON (dept_id) dept_id, first_name, salary
FROM employees
WHERE dept_id IN (6, 7)
ORDER BY dept_id, salary, emp_id;

-- 7. Several expressions: the latest sale for each (region, weekday) pair.
-- check: several_keys
SELECT DISTINCT ON (region, EXTRACT(ISODOW FROM sale_date))
       region, EXTRACT(ISODOW FROM sale_date)::int AS iso_weekday, sale_date, amount
FROM daily_sales
WHERE region = 'North'
ORDER BY region, EXTRACT(ISODOW FROM sale_date), sale_date DESC;

-- 8. DISTINCT ON over a join: the most expensive product each customer ever bought,
--    with the order it came from.
-- check: priciest_purchase
SELECT DISTINCT ON (o.customer_id)
       o.customer_id, p.product_name, oi.unit_price, o.order_id
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p     ON p.product_id = oi.product_id
WHERE o.customer_id <= 5
ORDER BY o.customer_id, oi.unit_price DESC, o.order_id, p.product_id;

-- 9. Speed: an index matching the ORDER BY lets PostgreSQL read each group's first row
--    in index order (Unique over an Index Scan) instead of sorting the table. The seed is
--    tiny, so seq scans are switched off to reveal the plan a large table would get.
CREATE INDEX orders_cust_latest ON orders (customer_id, order_date DESC, order_id DESC);

SET enable_seqscan = off;

-- show: plan_distinct_on_index
EXPLAIN (COSTS OFF)
SELECT DISTINCT ON (customer_id) customer_id, order_id, order_date
FROM orders
ORDER BY customer_id, order_date DESC, order_id DESC;

-- show: plan_row_number_index
EXPLAIN (COSTS OFF)
SELECT customer_id, order_id, order_date
FROM (SELECT o.*, ROW_NUMBER() OVER (PARTITION BY customer_id ORDER BY order_date DESC, order_id DESC) AS rn
      FROM orders o) r
WHERE rn = 1;

RESET enable_seqscan;

-- 10. DISTINCT ON (x) is not DISTINCT x: plain DISTINCT removes duplicate result rows;
--     DISTINCT ON picks one source row per key and may return columns that differ.
-- check: distinct_vs_distinct_on
SELECT (SELECT COUNT(*) FROM (SELECT DISTINCT customer_id, status FROM orders) d)               AS distinct_pairs,
       (SELECT COUNT(*) FROM (SELECT DISTINCT ON (customer_id) customer_id, status FROM orders
                              ORDER BY customer_id, order_id) d)                                 AS distinct_on_rows;
