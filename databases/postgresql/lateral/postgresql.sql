-- LATERAL joins in PostgreSQL: a subquery that runs once per row on its left
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=postgresql/lateral DB=postgresql   (from databases/)
-- By hand: psql -f ../../sql/seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- An ordinary subquery in FROM cannot see the other tables of the same FROM clause.
-- LATERAL lifts that rule: the subquery may refer to columns of every item listed before
-- it, so it is evaluated for each of those rows, like a correlated subquery that can
-- return many rows and many columns. Its classic job is "the top N per group".

-- A helper view: the value of every order (quantity * price of its lines).
CREATE VIEW order_totals AS
SELECT o.order_id, o.customer_id, o.order_date, o.status,
       SUM(oi.quantity * oi.unit_price) AS order_value
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
GROUP BY o.order_id, o.customer_id, o.order_date, o.status;

-- 1. Without LATERAL the subquery cannot mention c: this is an error.
-- expect-error
SELECT c.customer_name, t.order_id
FROM customers c
CROSS JOIN (SELECT order_id FROM order_totals ot WHERE ot.customer_id = c.customer_id LIMIT 2) t;

-- 2. Top 2 orders per customer by value. CROSS JOIN LATERAL drops customers for whom the
--    subquery returns no rows (customer 10 has no orders), like an inner join.
--    The ORDER BY inside has a tie-breaker so "top 2" is the same on every run.
-- check: top2_orders_per_customer
SELECT c.customer_id, c.customer_name, t.order_id, t.order_value
FROM customers c
CROSS JOIN LATERAL (
    SELECT ot.order_id, ot.order_value
    FROM order_totals ot
    WHERE ot.customer_id = c.customer_id
    ORDER BY ot.order_value DESC, ot.order_id
    LIMIT 2
) t
ORDER BY c.customer_id, t.order_value DESC, t.order_id;

-- 3. LEFT JOIN LATERAL ... ON true keeps every customer and fills NULLs when the subquery
--    is empty. ON true is required syntax: the real join condition is inside.
-- check: latest_order_or_null
SELECT c.customer_id, c.customer_name, t.order_id, t.order_date
FROM customers c
LEFT JOIN LATERAL (
    SELECT o.order_id, o.order_date
    FROM orders o
    WHERE o.customer_id = c.customer_id
    ORDER BY o.order_date DESC, o.order_id DESC
    LIMIT 1
) t ON true
WHERE c.customer_id >= 7
ORDER BY c.customer_id;

-- 4. The same top 2 with a window function, for comparison. ROW_NUMBER numbers every
--    order of every customer and then throws most away; LATERAL can stop after 2 rows per
--    customer when an index holds (customer_id, sort column). Here the sort column is a SUM
--    from a view, so no index can: both versions read every order. Same answer.
-- check: top2_with_row_number
SELECT customer_id, order_id, order_value
FROM (
    SELECT ot.customer_id, ot.order_id, ot.order_value,
           ROW_NUMBER() OVER (PARTITION BY ot.customer_id ORDER BY ot.order_value DESC, ot.order_id) AS rn
    FROM order_totals ot
) ranked
WHERE rn <= 2
ORDER BY customer_id, order_value DESC, order_id;

-- 5. LATERAL can return several columns that depend on each other, which a scalar
--    subquery in SELECT cannot. Here: first and last order and the gap in days.
-- check: first_last_gap
SELECT c.customer_name, s.first_order, s.last_order, s.last_order - s.first_order AS days_between
FROM customers c
CROSS JOIN LATERAL (
    SELECT MIN(order_date) AS first_order, MAX(order_date) AS last_order, COUNT(*) AS n
    FROM orders o
    WHERE o.customer_id = c.customer_id
) s
WHERE s.n >= 3
ORDER BY c.customer_name;

-- 6. LATERAL to name a computed value once and reuse it in SELECT, WHERE and ORDER BY
--    (a column alias cannot be used in WHERE).
-- check: reuse_expression
SELECT oi.order_id, oi.product_id, x.line_total, x.line_total * 0.2 AS vat
FROM order_items oi
CROSS JOIN LATERAL (SELECT oi.quantity * oi.unit_price AS line_total) x
WHERE x.line_total >= 500
ORDER BY x.line_total DESC, oi.order_id, oi.product_id;

-- 7. Set-returning functions in FROM are implicitly LATERAL: generate_series can use the
--    row's columns. Here every delivered order of customer 1 gets a row for each of the
--    three days after it (say, a follow-up schedule).
-- check: function_per_row
SELECT o.order_id, d::date AS follow_up_day
FROM orders o,
     generate_series(o.order_date + 1, o.order_date + 3, interval '1 day') AS d
WHERE o.customer_id = 1 AND o.status = 'delivered' AND o.order_date >= DATE '2024-05-01'
ORDER BY o.order_id, d;

-- 8. LATERAL with your own table function. A SQL function that returns TABLE (...) is
--    called once per order; "the two most expensive lines of an order" becomes reusable.
CREATE FUNCTION top_lines(p_order_id INTEGER, p_limit INTEGER)
RETURNS TABLE (product_name VARCHAR, line_total NUMERIC)
LANGUAGE sql STABLE
AS $$
    SELECT p.product_name, oi.quantity * oi.unit_price
    FROM order_items oi
    JOIN products p ON p.product_id = oi.product_id
    WHERE oi.order_id = p_order_id
    ORDER BY oi.quantity * oi.unit_price DESC, p.product_name
    LIMIT p_limit
$$;

-- check: table_function_per_row
SELECT o.order_id, t.product_name, t.line_total
FROM orders o
CROSS JOIN LATERAL top_lines(o.order_id, 1) t
WHERE o.customer_id = 2
ORDER BY o.order_id;

-- 9. Unnesting a JSON array stored in a row, then joining each element: also LATERAL.
-- check: lateral_json
SELECT b.bundle, p.product_name
FROM (VALUES ('desk setup', '[6, 8, 9]'::jsonb), ('reading', '[1, 2]'::jsonb)) AS b(bundle, ids)
CROSS JOIN LATERAL jsonb_array_elements_text(b.ids) AS e(product_id)
JOIN products p ON p.product_id = e.product_id::int
ORDER BY b.bundle, p.product_id;

-- 10. The plan: a Nested Loop whose inner side is the LATERAL subquery, run once per
--     outer row. An index on the correlated column keeps each inner run cheap: it finds
--     the customer's newest orders already sorted, so Limit stops after 2 index entries.
--     The seed is tiny, so seq scans are turned off to show the plan a big table gets.
CREATE INDEX orders_customer_date ON orders (customer_id, order_date DESC);

SET enable_seqscan = off;

-- show: plan_lateral_nested_loop
EXPLAIN (COSTS OFF)
SELECT c.customer_name, t.order_id
FROM customers c
CROSS JOIN LATERAL (
    SELECT o.order_id FROM orders o
    WHERE o.customer_id = c.customer_id
    ORDER BY o.order_date DESC
    LIMIT 2
) t;

RESET enable_seqscan;
