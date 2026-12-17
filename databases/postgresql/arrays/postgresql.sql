-- Arrays in PostgreSQL: array columns, ANY/ALL, unnest, array_agg and GIN indexes
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=postgresql/arrays DB=postgresql   (from databases/)
-- By hand: psql -f ../../sql/seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- Any PostgreSQL type can be an array element, and an array is a single value: it can be a
-- column, a function argument or a query result. Arrays are ideal for small, ordered lists
-- that belong to one row (tags, a few scores). They are not a replacement for a child
-- table when the elements need their own keys, foreign keys or frequent single updates.

CREATE TABLE product_tags (
    product_id INTEGER PRIMARY KEY REFERENCES products (product_id),
    tags       TEXT[]    NOT NULL,
    ratings    INTEGER[] NOT NULL DEFAULT '{}'
);

-- Two ways to write an array: the text literal '{a,b}' and the ARRAY[...] constructor.
INSERT INTO product_tags (product_id, tags, ratings) VALUES
 (1,  '{books,sql,beginner}',            '{5,4,5}'),
 (2,  '{books,databases,architecture}',  '{5,5,4,5}'),
 (3,  ARRAY['electronics','keyboard','office'], ARRAY[4,3,5]),
 (4,  ARRAY['electronics','audio','travel'],    ARRAY[5,5]),
 (5,  ARRAY['electronics','office'],            ARRAY[3,2,4]),
 (6,  ARRAY['furniture','office','ergonomic'],  ARRAY[5,4]),
 (7,  ARRAY['furniture','lighting'],            ARRAY[]::INTEGER[]),
 (8,  ARRAY['furniture','office','ergonomic'],  ARRAY[4,4,5]),
 (9,  ARRAY['furniture','office'],              ARRAY[4]),
 (10, ARRAY['electronics','video','office'],    ARRAY[3,4]);

-- 1. Subscripts start at 1. Out-of-range subscripts and slices do not fail: they return
--    NULL or an empty array. cardinality counts all elements; array_length(a, 1) returns
--    NULL (not 0) for an empty array, a classic surprise in WHERE clauses.
-- check: subscripts_and_length
SELECT product_id,
       tags[1]                 AS first_tag,
       tags[2:3]               AS second_and_third,
       tags[9]                 AS out_of_range,
       cardinality(ratings)    AS n_ratings,
       array_length(ratings, 1) AS array_length_1
FROM product_tags
WHERE product_id IN (1, 4, 7)
ORDER BY product_id;

-- 2. = ANY(array) is "the value is one of the elements". It replaces IN (...) when the list
--    arrives as one parameter, e.g. WHERE id = ANY($1) from application code.
-- check: any_element
SELECT product_id
FROM product_tags
WHERE 'ergonomic' = ANY (tags)
ORDER BY product_id;

-- 3. ALL compares with every element. Careful: on an EMPTY array, ALL is true
--    (nothing contradicts it), so product 7 with no ratings "has all ratings >= 4".
-- check: all_elements
SELECT product_id, ratings
FROM product_tags
WHERE 4 <= ALL (ratings)
ORDER BY product_id;

-- 4. NULL inside the array makes <> ALL return NULL instead of true, which WHERE treats
--    as false: the same trap as NOT IN with a NULL in the list.
-- check: all_with_null
SELECT 3 <> ALL (ARRAY[1, 2])       AS no_null,
       3 <> ALL (ARRAY[1, 2, NULL]) AS with_null,
       3 =  ANY (ARRAY[1, 3, NULL]) AS any_still_true;

-- 5. unnest turns an array into rows. WITH ORDINALITY adds the 1-based position, which is
--    the only reliable way to keep the original order once the elements are rows.
-- check: unnest_with_ordinality
SELECT t.product_id, u.tag, u.pos
FROM product_tags t
CROSS JOIN LATERAL unnest(t.tags) WITH ORDINALITY AS u(tag, pos)
WHERE t.product_id IN (3, 6)
ORDER BY t.product_id, u.pos;

-- 6. unnest with several arrays zips them element by element (shorter ones are padded
--    with NULL). The second query unnests the ratings with LEFT JOIN LATERAL ... ON true so
--    product 7, whose array is empty, keeps a row (with a NULL average).
-- check: zip_arrays
SELECT *
FROM unnest(ARRAY['a', 'b', 'c'], ARRAY[10, 20]) AS z(letter, num);

-- check: average_rating
SELECT t.product_id, ROUND(AVG(r), 2) AS avg_rating, COUNT(r) AS n
FROM product_tags t
LEFT JOIN LATERAL unnest(t.ratings) AS r ON true
GROUP BY t.product_id
ORDER BY avg_rating DESC NULLS LAST, t.product_id;

-- 7. array_agg is the reverse of unnest. Give it its own ORDER BY: without one the element
--    order is whatever order the rows happened to arrive in.
-- check: array_agg_ordered
SELECT c.customer_name,
       array_agg(o.order_id ORDER BY o.order_date DESC)                        AS orders_newest_first,
       array_agg(DISTINCT o.status ORDER BY o.status)                          AS statuses
FROM customers c
JOIN orders o ON o.customer_id = c.customer_id
WHERE c.customer_id IN (1, 2, 3)
GROUP BY c.customer_name
ORDER BY c.customer_name;

-- 8. Containment and overlap: @> (contains all of), <@ (is contained by), && (shares at
--    least one element). Order and duplicates do not matter to these operators.
-- check: containment_overlap
SELECT product_id,
       tags @> ARRAY['office', 'ergonomic']      AS office_and_ergonomic,
       tags <@ ARRAY['furniture', 'office', 'ergonomic', 'lighting'] AS only_furniture_words,
       tags && ARRAY['audio', 'video']           AS audio_or_video
FROM product_tags
WHERE product_id BETWEEN 3 AND 10
ORDER BY product_id;

-- 9. Changing arrays: array_append, array_prepend, array_remove (all occurrences),
--    array_replace, || to concatenate, array_position to find the first match.
UPDATE product_tags SET tags = array_append(tags, 'bestseller') WHERE product_id IN (2, 4);
UPDATE product_tags SET tags = array_remove(tags, 'office') WHERE product_id = 5;
UPDATE product_tags SET ratings = ratings || ARRAY[5, 5] WHERE product_id = 7;

-- check: after_updates
SELECT product_id, tags, ratings, array_position(tags, 'bestseller') AS bestseller_at
FROM product_tags
WHERE product_id IN (2, 4, 5, 7)
ORDER BY product_id;

-- 10. A GIN index on an array column stores one entry per element, so it serves @>, <@,
--     && and = (whole array). It does NOT serve 'x' = ANY(tags); write tags @> '{x}' instead.
--     The table is tiny, so the plans turn seq scans off to show what the index can do.
CREATE INDEX product_tags_gin ON product_tags USING gin (tags);

SET enable_seqscan = off;

-- show: plan_containment_uses_gin
EXPLAIN (COSTS OFF) SELECT product_id FROM product_tags WHERE tags @> ARRAY['ergonomic'];

-- show: plan_any_cannot_use_gin
EXPLAIN (COSTS OFF) SELECT product_id FROM product_tags WHERE 'ergonomic' = ANY (tags);

RESET enable_seqscan;

-- Same answer both ways; only the plan differs.
-- check: rewrite_any_as_containment
SELECT product_id FROM product_tags WHERE tags @> ARRAY['ergonomic'] ORDER BY product_id;

-- 11. Tags shared by products: unnest, then aggregate back per tag. This is the kind of
--     query that shows when a child table (product_id, tag) would have been simpler.
-- check: products_per_tag
SELECT tag, COUNT(*) AS products, array_agg(product_id ORDER BY product_id) AS product_ids
FROM product_tags, unnest(tags) AS tag
GROUP BY tag
HAVING COUNT(*) >= 3
ORDER BY products DESC, tag;

-- 12. Multidimensional arrays must be rectangular; a ragged literal is an error.
-- check: two_dimensional
SELECT m[2][1] AS row2_col1, array_dims(m) AS dims
FROM (SELECT ARRAY[[1, 2], [3, 4], [5, 6]] AS m) s;

-- expect-error
SELECT ARRAY[[1, 2], [3]];
