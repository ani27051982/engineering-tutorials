-- jsonb in PostgreSQL: operators, updates, SQL/JSON path and GIN indexes
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=postgresql/jsonb DB=postgresql   (from databases/)
-- By hand: psql -f ../../sql/seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- jsonb stores JSON already parsed into a binary tree: keys are de-duplicated and sorted,
-- whitespace is gone, and every operator below works without re-parsing text. That is
-- why jsonb (not json) is the type to use for anything you query or index. The lesson
-- gives every product of the shared seed a small specification document.

CREATE TABLE product_specs (
    product_id INTEGER PRIMARY KEY REFERENCES products (product_id),
    spec       JSONB NOT NULL
);

INSERT INTO product_specs (product_id, spec) VALUES
 (1,  '{"format": "paperback", "pages": 210, "tags": ["sql", "reference"], "publisher": {"name": "Byte Press", "country": "UK"}}'),
 (2,  '{"format": "hardcover", "pages": 560, "tags": ["architecture", "databases"], "publisher": {"name": "Byte Press", "country": "UK"}}'),
 (3,  '{"brand": "Keyz", "wireless": false, "colors": ["black", "white"], "warranty": {"years": 2}, "dimensions": {"w": 44, "d": 13}}'),
 (4,  '{"brand": "Hush", "wireless": true, "colors": ["black", "silver"], "warranty": {"years": 2}, "battery_hours": 30}'),
 (5,  '{"brand": "Portly", "wireless": false, "colors": ["grey"], "ports": ["hdmi", "usb-a", "usb-c"]}'),
 (6,  '{"material": "oak", "adjustable": true, "warranty": {"years": 5}, "dimensions": {"w": 140, "d": 70}}'),
 (7,  '{"material": "steel", "colors": ["black"], "bulb": "LED"}'),
 (8,  '{"material": "mesh", "adjustable": true, "warranty": {"years": 3}, "colors": ["black", "grey"]}'),
 (9,  '{"material": "aluminium", "adjustable": true, "colors": ["silver"]}'),
 (10, '{"brand": "Lensly", "wireless": false, "resolution": "1080p", "colors": ["black"]}');

-- 1. json keeps the text exactly as written (duplicate keys, spacing, key order);
--    jsonb normalises it: the LAST duplicate key wins and keys come back sorted
--    (shorter keys first, then byte order). Compare documents as jsonb, never as text.
-- check: json_vs_jsonb
SELECT '{"b": 1, "a": 2, "a": 3}'::json::text  AS as_json,
       '{"b": 1, "a": 2, "a": 3}'::jsonb::text AS as_jsonb,
       '{"a":1,"b":2}'::jsonb = '{"b": 2, "a": 1}'::jsonb AS jsonb_equal;

-- 2. The four access operators. -> returns jsonb (keep navigating), ->> returns text
--    (for comparisons and output). #> and #>> take a path as a text array.
--    A missing key is not an error: the result is simply NULL.
-- check: access_operators
SELECT p.product_name,
       s.spec -> 'warranty'             AS warranty_jsonb,
       s.spec -> 'warranty' ->> 'years' AS warranty_years_text,
       s.spec #>> '{dimensions,w}'      AS width,
       s.spec -> 'colors' ->> 0         AS first_color
FROM products p
JOIN product_specs s USING (product_id)
WHERE p.category <> 'Books'
ORDER BY p.product_id;

-- 3. ->> gives text, so cast before comparing numbers: '30' > '200' as text.
-- check: cast_before_compare
SELECT p.product_name, (s.spec ->> 'pages')::int AS pages
FROM products p
JOIN product_specs s USING (product_id)
WHERE (s.spec ->> 'pages')::int > 300
ORDER BY p.product_id;

-- 4. Containment @> asks "does the left document contain this fragment?". It matches
--    nested objects and array members, and it is the operator GIN indexes serve best.
-- check: containment
SELECT product_id
FROM product_specs
WHERE spec @> '{"colors": ["black"], "warranty": {"years": 2}}'
ORDER BY product_id;

-- 5. Key existence: ? (this key), ?| (any of these keys), ?& (all of these keys).
--    ? also finds a string element of a top-level array, but not keys of nested objects.
--    Applied to a missing key (product 6 has no colors) the result is NULL, not false.
-- check: key_exists
SELECT product_id,
       spec ? 'wireless'                       AS has_wireless,
       spec ?| ARRAY['battery_hours', 'ports'] AS has_battery_or_ports,
       spec ?& ARRAY['material', 'adjustable'] AS has_material_and_adjustable,
       spec -> 'colors' ? 'silver'             AS comes_in_silver
FROM product_specs
WHERE product_id BETWEEN 3 AND 9
ORDER BY product_id;

-- 6. Expanding documents into rows: jsonb_array_elements_text for arrays,
--    jsonb_each_text for the key/value pairs of an object.
-- check: colors_as_rows
SELECT c.color, COUNT(*) AS products
FROM product_specs s
CROSS JOIN LATERAL jsonb_array_elements_text(s.spec -> 'colors') AS c(color)
GROUP BY c.color
ORDER BY products DESC, c.color;

-- 7. Building jsonb from relational rows: jsonb_build_object and jsonb_agg.
-- check: build_json
SELECT category,
       jsonb_agg(jsonb_build_object('id', product_id, 'price', unit_price) ORDER BY product_id) AS items
FROM products
GROUP BY category
ORDER BY category;

-- 8. Updating inside a document. jsonb is immutable: every change writes a whole new
--    document (and a new row version), so very large, often-updated documents are slow.
--    jsonb_set replaces (or with create_if_missing = true, adds) the value at a path;
--    jsonb_insert adds into an array before (or after) a position; || merges top-level
--    keys (right side wins); - removes a key or an array element.
UPDATE product_specs
SET spec = jsonb_set(spec, '{warranty,years}', '3')
WHERE product_id = 4;

UPDATE product_specs
SET spec = jsonb_set(spec, '{warranty}', '{"years": 1}', true)
WHERE product_id = 7;

UPDATE product_specs
SET spec = jsonb_insert(spec, '{colors,0}', '"navy"')
WHERE product_id = 8;

UPDATE product_specs
SET spec = (spec || '{"bulb": "LED 9W", "dimmable": true}') - 'colors'
WHERE product_id = 7;

-- check: after_updates
SELECT product_id, spec
FROM product_specs
WHERE product_id IN (4, 7, 8)
ORDER BY product_id;

-- 9. jsonb_set on a path whose parent does not exist does nothing (no error):
--    create_if_missing only creates the LAST step of the path.
-- check: jsonb_set_missing_parent
SELECT jsonb_set('{"a": 1}'::jsonb, '{b,c}', '2')       AS parent_missing,
       jsonb_set('{"a": 1}'::jsonb, '{b}', '{"c": 2}') AS build_parent_yourself;

-- 10. SQL/JSON path (the SQL:2016 standard). jsonb_path_query returns one row per match;
--     filters use ? (@ ...), and $var placeholders come from the vars argument.
-- check: path_query
SELECT s.product_id,
       jsonb_path_query(s.spec, '$.colors[*] ? (@ starts with "b" || @ == "silver")') AS color
FROM product_specs s
WHERE s.product_id IN (3, 4, 9)
ORDER BY s.product_id, color;

-- check: path_with_vars
SELECT product_id,
       jsonb_path_query_first(spec, '$.warranty.years') AS years
FROM product_specs
WHERE jsonb_path_exists(spec, '$.warranty ? (@.years >= $min)', '{"min": 3}')
ORDER BY product_id;

-- 11. @? (does the path match anything?) and @@ (is the path predicate true?) are the
--     operator forms of jsonb_path_exists / jsonb_path_match. A GIN index helps them only with
--     equality (==): a range such as >= is not in the index, so every document is checked.
-- check: path_operators
SELECT product_id
FROM product_specs
WHERE spec @? '$.dimensions ? (@.w > 100)'
   OR spec @@ '$.battery_hours >= 24'
ORDER BY product_id;

-- 12. Strict versus lax mode. Lax (the default) unwraps arrays and ignores missing keys;
--     strict raises an error on a structural mismatch.
-- check: lax_mode
SELECT jsonb_path_query_array('{"a": [1, 2]}', 'lax $.a.b')   AS lax_missing_key,
       jsonb_path_query_array('{"a": [1, 2]}', 'lax $.a ? (@ > 1)') AS lax_unwrapped;

-- expect-error
SELECT jsonb_path_query('{"a": [1, 2]}', 'strict $.a.b');

-- 13. GIN indexes. The default operator class jsonb_ops indexes every key and value, so it
--     serves @>, ?, ?|, ?&, @? and @@. jsonb_path_ops hashes whole paths to values: the
--     index is smaller and faster for @>, but cannot answer the key-exists operators.
--     A table this small would always be scanned, so the plans below turn seq scans off.
CREATE INDEX product_specs_gin_default ON product_specs USING gin (spec);
CREATE INDEX product_specs_gin_path    ON product_specs USING gin (spec jsonb_path_ops);

-- check: index_opclasses
SELECT i.indexrelid::regclass::text AS index_name, am.amname AS method, oc.opcname AS opclass
FROM pg_index i
JOIN pg_class c   ON c.oid = i.indexrelid
JOIN pg_am am     ON am.oid = c.relam
JOIN pg_opclass oc ON oc.oid = i.indclass[0]
WHERE i.indrelid = 'product_specs'::regclass AND am.amname = 'gin'
ORDER BY index_name;

SET enable_seqscan = off;

-- Containment: both indexes qualify; the planner picks one (usually the smaller path_ops).
-- show: plan_containment
EXPLAIN (COSTS OFF) SELECT product_id FROM product_specs WHERE spec @> '{"adjustable": true}';

-- Key existence: only the default jsonb_ops index can answer ?.
DROP INDEX product_specs_gin_default;

-- show: plan_key_exists_path_ops_only
EXPLAIN (COSTS OFF) SELECT product_id FROM product_specs WHERE spec ? 'wireless';

CREATE INDEX product_specs_gin_default ON product_specs USING gin (spec);

-- show: plan_key_exists_default_ops
EXPLAIN (COSTS OFF) SELECT product_id FROM product_specs WHERE spec ? 'wireless';

-- 14. Neither GIN class helps ->> = 'value' comparisons on one key: index that expression
--     with a B-tree instead (it also supports ranges and ORDER BY).
CREATE INDEX product_specs_brand ON product_specs ((spec ->> 'brand'));

-- show: plan_expression_index
EXPLAIN (COSTS OFF) SELECT product_id FROM product_specs WHERE spec ->> 'brand' = 'Hush';

RESET enable_seqscan;

-- The index changes the plan, never the answer.
-- check: brand_lookup
SELECT product_id, spec ->> 'brand' AS brand
FROM product_specs
WHERE spec ->> 'brand' IN ('Hush', 'Lensly')
ORDER BY product_id;
