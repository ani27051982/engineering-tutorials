-- JSON in a relational database: store, extract, unnest, build, update, index (Oracle 23ai)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/json DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
--
-- Oracle 21c+ has a native JSON data type, stored as binary OSON (fast navigation, no
-- re-parsing). Before 21c JSON lived in VARCHAR2/CLOB/BLOB columns with an IS JSON check
-- constraint; the SQL/JSON functions work on both. Paths are written '$.key.sub[0]'.
-- The checks compare extracted scalar values, never whole documents, because each
-- database prints keys in a different order and with different spacing.

-- 1. Storing JSON. Invalid JSON is rejected by the type itself (ORA-40441).
CREATE TABLE product_docs (
    product_id NUMBER(10) PRIMARY KEY,
    doc        JSON NOT NULL
);

INSERT INTO product_docs VALUES (1, '{"name": "SQL Pocket Guide", "price": 25, "tags": ["sql", "reference"],
  "specs": {"pages": 250, "format": "paperback"}, "stock": {"warehouse": "London", "qty": 40}}');
INSERT INTO product_docs VALUES (2, '{"name": "Mechanical Keyboard", "price": 120, "tags": ["hardware", "usb"],
  "specs": {"switch": "brown", "layout": "UK"}, "stock": {"warehouse": "Pune", "qty": 15}}');
INSERT INTO product_docs VALUES (3, '{"name": "Desk Lamp", "price": 35.5, "tags": ["home"],
  "stock": {"warehouse": "London", "qty": 0}}');
INSERT INTO product_docs VALUES (4, '{"name": "Webcam", "price": 70, "tags": ["hardware", "usb", "video"],
  "specs": {"resolution": "1080p"}, "stock": {"warehouse": "Berlin", "qty": 8}, "discontinued": true}');
COMMIT;

-- expect-error
INSERT INTO product_docs VALUES (5, '{"name": "Broken", "price": }');

-- 2. Extracting values. JSON_VALUE returns one scalar (VARCHAR2 unless RETURNING says
--    otherwise); a missing path gives NULL (the default NULL ON EMPTY). JSON_QUERY
--    returns an object or array instead.
-- check: extract_scalars
SELECT product_id,
       JSON_VALUE(doc, '$.name')                          AS name,
       JSON_VALUE(doc, '$.price' RETURNING NUMBER(10,2))  AS price,
       JSON_VALUE(doc, '$.specs.format')                  AS format,
       JSON_VALUE(doc, '$.discontinued')                  AS discontinued
FROM product_docs
ORDER BY product_id;

-- Simple dot notation does the same with less typing (the table alias is required);
-- item methods such as .number() or .string() set the type.
-- check: json_value_standard
SELECT p.product_id, p.doc.stock.qty.number() AS qty
FROM product_docs p
ORDER BY p.product_id;

-- 3. Filtering on nested values and on numbers. JSON_EXISTS with a filter expression
--    ?( ... ) tests a condition inside the document.
-- check: nested_filter
SELECT p.product_id, p.doc.name.string() AS name
FROM product_docs p
WHERE p.doc.stock.warehouse.string() = 'London'
ORDER BY p.product_id;

-- check: numeric_filter
SELECT product_id, JSON_VALUE(doc, '$.name') AS name
FROM product_docs
WHERE JSON_EXISTS(doc, '$?(@.price >= 50)')
ORDER BY product_id;

-- 4. Arrays. JSON_TABLE with the row path '$.tags[*]' turns each element into a row
--    (FOR ORDINALITY numbers them from 1); a filter on [*] tests for an element; the
--    item method size() counts.
-- check: tags_unnested
SELECT p.product_id, t.position, t.tag
FROM product_docs p,
     JSON_TABLE(p.doc, '$.tags[*]' COLUMNS (position FOR ORDINALITY,
                                            tag VARCHAR2(20) PATH '$')) t
ORDER BY p.product_id, t.position;

-- check: tag_counts
SELECT t.tag, COUNT(*) AS products
FROM product_docs p,
     JSON_TABLE(p.doc, '$.tags[*]' COLUMNS (tag VARCHAR2(20) PATH '$')) t
GROUP BY t.tag
ORDER BY products DESC, t.tag;

-- check: contains_usb
SELECT product_id FROM product_docs
WHERE JSON_EXISTS(doc, '$.tags[*]?(@ == "usb")')
ORDER BY product_id;

-- check: array_lengths
SELECT product_id, JSON_VALUE(doc, '$.tags.size()' RETURNING NUMBER) AS tag_count
FROM product_docs
ORDER BY product_id;

-- 5. JSON_TABLE turns documents into a relational result in one step: a row path, then
--    one column per value. NESTED PATH unnests an array inside each row.
-- check: json_table_rows
SELECT p.product_id, jt.name, jt.warehouse, jt.qty
FROM product_docs p,
     JSON_TABLE(p.doc, '$'
         COLUMNS (name      VARCHAR2(50) PATH '$.name',
                  warehouse VARCHAR2(20) PATH '$.stock.warehouse',
                  qty       NUMBER       PATH '$.stock.qty')) jt
ORDER BY p.product_id;

-- check: json_table_nested
SELECT p.product_id, jt.tag
FROM product_docs p,
     JSON_TABLE(p.doc, '$' COLUMNS (NESTED PATH '$.tags[*]' COLUMNS (tag VARCHAR2(20) PATH '$'))) jt
WHERE p.product_id = 4
ORDER BY jt.tag;

-- 6. Building JSON from rows: JSON_OBJECT('key' VALUE expr) for one object, JSON_ARRAYAGG
--    (with its own ORDER BY) for an array. RETURNING sets the result type (VARCHAR2(4000)
--    by default, which is too small for big arrays: use CLOB or JSON).
-- show: built_document
SELECT JSON_OBJECT(
           'dept' VALUE d.dept_name,
           'employees' VALUE JSON_ARRAYAGG(JSON_OBJECT('name' VALUE e.first_name,
                                                        'salary' VALUE e.salary)
                                           ORDER BY e.emp_id)
           RETURNING CLOB) AS doc
FROM departments d JOIN employees e ON e.dept_id = d.dept_id
WHERE d.dept_id = 7
GROUP BY d.dept_name;

-- check: built_json
WITH built AS (
    SELECT d.dept_id,
           JSON_OBJECT(
               'dept' VALUE d.dept_name,
               'employees' VALUE JSON_ARRAYAGG(JSON_OBJECT('name' VALUE e.first_name,
                                                            'salary' VALUE e.salary)
                                               ORDER BY e.emp_id)
               RETURNING CLOB) AS doc
    FROM departments d JOIN employees e ON e.dept_id = d.dept_id
    WHERE d.dept_id IN (6, 7)
    GROUP BY d.dept_id, d.dept_name
)
SELECT dept_id,
       JSON_VALUE(doc, '$.dept')                              AS dept,
       JSON_VALUE(doc, '$.employees.size()' RETURNING NUMBER) AS employees,
       CASE WHEN doc IS JSON (WITH UNIQUE KEYS) THEN 1 ELSE 0 END AS valid_object
FROM built
ORDER BY dept_id;

-- And back again: rows -> JSON -> rows.
-- check: built_json_roundtrip
WITH built AS (
    SELECT JSON_ARRAYAGG(JSON_OBJECT('name' VALUE first_name, 'salary' VALUE salary)
                         RETURNING CLOB) AS doc
    FROM employees WHERE dept_id = 7
)
SELECT r.name, r.salary
FROM built,
     JSON_TABLE(built.doc, '$[*]' COLUMNS (name   VARCHAR2(50) PATH '$.name',
                                           salary NUMBER(10,2) PATH '$.salary')) r
ORDER BY r.name;

-- 7. Changing part of a document: JSON_TRANSFORM (21c+) with SET (replace or add),
--    INSERT, REPLACE, REMOVE, APPEND operations. On the JSON type Oracle can apply the
--    change piecewise instead of rewriting the whole document.
UPDATE product_docs
SET doc = JSON_TRANSFORM(doc, SET '$.stock.qty' = 25, SET '$.on_sale' = 'true' FORMAT JSON)
WHERE product_id = 3;

UPDATE product_docs SET doc = JSON_TRANSFORM(doc, REMOVE '$.discontinued') WHERE product_id = 4;
COMMIT;

-- check: after_update
SELECT product_id,
       JSON_VALUE(doc, '$.stock.qty' RETURNING NUMBER) AS qty,
       JSON_VALUE(doc, '$.on_sale')                    AS on_sale,
       JSON_VALUE(doc, '$.discontinued')               AS discontinued
FROM product_docs
WHERE product_id IN (3, 4)
ORDER BY product_id;

-- 8. Indexing JSON, three ways:
--    a function-based B-tree index on one JSON_VALUE expression (queries must use the
--    same expression, or the equivalent dot notation);
CREATE INDEX ix_product_docs_warehouse
    ON product_docs (JSON_VALUE(doc, '$.stock.warehouse' ERROR ON ERROR NULL ON EMPTY));

--    a multivalue index (21c+): one entry per array element, used by JSON_EXISTS filters;
CREATE MULTIVALUE INDEX ix_product_docs_tags ON product_docs p (p.doc.tags.string());

--    a JSON search index (CREATE SEARCH INDEX ix ON product_docs (doc) FOR JSON) indexes
--    every key and value of every document for ad-hoc JSON_EXISTS and JSON_TEXTCONTAINS
--    queries. It is built on Oracle Text, which the Free container image used here does not
--    install (ORA-29833 "indextype does not exist"), so it is not created in this script.

EXPLAIN PLAN FOR
SELECT product_id FROM product_docs
WHERE JSON_VALUE(doc, '$.stock.warehouse' ERROR ON ERROR NULL ON EMPTY) = 'London';

-- show: function_index_plan
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC'));

EXPLAIN PLAN FOR
SELECT product_id FROM product_docs p WHERE JSON_EXISTS(p.doc, '$.tags?(@ == "usb")');

-- show: multivalue_index_plan
SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, NULL, 'BASIC'));

-- check: containment_query
SELECT product_id FROM product_docs
WHERE JSON_EXISTS(doc, '$.stock?(@.warehouse == "London")')
ORDER BY product_id;
