-- JSON in a relational database: store, extract, unnest, build, update, index (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/json DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--
-- SQL Server 2016-2022 has no JSON data type: documents are stored as NVARCHAR(MAX) text,
-- and a CHECK (ISJSON(...)) constraint keeps them valid. The JSON functions parse the text
-- on every call. (SQL Server 2025 adds a native json type, JSON_ARRAYAGG/JSON_OBJECTAGG and a
-- JSON index; this lesson sticks to what 2022 has.) Paths are written '$.key.sub[0]'.
-- The checks compare extracted scalar values, never whole documents, because each
-- database prints keys in a different order and with different spacing.

-- 1. Storing JSON. ISJSON(text, OBJECT) (the type argument is new in 2022) accepts only a
--    JSON object; without the constraint any text would be accepted.
CREATE TABLE product_docs (
    product_id INT PRIMARY KEY,
    doc        NVARCHAR(MAX) NOT NULL,
    CONSTRAINT ck_product_docs_json CHECK (ISJSON(doc, OBJECT) = 1)
);

INSERT INTO product_docs VALUES (1, N'{"name": "SQL Pocket Guide", "price": 25, "tags": ["sql", "reference"],
  "specs": {"pages": 250, "format": "paperback"}, "stock": {"warehouse": "London", "qty": 40}}');
INSERT INTO product_docs VALUES (2, N'{"name": "Mechanical Keyboard", "price": 120, "tags": ["hardware", "usb"],
  "specs": {"switch": "brown", "layout": "UK"}, "stock": {"warehouse": "Pune", "qty": 15}}');
INSERT INTO product_docs VALUES (3, N'{"name": "Desk Lamp", "price": 35.5, "tags": ["home"],
  "stock": {"warehouse": "London", "qty": 0}}');
INSERT INTO product_docs VALUES (4, N'{"name": "Webcam", "price": 70, "tags": ["hardware", "usb", "video"],
  "specs": {"resolution": "1080p"}, "stock": {"warehouse": "Berlin", "qty": 8}, "discontinued": true}');

-- expect-error
INSERT INTO product_docs VALUES (5, N'{"name": "Broken", "price": }');

-- 2. Extracting values. JSON_VALUE returns one scalar as NVARCHAR(4000) (cast it);
--    JSON_QUERY returns an object or array. In the default lax mode a missing path gives
--    NULL; 'strict $.path' raises an error instead.
-- check: extract_scalars
SELECT product_id,
       JSON_VALUE(doc, '$.name')                         AS name,
       CAST(JSON_VALUE(doc, '$.price') AS DECIMAL(10,2)) AS price,
       JSON_VALUE(doc, '$.specs.format')                 AS format,
       JSON_VALUE(doc, '$.discontinued')                 AS discontinued
FROM product_docs
ORDER BY product_id;

-- There is no RETURNING clause in 2022: CAST the text.
-- check: json_value_standard
SELECT product_id, CAST(JSON_VALUE(doc, '$.stock.qty') AS INT) AS qty
FROM product_docs
ORDER BY product_id;

-- 3. Filtering on nested values and on numbers.
-- check: nested_filter
SELECT product_id, JSON_VALUE(doc, '$.name') AS name
FROM product_docs
WHERE JSON_VALUE(doc, '$.stock.warehouse') = 'London'
ORDER BY product_id;

-- check: numeric_filter
SELECT product_id, JSON_VALUE(doc, '$.name') AS name
FROM product_docs
WHERE CAST(JSON_VALUE(doc, '$.price') AS DECIMAL(10,2)) >= 50
ORDER BY product_id;

-- 4. Arrays. OPENJSON(doc, '$.tags') returns one row per element with the columns
--    [key] (the 0-based position, as text), value and type. CROSS APPLY runs it per row.
-- check: tags_unnested
SELECT p.product_id, CAST(t.[key] AS INT) + 1 AS position, t.value AS tag
FROM product_docs p
CROSS APPLY OPENJSON(p.doc, '$.tags') t
ORDER BY p.product_id, position;

-- check: tag_counts
SELECT t.value AS tag, COUNT(*) AS products
FROM product_docs p
CROSS APPLY OPENJSON(p.doc, '$.tags') t
GROUP BY t.value
ORDER BY products DESC, tag;

-- check: contains_usb
SELECT product_id FROM product_docs p
WHERE EXISTS (SELECT 1 FROM OPENJSON(p.doc, '$.tags') WHERE value = 'usb')
ORDER BY product_id;

-- check: array_lengths
SELECT product_id, (SELECT COUNT(*) FROM OPENJSON(p.doc, '$.tags')) AS tag_count
FROM product_docs p
ORDER BY product_id;

-- 5. OPENJSON ... WITH (column type 'path') is SQL Server's JSON_TABLE: documents become a
--    relational result in one step.
-- check: json_table_rows
SELECT p.product_id, jt.name, jt.warehouse, jt.qty
FROM product_docs p
CROSS APPLY OPENJSON(p.doc)
    WITH (name      NVARCHAR(50) '$.name',
          warehouse NVARCHAR(20) '$.stock.warehouse',
          qty       INT          '$.stock.qty') jt
ORDER BY p.product_id;

-- check: json_table_nested
SELECT p.product_id, jt.tag
FROM product_docs p
CROSS APPLY OPENJSON(p.doc, '$.tags') WITH (tag NVARCHAR(20) '$') jt
WHERE p.product_id = 4
ORDER BY jt.tag;

-- 6. Building JSON from rows. FOR JSON PATH turns a result set into a JSON array (column
--    aliases become keys, 'a.b' aliases nest); WITHOUT_ARRAY_WRAPPER gives a single object;
--    a nested FOR JSON subquery becomes a nested array. JSON_OBJECT and JSON_ARRAY are new
--    in 2022 (JSON_ARRAYAGG is not: it arrived in Azure SQL and SQL Server 2025).
-- show: built_document
SELECT d.dept_name AS dept,
       (SELECT e.first_name AS name, e.salary
        FROM employees e WHERE e.dept_id = d.dept_id
        ORDER BY e.emp_id
        FOR JSON PATH) AS employees
FROM departments d
WHERE d.dept_id = 7
FOR JSON PATH, WITHOUT_ARRAY_WRAPPER;

-- show: json_object_2022
SELECT JSON_OBJECT('name': first_name, 'tags': JSON_ARRAY(job_title, 'staff')) AS doc
FROM employees WHERE emp_id = 10;

-- check: built_json
WITH built AS (
    SELECT d.dept_id,
           (SELECT d.dept_name AS dept,
                   (SELECT e.first_name AS name, e.salary
                    FROM employees e WHERE e.dept_id = d.dept_id
                    ORDER BY e.emp_id
                    FOR JSON PATH) AS employees
            FOR JSON PATH, WITHOUT_ARRAY_WRAPPER) AS doc
    FROM departments d
    WHERE d.dept_id IN (6, 7)
)
SELECT dept_id,
       JSON_VALUE(doc, '$.dept')                           AS dept,
       (SELECT COUNT(*) FROM OPENJSON(doc, '$.employees')) AS employees,
       ISJSON(doc, OBJECT)                                 AS valid_object
FROM built
ORDER BY dept_id;

-- And back again: rows -> JSON -> rows.
-- check: built_json_roundtrip
WITH built AS (
    SELECT (SELECT first_name AS name, salary FROM employees WHERE dept_id = 7 FOR JSON PATH) AS doc
)
SELECT r.name, r.salary
FROM built
CROSS APPLY OPENJSON(built.doc) WITH (name NVARCHAR(50) '$.name', salary DECIMAL(10,2) '$.salary') r
ORDER BY r.name;

-- 7. Changing part of a document: JSON_MODIFY(doc, path, value) replaces or adds one value
--    (nest calls for several); a NULL value removes the key in lax mode. A BIT becomes
--    true/false. The whole NVARCHAR value is rewritten.
UPDATE product_docs
SET doc = JSON_MODIFY(JSON_MODIFY(doc, '$.stock.qty', 25), '$.on_sale', CAST(1 AS BIT))
WHERE product_id = 3;

UPDATE product_docs SET doc = JSON_MODIFY(doc, '$.discontinued', NULL) WHERE product_id = 4;

-- check: after_update
SELECT product_id,
       CAST(JSON_VALUE(doc, '$.stock.qty') AS INT) AS qty,
       JSON_VALUE(doc, '$.on_sale')                AS on_sale,
       JSON_VALUE(doc, '$.discontinued')           AS discontinued
FROM product_docs
WHERE product_id IN (3, 4)
ORDER BY product_id;

-- 8. Indexing JSON: a computed column that extracts the value, and an index on it. The
--    optimizer matches a query's JSON_VALUE(doc, '$.stock.warehouse') to the column, so
--    queries need not mention it. (JSON_VALUE is NVARCHAR(4000): the index warns that keys
--    over 1700 bytes would fail; CAST it in the column if values can be long.)
--    There is no index for "any element of an array": use a child table, or full-text.
ALTER TABLE product_docs ADD warehouse AS JSON_VALUE(doc, '$.stock.warehouse');

CREATE INDEX ix_product_docs_warehouse ON product_docs (warehouse);
GO

SET SHOWPLAN_TEXT ON;
GO
-- show: computed_column_plan
SELECT product_id FROM product_docs WITH (INDEX (ix_product_docs_warehouse))
WHERE JSON_VALUE(doc, '$.stock.warehouse') = 'London';
GO
SET SHOWPLAN_TEXT OFF;
GO

-- No containment operator: compare the extracted value (served by the index above).
-- check: containment_query
SELECT product_id FROM product_docs
WHERE JSON_VALUE(doc, '$.stock.warehouse') = 'London'
ORDER BY product_id;
