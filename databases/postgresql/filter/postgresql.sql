-- Aggregate FILTER (WHERE ...) in PostgreSQL, compared with CASE inside the aggregate
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=postgresql/filter DB=postgresql   (from databases/)
-- By hand: psql -f ../../sql/seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- agg(...) FILTER (WHERE condition) feeds the aggregate only the rows that pass the
-- condition. It is standard SQL (SQL:2003), supported by PostgreSQL, SQLite and
-- Oracle 26ai, and it replaces the CASE WHEN ... END trick every database supports. It reads
-- better, works with every aggregate (array_agg, string_agg, percentile_cont...) and avoids
-- two classic CASE bugs shown below.

-- 1. Counting by status in one pass: FILTER and the CASE equivalent side by side.
--    COUNT ignores NULLs, so CASE WHEN ... THEN 1 END (no ELSE) counts the matches.
-- check: count_by_status
SELECT COUNT(*)                                       AS all_orders,
       COUNT(*) FILTER (WHERE status = 'delivered')   AS delivered,
       COUNT(*) FILTER (WHERE status = 'cancelled')   AS cancelled,
       COUNT(CASE WHEN status = 'delivered' THEN 1 END) AS delivered_case,
       COUNT(CASE WHEN status = 'cancelled' THEN 1 END) AS cancelled_case
FROM orders;

-- 2. Bug 1 of the CASE trick: adding ELSE 0 to a COUNT counts every row, because 0 is
--    not NULL. FILTER has no ELSE branch to get wrong.
-- check: count_else_zero_bug
SELECT COUNT(CASE WHEN status = 'cancelled' THEN 1 ELSE 0 END) AS wrong_count,
       SUM(CASE WHEN status = 'cancelled' THEN 1 ELSE 0 END)   AS sum_is_right,
       COUNT(*) FILTER (WHERE status = 'cancelled')            AS filter_count
FROM orders;

-- 3. A pivot: revenue per year, one column per status group. When no row passes the
--    filter the aggregate is NULL (2025 has no delivered orders), like SUM over no rows;
--    SUM(CASE ... ELSE 0) would return 0 there. Decide which one the report needs, and
--    COALESCE when it needs 0.
-- check: revenue_pivot
SELECT EXTRACT(YEAR FROM o.order_date)::int                                       AS yr,
       SUM(oi.quantity * oi.unit_price) FILTER (WHERE o.status = 'delivered')     AS delivered,
       SUM(oi.quantity * oi.unit_price) FILTER (WHERE o.status IN ('shipped', 'pending')) AS open,
       SUM(oi.quantity * oi.unit_price) FILTER (WHERE o.status = 'cancelled')     AS cancelled,
       COALESCE(SUM(oi.quantity * oi.unit_price) FILTER (WHERE o.status = 'delivered'), 0) AS delivered_or_zero,
       SUM(CASE WHEN o.status = 'delivered' THEN oi.quantity * oi.unit_price ELSE 0 END)   AS delivered_case
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
GROUP BY yr
ORDER BY yr;

-- 4. Bug 2 of the CASE trick: AVG(CASE WHEN cond THEN x ELSE 0 END) averages the zeros
--    too. AVG(x) FILTER (WHERE cond) averages only the matching rows.
-- check: average_trap
SELECT ROUND(AVG(salary) FILTER (WHERE dept_id = 6), 2)                  AS platform_avg,
       ROUND(AVG(CASE WHEN dept_id = 6 THEN salary END), 2)              AS case_no_else,
       ROUND(AVG(CASE WHEN dept_id = 6 THEN salary ELSE 0 END), 2)       AS case_else_zero_wrong
FROM employees;

-- 5. FILTER works with any aggregate, including ordered ones. Without FILTER,
--    array_agg(CASE ...) would collect NULLs for the non-matching rows.
-- check: filter_any_aggregate
SELECT c.country,
       string_agg(c.customer_name, ', ' ORDER BY c.customer_name)
           FILTER (WHERE c.signup_date >= DATE '2024-01-01')                     AS joined_2024_or_later,
       array_agg(c.customer_id ORDER BY c.customer_id)
           FILTER (WHERE c.city IN ('London', 'Mumbai', 'Berlin'))               AS in_three_cities,
       array_agg(CASE WHEN c.city IN ('London', 'Mumbai', 'Berlin') THEN c.customer_id END
                 ORDER BY c.customer_id)                                         AS case_keeps_nulls
FROM customers c
GROUP BY c.country
ORDER BY c.country;

-- 6. Ordered-set aggregates take FILTER too: median salary of two departments, one pass.
-- check: median_filtered
SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY salary) FILTER (WHERE dept_id = 6) AS median_platform,
       percentile_cont(0.5) WITHIN GROUP (ORDER BY salary) FILTER (WHERE dept_id = 7) AS median_dept7
FROM employees;

-- 7. FILTER on a window aggregate: a running total that only adds the North region,
--    while still returning every row.
-- check: window_filter
SELECT sale_date, region, amount,
       SUM(amount) FILTER (WHERE region = 'North') OVER (ORDER BY sale_date, region) AS north_running
FROM daily_sales
WHERE sale_date <= DATE '2025-01-05'
ORDER BY sale_date, region;

-- 8. A conditional ratio: share of each customer's orders that were cancelled.
--    Cast before dividing: integer / integer truncates in PostgreSQL.
-- check: cancel_ratio
SELECT customer_id,
       COUNT(*) AS orders,
       COUNT(*) FILTER (WHERE status = 'cancelled') AS cancelled,
       ROUND(COUNT(*) FILTER (WHERE status = 'cancelled')::numeric / COUNT(*), 2) AS cancel_share
FROM orders
GROUP BY customer_id
HAVING COUNT(*) FILTER (WHERE status = 'cancelled') > 0
ORDER BY customer_id;

-- 9. FILTER belongs to aggregates only; on a normal function it is an error.
-- expect-error
SELECT lower(customer_name) FILTER (WHERE country = 'UK') FROM customers;

-- 10. FILTER versus WHERE: WHERE removes rows before grouping, so a group with no matching
--     rows disappears; FILTER keeps the group and reports NULL (or 0 for COUNT).
-- check: filter_vs_where
SELECT p.category,
       COUNT(oi.order_id) FILTER (WHERE oi.quantity >= 4) AS big_lines
FROM products p
LEFT JOIN order_items oi ON oi.product_id = p.product_id
GROUP BY p.category
ORDER BY p.category;

-- check: where_drops_groups
SELECT p.category, COUNT(*) AS big_lines
FROM products p
JOIN order_items oi ON oi.product_id = p.product_id
WHERE oi.quantity >= 4
GROUP BY p.category
ORDER BY p.category;
