-- CROSS APPLY and OUTER APPLY (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sqlserver/apply DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../../sql/seed/sqlserver.sql,sqlserver.sql
--
-- APPLY runs a table expression once for every row of the table on its left, and that
-- expression may use the left row's columns. A normal JOIN cannot do that: both sides of
-- a JOIN are independent. CROSS APPLY keeps only left rows for which the right side
-- returned something (like an inner join); OUTER APPLY keeps every left row and fills
-- NULLs (like a left join). The standard name for the same idea is LATERAL (PostgreSQL,
-- MySQL 8.0.14+); Oracle 12c+ supports both spellings.

-- 1. Top-N per group: the two most recent orders of each customer. The subquery can use
--    TOP and ORDER BY because it runs per customer. With an index on
--    (customer_id, order_date) this is a seek per customer, often faster than
--    ROW_NUMBER() over the whole table when there are few customers and many orders.
--    (order_id, the tie-breaker, is the clustered key, so the index holds it already.)
-- check: top_2_orders_cross
SELECT c.customer_name, recent.order_id, recent.order_date
FROM customers c
CROSS APPLY (
    SELECT TOP (2) o.order_id, o.order_date
    FROM orders o
    WHERE o.customer_id = c.customer_id
    ORDER BY o.order_date DESC, o.order_id DESC
) AS recent
ORDER BY c.customer_name, recent.order_date DESC;

-- Juniper Health has no orders: CROSS APPLY dropped it, OUTER APPLY keeps it with NULLs.
-- check: top_2_orders_outer
SELECT c.customer_name, recent.order_id, recent.order_date
FROM customers c
OUTER APPLY (
    SELECT TOP (2) o.order_id, o.order_date
    FROM orders o
    WHERE o.customer_id = c.customer_id
    ORDER BY o.order_date DESC, o.order_id DESC
) AS recent
WHERE c.country = 'UK'
ORDER BY c.customer_name, recent.order_date DESC;

-- 2. APPLY with a table-valued function. You cannot JOIN to fn(c.customer_id), because
--    the function's argument comes from the other side; APPLY is how a TVF is called per
--    row. An INLINE TVF (a single RETURN (SELECT ...)) is expanded into the query like a
--    view with parameters, so the optimizer sees through it. A multi-statement TVF
--    (RETURNS @t TABLE ... BEGIN ... END) is a black box with a fixed row estimate
--    (100 rows since 2014, 1 before; interleaved execution, 2017+, corrects the guess in
--    a plain join, but not for a function that APPLY calls with a column of each row).
GO
CREATE OR ALTER FUNCTION dbo.customer_spend (@customer_id INT)
RETURNS TABLE
AS
RETURN (
    SELECT COUNT(DISTINCT o.order_id)          AS orders,
           SUM(oi.quantity * oi.unit_price)    AS spend,
           MAX(o.order_date)                   AS last_order
    FROM orders o
    JOIN order_items oi ON oi.order_id = o.order_id
    WHERE o.customer_id = @customer_id
      AND o.status <> 'cancelled'
);
GO

-- check: apply_inline_tvf
SELECT c.customer_name, s.orders, s.spend, s.last_order
FROM customers c
CROSS APPLY dbo.customer_spend(c.customer_id) AS s
WHERE c.country = 'India'
ORDER BY s.spend DESC, c.customer_name;

-- 3. APPLY as a "let": compute an expression once, name it, and use the name in
--    SELECT, WHERE and ORDER BY without repeating it (a column alias from SELECT is not
--    visible in WHERE). Chained APPLYs can build on each other.
-- check: apply_as_let
SELECT e.first_name, e.salary, calc.monthly, calc2.band
FROM employees e
CROSS APPLY (SELECT CAST(e.salary / 12 AS DECIMAL(10,2)) AS monthly) AS calc
CROSS APPLY (SELECT CASE WHEN calc.monthly >= 10000 THEN 'high' ELSE 'normal' END AS band) AS calc2
WHERE calc.monthly BETWEEN 9000 AND 11000
ORDER BY calc.monthly DESC, e.emp_id;

-- 4. Unpivot with a VALUES list. Turn columns into rows: each left row produces one row
--    per VALUES entry. Unlike the UNPIVOT operator this keeps NULLs, handles columns of
--    different types (cast them to one) and can unpivot several column groups at once.
-- check: values_unpivot
SELECT c.customer_name, d.event, d.event_date
FROM customers c
OUTER APPLY (SELECT MIN(order_date) AS first_order, MAX(order_date) AS last_order
             FROM orders o WHERE o.customer_id = c.customer_id) AS agg
CROSS APPLY (VALUES ('signup',      c.signup_date),
                    ('first order', agg.first_order),
                    ('last order',  agg.last_order)) AS d (event, event_date)
WHERE c.customer_id IN (9, 10)
ORDER BY c.customer_name, d.event_date, d.event;

-- 5. OPENJSON shreds a JSON document into rows; with APPLY it shreds the document of
--    every row. Without a WITH clause you get key / value / type; with WITH you name the
--    columns, their types and their JSON paths. AS JSON keeps a nested array as JSON so
--    the next APPLY can shred it in turn.
CREATE TABLE web_orders (
    web_order_id INT PRIMARY KEY,
    payload NVARCHAR(MAX) NOT NULL CHECK (ISJSON(payload) = 1)
);
INSERT INTO web_orders VALUES
(1, N'{"customer":"Acme Retail","channel":"web","lines":[{"sku":"SQL-PG","qty":2,"price":25},{"sku":"KB-MECH","qty":1,"price":120}]}'),
(2, N'{"customer":"Indigo Cafe","channel":"app","coupon":"WELCOME","lines":[{"sku":"LAMP","qty":3,"price":35}]}'),
(3, N'{"customer":"Delta Foods","channel":"web","lines":[]}');

-- key / value / type of the top level (type 1 = string, 4 = array).
-- check: openjson_default
SELECT w.web_order_id, j.[key], j.type
FROM web_orders w
CROSS APPLY OPENJSON(w.payload) AS j
WHERE w.web_order_id = 2
ORDER BY j.[key];

-- One row per order line. Order 3 has an empty array: CROSS APPLY drops it.
-- check: openjson_lines
SELECT w.web_order_id, h.customer, h.coupon, l.sku, l.qty, l.qty * l.price AS line_total
FROM web_orders w
CROSS APPLY OPENJSON(w.payload)
     WITH (customer NVARCHAR(100) '$.customer',
           coupon   NVARCHAR(20)  '$.coupon',
           lines    NVARCHAR(MAX) '$.lines' AS JSON) AS h
CROSS APPLY OPENJSON(h.lines)
     WITH (sku   NVARCHAR(20)  '$.sku',
           qty   INT           '$.qty',
           price DECIMAL(10,2) '$.price') AS l
ORDER BY w.web_order_id, l.sku;

-- With OUTER APPLY on the lines, order 3 stays with a NULL line.
-- check: openjson_outer
SELECT w.web_order_id, COUNT(l.sku) AS line_count, ISNULL(SUM(l.qty * l.price), 0) AS order_total
FROM web_orders w
CROSS APPLY OPENJSON(w.payload) WITH (lines NVARCHAR(MAX) '$.lines' AS JSON) AS h
OUTER APPLY OPENJSON(h.lines) WITH (sku NVARCHAR(20) '$.sku', qty INT '$.qty', price DECIMAL(10,2) '$.price') AS l
GROUP BY w.web_order_id
ORDER BY w.web_order_id;

-- 6. STRING_SPLIT is a table-valued function too. Since 2022 its third argument
--    (enable_ordinal = 1) adds an ordinal column: without it the order of the pieces is
--    not guaranteed.
CREATE TABLE tagged_products (product_id INT PRIMARY KEY, tags VARCHAR(200) NOT NULL);
INSERT INTO tagged_products VALUES (1, 'books,sql,bestseller'), (3, 'electronics,keyboard'), (6, 'home');

-- check: string_split_apply
SELECT t.product_id, s.ordinal, s.value AS tag
FROM tagged_products t
CROSS APPLY STRING_SPLIT(t.tags, ',', 1) AS s
ORDER BY t.product_id, s.ordinal;
