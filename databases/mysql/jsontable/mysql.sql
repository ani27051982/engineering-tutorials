-- JSON_TABLE and multi-valued indexes in MySQL
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=mysql/jsontable DB=mysql   (from databases/)
-- By hand: mysql -u root -p lesson_db < ../../sql/seed/mysql.sql, then the same with mysql.sql.
--
-- JSON_TABLE (MySQL 8.0.4+, SQL:2016) turns a JSON document into rows and typed columns, so
-- JSON can be joined, filtered and aggregated like a table. Multi-valued indexes (8.0.17+)
-- index every element of a JSON array, so "documents whose array contains X" stops being a
-- full table scan. The lesson stores web orders as JSON documents, the way they arrive
-- from an API, and links them to the shared seed's products.

CREATE TABLE web_orders (
    web_order_id INT PRIMARY KEY,
    doc          JSON NOT NULL
);

INSERT INTO web_orders (web_order_id, doc) VALUES
 (1, '{"customer": {"id": 1, "email": "buyer@acme.example"}, "channel": "web",
       "items": [{"product_id": 1, "qty": 2, "price": 25}, {"product_id": 3, "qty": 1, "price": 120}],
       "coupons": ["WELCOME10"], "tags": ["books", "keyboards"]}'),
 (2, '{"customer": {"id": 2}, "channel": "app",
       "items": [{"product_id": 6, "qty": 1, "price": 350, "gift": {"wrap": "red", "note": "Happy birthday"}}],
       "coupons": [], "tags": ["furniture"]}'),
 (3, '{"customer": {"id": 5, "email": "orders@evergreen.example"}, "channel": "web",
       "items": [{"product_id": 4, "qty": 2, "price": 200}, {"product_id": 10, "qty": "two", "price": 70},
                 {"product_id": 5, "qty": 3, "price": 40}],
       "coupons": ["SPRING", "VIP"], "tags": ["electronics", "office"]}'),
 (4, '{"customer": {"id": 9}, "items": [], "tags": ["office"]}');

-- 1. The basic shape: JSON_TABLE(doc, row_path COLUMNS (name type PATH col_path, ...)).
--    The row path '$' gives one row per document; the column paths pick scalar values and
--    convert them to SQL types. JSON_TABLE is a table function, so it can use columns of
--    tables to its left (an implicit lateral join).
-- check: one_row_per_document
SELECT w.web_order_id, j.customer_id, j.channel, j.email
FROM web_orders w,
     JSON_TABLE(w.doc, '$' COLUMNS (
         customer_id INT          PATH '$.customer.id',
         channel     VARCHAR(10)  PATH '$.channel',
         email       VARCHAR(100) PATH '$.customer.email'
     )) AS j
ORDER BY w.web_order_id;

-- 2. A row path with [*] gives one row per array element: here one row per order line,
--    joined to the relational products table.
-- check: one_row_per_item
SELECT w.web_order_id, i.product_id, p.product_name, i.qty, i.price
FROM web_orders w
JOIN JSON_TABLE(w.doc, '$.items[*]' COLUMNS (
         product_id INT           PATH '$.product_id',
         qty        INT           PATH '$.qty' DEFAULT '0' ON ERROR,
         price      DECIMAL(10,2) PATH '$.price'
     )) AS i
JOIN products p ON p.product_id = i.product_id
WHERE w.web_order_id IN (1, 3)
ORDER BY w.web_order_id, i.product_id;

-- 3. FOR ORDINALITY numbers the rows of each array (1, 2, 3 ...), keeping the original
--    position. NESTED PATH goes one level deeper and repeats the parent columns; a document
--    with an empty array still gives one row (with NULLs) because NESTED PATH is an outer join.
-- check: nested_path_ordinality
SELECT w.web_order_id, j.*
FROM web_orders w,
     JSON_TABLE(w.doc, '$' COLUMNS (
         customer_id INT PATH '$.customer.id',
         NESTED PATH '$.items[*]' COLUMNS (
             line_no    FOR ORDINALITY,
             product_id INT PATH '$.product_id',
             gift_wrap  VARCHAR(10) PATH '$.gift.wrap'
         )
     )) AS j
ORDER BY w.web_order_id, j.line_no;

-- 4. Two NESTED PATHs side by side are NOT a cross product: each produces its own rows and
--    the other's columns are NULL on them (a "union join"). Order 3 has 3 items and 2
--    coupons: 5 rows, not 6.
-- check: sibling_nested_paths
SELECT j.*
FROM web_orders w,
     JSON_TABLE(w.doc, '$' COLUMNS (
         NESTED PATH '$.items[*]' COLUMNS (product_id INT PATH '$.product_id'),
         NESTED PATH '$.coupons[*]' COLUMNS (coupon VARCHAR(20) PATH '$')
     )) AS j
WHERE w.web_order_id = 3
ORDER BY j.product_id IS NULL, j.product_id, j.coupon;

-- 5. Missing and invalid values. ON EMPTY handles a path that finds nothing, ON ERROR a
--    value that cannot be converted ("two" as INT). The default is NULL ON EMPTY and
--    NULL ON ERROR; DEFAULT '<json value>' supplies a value; ERROR ON ... fails the query.
--    EXISTS PATH returns 1 or 0 for "is the path there".
-- check: empty_and_error
SELECT w.web_order_id, j.*
FROM web_orders w,
     JSON_TABLE(w.doc, '$' COLUMNS (
         channel    VARCHAR(10) PATH '$.channel'  DEFAULT '"unknown"' ON EMPTY,
         has_email  INT         EXISTS PATH '$.customer.email',
         NESTED PATH '$.items[*]' COLUMNS (
             qty_or_null INT PATH '$.qty',
             qty_default INT PATH '$.qty' DEFAULT '1' ON ERROR
         )
     )) AS j
WHERE w.web_order_id IN (3, 4)
ORDER BY w.web_order_id, j.qty_or_null IS NULL, j.qty_or_null;

-- expect-error
SELECT j.qty
FROM web_orders w,
     JSON_TABLE(w.doc, '$.items[*]' COLUMNS (qty INT PATH '$.qty' ERROR ON ERROR)) AS j
WHERE w.web_order_id = 3;

-- 6. JSON_TABLE over a literal or a parameter: turn a JSON array sent by the application
--    into rows, e.g. a list of ids to look up in one statement.
-- check: json_parameter_as_rows
SELECT p.product_id, p.product_name
FROM JSON_TABLE('[2, 7, 9]', '$[*]' COLUMNS (id INT PATH '$')) AS ids
JOIN products p ON p.product_id = ids.id
ORDER BY p.product_id;

-- 7. Aggregating JSON back: revenue per channel straight from the documents.
-- check: revenue_per_channel
SELECT COALESCE(w.doc ->> '$.channel', 'unknown') AS channel,
       SUM(i.qty * i.price) AS revenue,
       COUNT(*)             AS item_rows
FROM web_orders w,
     JSON_TABLE(w.doc, '$.items[*]' COLUMNS (
         qty   INT           PATH '$.qty' DEFAULT '1' ON ERROR,
         price DECIMAL(10,2) PATH '$.price'
     )) AS i
GROUP BY channel
ORDER BY channel;

-- 8. Searching inside arrays: MEMBER OF (8.0.17+), JSON_CONTAINS and JSON_OVERLAPS.
-- check: member_of
SELECT web_order_id FROM web_orders WHERE 'office' MEMBER OF (doc -> '$.tags') ORDER BY web_order_id;

-- check: contains_and_overlaps
SELECT web_order_id,
       JSON_CONTAINS(doc -> '$.tags', '["electronics", "office"]') AS has_both,
       JSON_OVERLAPS(doc -> '$.tags', '["books", "furniture"]')    AS has_any
FROM web_orders
ORDER BY web_order_id;

-- 9. A multi-valued index: CAST(... AS type ARRAY) in a functional index stores one index
--    entry per array element. MEMBER OF, JSON_CONTAINS and JSON_OVERLAPS in WHERE can use it.
CREATE INDEX idx_tags ON web_orders ((CAST(doc -> '$.tags' AS CHAR(20) ARRAY)));
CREATE INDEX idx_coupons ON web_orders ((CAST(doc -> '$.coupons' AS CHAR(20) ARRAY)));

-- show: plan_member_of_uses_index
EXPLAIN SELECT web_order_id FROM web_orders WHERE 'office' MEMBER OF (doc -> '$.tags');

-- show: plan_contains_uses_index
EXPLAIN SELECT web_order_id FROM web_orders WHERE JSON_CONTAINS(doc -> '$.coupons', '"VIP"');

-- check: indexed_search
SELECT web_order_id FROM web_orders WHERE JSON_OVERLAPS(doc -> '$.coupons', '["VIP", "WELCOME10"]')
ORDER BY web_order_id;

-- The index definition must match the query's expression exactly (same path, ->) or it is
-- not used; information_schema shows the expression the index stores.
-- check: index_expressions
SELECT index_name, expression
FROM information_schema.STATISTICS
WHERE table_schema = DATABASE() AND table_name = 'web_orders' AND index_name LIKE 'idx%'
ORDER BY index_name;

-- 10. The array index enforces its type: a value that does not fit CHAR(20) is rejected.
-- expect-error
INSERT INTO web_orders VALUES (5, '{"tags": ["a-tag-that-is-much-longer-than-twenty-characters"]}');
