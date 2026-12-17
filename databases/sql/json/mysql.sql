-- JSON in a relational database: store, extract, unnest, build, update, index (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/json DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql.
--
-- MySQL's JSON type (5.7+) validates the text on insert and stores a binary form (keys
-- sorted, duplicates removed: the last one wins), so reading one key does not re-parse the
-- document. Paths are written '$.key.sub[0]'.
-- The checks compare extracted scalar values, never whole documents, because each
-- database prints keys in a different order and with different spacing.

-- 1. Storing JSON. Invalid JSON is rejected by the type itself (error 3140).
CREATE TABLE product_docs (
    product_id INT  PRIMARY KEY,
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

-- expect-error
INSERT INTO product_docs VALUES (5, '{"name": "Broken", "price": }');

-- 2. Extracting values. JSON_EXTRACT(doc, path), shorthand doc->'$.path', returns JSON
--    (strings keep their quotes); doc->>'$.path' = JSON_UNQUOTE(JSON_EXTRACT(...)) returns
--    plain text. A missing path gives NULL. Numbers come out as text: cast them.
-- check: extract_scalars
SELECT product_id,
       doc ->> '$.name'                             AS name,
       CAST(doc ->> '$.price' AS DECIMAL(10,2))     AS price,
       doc ->> '$.specs.format'                     AS format,
       doc ->> '$.discontinued'                     AS discontinued
FROM product_docs
ORDER BY product_id;

-- JSON_VALUE (8.0.21+) extracts a scalar with a typed RETURNING clause.
-- check: json_value_standard
SELECT product_id, JSON_VALUE(doc, '$.stock.qty' RETURNING SIGNED) AS qty
FROM product_docs
ORDER BY product_id;

-- 3. Filtering on nested values and on numbers.
-- check: nested_filter
SELECT product_id, doc ->> '$.name' AS name
FROM product_docs
WHERE doc ->> '$.stock.warehouse' = 'London'
ORDER BY product_id;

-- check: numeric_filter
SELECT product_id, doc ->> '$.name' AS name
FROM product_docs
WHERE CAST(doc ->> '$.price' AS DECIMAL(10,2)) >= 50
ORDER BY product_id;

-- 4. Arrays. JSON_TABLE with the row path '$.tags[*]' turns each element into a row
--    (FOR ORDINALITY numbers them from 1); MEMBER OF (8.0.17+) or JSON_CONTAINS tests
--    for an element; JSON_LENGTH counts.
-- check: tags_unnested
SELECT p.product_id, t.position, t.tag
FROM product_docs p,
     JSON_TABLE(p.doc, '$.tags[*]' COLUMNS (position FOR ORDINALITY,
                                            tag VARCHAR(20) PATH '$')) AS t
ORDER BY p.product_id, t.position;

-- check: tag_counts
SELECT t.tag, COUNT(*) AS products
FROM product_docs p,
     JSON_TABLE(p.doc, '$.tags[*]' COLUMNS (tag VARCHAR(20) PATH '$')) AS t
GROUP BY t.tag
ORDER BY products DESC, t.tag;

-- check: contains_usb
SELECT product_id FROM product_docs WHERE 'usb' MEMBER OF (doc -> '$.tags') ORDER BY product_id;

-- check: array_lengths
SELECT product_id, JSON_LENGTH(doc, '$.tags') AS tag_count
FROM product_docs
ORDER BY product_id;

-- 5. JSON_TABLE (8.0.4+) turns documents into a relational result in one step: a row
--    path, then one column per value. NESTED PATH unnests an array inside each row.
-- check: json_table_rows
SELECT p.product_id, jt.name, jt.warehouse, jt.qty
FROM product_docs p,
     JSON_TABLE(p.doc, '$'
         COLUMNS (name      VARCHAR(50) PATH '$.name',
                  warehouse VARCHAR(20) PATH '$.stock.warehouse',
                  qty       INT         PATH '$.stock.qty')) AS jt
ORDER BY p.product_id;

-- check: json_table_nested
SELECT p.product_id, jt.tag
FROM product_docs p,
     JSON_TABLE(p.doc, '$' COLUMNS (NESTED PATH '$.tags[*]' COLUMNS (tag VARCHAR(20) PATH '$'))) AS jt
WHERE p.product_id = 4
ORDER BY jt.tag;

-- 6. Building JSON from rows: JSON_OBJECT for one object, JSON_ARRAYAGG for an array.
--    MySQL's JSON_ARRAYAGG takes no ORDER BY: the element order is not defined. The result
--    is compared by extracting from it.
-- show: built_document
SELECT JSON_OBJECT(
           'dept', d.dept_name,
           'employees', JSON_ARRAYAGG(JSON_OBJECT('name', e.first_name, 'salary', e.salary))) AS doc
FROM departments d JOIN employees e ON e.dept_id = d.dept_id
WHERE d.dept_id = 7
GROUP BY d.dept_name;

-- check: built_json
WITH built AS (
    SELECT d.dept_id,
           JSON_OBJECT(
               'dept', d.dept_name,
               'employees', JSON_ARRAYAGG(JSON_OBJECT('name', e.first_name, 'salary', e.salary))) AS doc
    FROM departments d JOIN employees e ON e.dept_id = d.dept_id
    WHERE d.dept_id IN (6, 7)
    GROUP BY d.dept_id, d.dept_name
)
SELECT dept_id,
       doc ->> '$.dept'                 AS dept,
       JSON_LENGTH(doc, '$.employees')  AS employees,
       CASE WHEN JSON_VALID(doc) AND JSON_TYPE(doc) = 'OBJECT' THEN 1 ELSE 0 END AS valid_object
FROM built
ORDER BY dept_id;

-- And back again: rows -> JSON -> rows.
-- check: built_json_roundtrip
WITH built AS (
    SELECT JSON_ARRAYAGG(JSON_OBJECT('name', first_name, 'salary', salary)) AS doc
    FROM employees WHERE dept_id = 7
)
SELECT r.name, r.salary
FROM built,
     JSON_TABLE(built.doc, '$[*]' COLUMNS (name   VARCHAR(50)   PATH '$.name',
                                           salary DECIMAL(10,2) PATH '$.salary')) AS r
ORDER BY r.name;

-- 7. Changing part of a document: JSON_SET replaces or adds, JSON_REPLACE only replaces,
--    JSON_INSERT only adds, JSON_REMOVE deletes. Small in-place changes are written as
--    partial updates (only the changed bytes go to the binary log with
--    binlog_row_value_options = PARTIAL_JSON).
UPDATE product_docs
SET doc = JSON_SET(doc, '$.stock.qty', 25, '$.on_sale', TRUE)
WHERE product_id = 3;

UPDATE product_docs SET doc = JSON_REMOVE(doc, '$.discontinued') WHERE product_id = 4;

-- check: after_update
SELECT product_id,
       CAST(doc ->> '$.stock.qty' AS SIGNED) AS qty,
       doc ->> '$.on_sale'                   AS on_sale,
       doc ->> '$.discontinued'              AS discontinued
FROM product_docs
WHERE product_id IN (3, 4)
ORDER BY product_id;

-- 8. Indexing JSON. A JSON column cannot be indexed directly. Two ways:
--    a generated column that extracts the value (VIRTUAL: computed on read, only the index
--    stores it), with an ordinary index on it. The optimizer also uses it for queries
--    written with the same expression (doc ->> '$.stock.warehouse').
ALTER TABLE product_docs
    ADD COLUMN warehouse VARCHAR(20) GENERATED ALWAYS AS (doc ->> '$.stock.warehouse') VIRTUAL,
    ADD INDEX ix_product_docs_warehouse (warehouse);

--    and a multi-valued index (8.0.17+): one index entry per array element, used by
--    MEMBER OF, JSON_CONTAINS and JSON_OVERLAPS.
CREATE INDEX ix_product_docs_tags ON product_docs ((CAST(doc -> '$.tags' AS CHAR(20) ARRAY)));

-- show: generated_column_plan
EXPLAIN SELECT product_id FROM product_docs WHERE doc ->> '$.stock.warehouse' = 'London';

-- show: multi_valued_index_plan
EXPLAIN SELECT product_id FROM product_docs WHERE 'usb' MEMBER OF (doc -> '$.tags');

-- check: containment_query
SELECT product_id FROM product_docs
WHERE JSON_CONTAINS(doc, '{"stock": {"warehouse": "London"}}')
ORDER BY product_id;
