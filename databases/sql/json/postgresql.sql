-- JSON in a relational database: store, extract, unnest, build, update, index (PostgreSQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/json DB=postgresql   (from databases/)
-- By hand: psql -f ../seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- PostgreSQL has two types: json keeps the text as typed (spaces, key order, duplicate
-- keys) and re-parses it on every access; jsonb stores a parsed binary form (keys sorted,
-- duplicates removed), is faster to query and can be indexed. Use jsonb.
-- The checks compare extracted scalar values, never whole documents, because each
-- database prints keys in a different order and with different spacing.

-- 1. Storing JSON. Invalid JSON is rejected by the type itself.
CREATE TABLE product_docs (
    product_id INTEGER PRIMARY KEY,
    doc        JSONB NOT NULL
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

-- 2. Extracting values. -> returns jsonb, ->> returns text; #>> takes a path array.
--    A missing key gives NULL, not an error. Numbers come out as text: cast them.
-- check: extract_scalars
SELECT product_id,
       doc ->> 'name'                    AS name,
       (doc ->> 'price')::NUMERIC(10,2)  AS price,
       doc #>> '{specs,format}'          AS format,
       doc ->> 'discontinued'            AS discontinued
FROM product_docs
ORDER BY product_id;

-- The SQL/JSON standard functions work too (PostgreSQL 17+): JSON_VALUE for a scalar,
-- with a typed RETURNING clause.
-- check: json_value_standard
SELECT product_id, JSON_VALUE(doc, '$.stock.qty' RETURNING INTEGER) AS qty
FROM product_docs
ORDER BY product_id;

-- 3. Filtering on nested values and on numbers.
-- check: nested_filter
SELECT product_id, doc ->> 'name' AS name
FROM product_docs
WHERE doc -> 'stock' ->> 'warehouse' = 'London'
ORDER BY product_id;

-- check: numeric_filter
SELECT product_id, doc ->> 'name' AS name
FROM product_docs
WHERE (doc ->> 'price')::NUMERIC >= 50
ORDER BY product_id;

-- 4. Arrays. jsonb_array_elements_text turns an array into rows (WITH ORDINALITY numbers
--    them from 1); jsonb_array_length counts; @> tests containment (index-friendly).
-- check: tags_unnested
SELECT p.product_id, t.position, t.tag
FROM product_docs p
CROSS JOIN LATERAL jsonb_array_elements_text(p.doc -> 'tags') WITH ORDINALITY AS t(tag, position)
ORDER BY p.product_id, t.position;

-- check: tag_counts
SELECT t.tag, COUNT(*) AS products
FROM product_docs p
CROSS JOIN LATERAL jsonb_array_elements_text(p.doc -> 'tags') AS t(tag)
GROUP BY t.tag
ORDER BY products DESC, t.tag;

-- check: contains_usb
SELECT product_id FROM product_docs WHERE doc -> 'tags' @> '["usb"]' ORDER BY product_id;

-- check: array_lengths
SELECT product_id, jsonb_array_length(doc -> 'tags') AS tag_count
FROM product_docs
ORDER BY product_id;

-- 5. JSON_TABLE (SQL standard, PostgreSQL 17+) turns documents into a relational result in
--    one step: a row path, then one column per value. NESTED PATH unnests the array.
-- check: json_table_rows
SELECT p.product_id, jt.name, jt.warehouse, jt.qty
FROM product_docs p,
     JSON_TABLE(p.doc, '$'
         COLUMNS (name      VARCHAR(50) PATH '$.name',
                  warehouse VARCHAR(20) PATH '$.stock.warehouse',
                  qty       INTEGER     PATH '$.stock.qty')) AS jt
ORDER BY p.product_id;

-- check: json_table_nested
SELECT p.product_id, jt.tag
FROM product_docs p,
     JSON_TABLE(p.doc, '$' COLUMNS (NESTED PATH '$.tags[*]' COLUMNS (tag VARCHAR(20) PATH '$'))) AS jt
WHERE p.product_id = 4
ORDER BY jt.tag;

-- 6. Building JSON from rows: json_build_object for one object, json_agg for an array
--    (with its own ORDER BY). The result is compared by extracting from it.
-- show: built_document
SELECT json_build_object(
           'dept', d.dept_name,
           'employees', json_agg(json_build_object('name', e.first_name, 'salary', e.salary)
                                 ORDER BY e.emp_id)) AS doc
FROM departments d JOIN employees e ON e.dept_id = d.dept_id
WHERE d.dept_id = 7
GROUP BY d.dept_name;

-- check: built_json
WITH built AS (
    SELECT d.dept_id,
           jsonb_build_object(
               'dept', d.dept_name,
               'employees', jsonb_agg(jsonb_build_object('name', e.first_name, 'salary', e.salary)
                                      ORDER BY e.emp_id)) AS doc
    FROM departments d JOIN employees e ON e.dept_id = d.dept_id
    WHERE d.dept_id IN (6, 7)
    GROUP BY d.dept_id, d.dept_name
)
SELECT dept_id,
       doc ->> 'dept'                          AS dept,
       jsonb_array_length(doc -> 'employees')  AS employees,
       CASE WHEN doc::text IS JSON OBJECT THEN 1 ELSE 0 END AS valid_object
FROM built
ORDER BY dept_id;

-- And back again: rows -> JSON -> rows (jsonb_to_recordset reads an array of objects).
-- check: built_json_roundtrip
WITH built AS (
    SELECT jsonb_agg(jsonb_build_object('name', first_name, 'salary', salary)) AS doc
    FROM employees WHERE dept_id = 7
)
SELECT r.name, r.salary
FROM built, jsonb_to_recordset(built.doc) AS r(name VARCHAR(50), salary NUMERIC(10,2))
ORDER BY r.name;

-- 7. Changing part of a document: jsonb_set replaces the value at a path (and can add a
--    key); || merges objects; - removes a key. The whole value is rewritten either way.
UPDATE product_docs
SET doc = jsonb_set(doc, '{stock,qty}', '25') || '{"on_sale": true}'
WHERE product_id = 3;

UPDATE product_docs SET doc = doc - 'discontinued' WHERE product_id = 4;

-- check: after_update
SELECT product_id,
       (doc #>> '{stock,qty}')::INTEGER AS qty,
       doc ->> 'on_sale'                AS on_sale,
       doc ->> 'discontinued'           AS discontinued
FROM product_docs
WHERE product_id IN (3, 4)
ORDER BY product_id;

-- 8. Indexing JSON. A GIN index covers containment (@>, ?) on any key; jsonb_path_ops is
--    smaller and supports only @>. A B-tree expression index covers one extracted value.
CREATE INDEX ix_product_docs_gin ON product_docs USING GIN (doc jsonb_path_ops);
CREATE INDEX ix_product_docs_warehouse ON product_docs ((doc -> 'stock' ->> 'warehouse'));

-- Four rows are too few for the planner to choose an index on its own; switch sequential
-- scans off to see the plans it would use on a big table.
SET enable_seqscan = off;

-- show: gin_plan
EXPLAIN (COSTS OFF) SELECT product_id FROM product_docs WHERE doc @> '{"tags": ["usb"]}';

-- show: expression_index_plan
EXPLAIN (COSTS OFF)
SELECT product_id FROM product_docs WHERE doc -> 'stock' ->> 'warehouse' = 'London';

RESET enable_seqscan;

-- check: containment_query
SELECT product_id FROM product_docs WHERE doc @> '{"stock": {"warehouse": "London"}}'
ORDER BY product_id;
