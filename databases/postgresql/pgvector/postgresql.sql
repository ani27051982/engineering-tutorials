-- pgvector: vector similarity search inside PostgreSQL
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=postgresql/pgvector DB=postgresql   (from databases/)
-- By hand: psql -f ../../sql/seed/postgresql.sql -f postgresql.sql in an empty schema of a
-- server that has pgvector (the pgvector/pgvector:pg17 image in docker-compose.yml).
--
-- An embedding model turns text (or an image) into a vector of numbers so that similar
-- meanings land close together. pgvector adds a vector type, distance operators and two
-- approximate nearest-neighbour index types, so "find the products most like this text"
-- is an ORDER BY ... LIMIT query next to your ordinary tables. Real embeddings have
-- hundreds or thousands of dimensions and come from a model; here they are hand-made,
-- 3-dimensional and deterministic, so every result can be checked and reasoned about:
--     dimension 1 = "reading / books", 2 = "gadgets / electronics", 3 = "furniture / home".

-- The extension is created in the first schema of search_path: this lesson's own schema
-- (the runner sets search_path to "<lesson schema>, public"). It can exist only once per
-- database, so applications usually install it once, in public or an "extensions" schema.
CREATE EXTENSION vector;

-- check: extension_schema
SELECT extname, extnamespace::regnamespace::text = current_schema() AS in_lesson_schema
FROM pg_extension WHERE extname = 'vector';

-- show: extension_version
SELECT extversion FROM pg_extension WHERE extname = 'vector';

-- 1. A vector(3) column. Every element is a 4-byte float; the declared dimension is
--    enforced, so a model change that alters the dimension cannot mix vectors silently.
CREATE TABLE product_embeddings (
    product_id  INTEGER PRIMARY KEY REFERENCES products (product_id),
    description TEXT      NOT NULL,
    embedding   vector(3) NOT NULL
);

INSERT INTO product_embeddings (product_id, description, embedding) VALUES
 (1,  'Pocket reference for SQL syntax',                 '[0.9, 0.1, 0.0]'),
 (2,  'Book on designing reliable data systems',         '[0.8, 0.3, 0.0]'),
 (3,  'Mechanical keyboard for long typing sessions',    '[0.1, 0.9, 0.2]'),
 (4,  'Wireless headphones that cancel noise',           '[0.0, 1.0, 0.0]'),
 (5,  'Small hub adding ports to a laptop',              '[0.0, 0.4, 0.05]'),
 (6,  'Height adjustable standing desk',                 '[0.0, 0.2, 0.9]'),
 (7,  'Warm desk lamp for reading at night',             '[0.4, 0.2, 0.5]'),
 (8,  'Ergonomic office chair with lumbar support',      '[0.0, 0.1, 1.0]'),
 (9,  'Arm that holds a monitor above the desk',         '[0.0, 0.5, 0.6]'),
 (10, 'HD webcam for video calls',                       '[0.0, 0.7, 0.1]');

-- expect-error
INSERT INTO product_embeddings VALUES (99, 'wrong model', '[1, 2]');

-- 2. Vector helpers: dimensions, Euclidean length, element-wise arithmetic, and average
--    (the centroid of a group, e.g. "the typical Home product").
-- check: vector_basics
SELECT vector_dims(embedding)                 AS dims,
       ROUND(vector_norm(embedding)::numeric, 2) AS norm,
       (embedding + '[1, 1, 1]')::text         AS plus_one,
       l2_normalize(embedding)::text           AS unit_vector
FROM product_embeddings
WHERE product_id = 4;

-- check: category_centroids
SELECT p.category, AVG(e.embedding)::text AS centroid
FROM product_embeddings e
JOIN products p USING (product_id)
GROUP BY p.category
ORDER BY p.category;

-- 3. The distance operators (smaller = closer for all of them):
--      <->  Euclidean (L2) distance
--      <=>  cosine distance = 1 - cosine similarity (ignores length, compares direction)
--      <#>  NEGATIVE inner product (negative so that ascending order is "most similar first",
--           because index scans only support ascending order)
--      <+>  taxicab (L1) distance
-- check: distances
SELECT product_id,
       ROUND((embedding <-> '[0, 1, 0]')::numeric, 2)        AS l2,
       ROUND((embedding <=> '[0, 1, 0]')::numeric, 2)        AS cosine_distance,
       ROUND((-(embedding <#> '[0, 1, 0]'))::numeric, 2)     AS inner_product,
       ROUND((embedding <+> '[0, 1, 0]')::numeric, 2)        AS l1
FROM product_embeddings
WHERE product_id IN (3, 4, 5, 10)
ORDER BY product_id;

-- 4. Nearest neighbours: ORDER BY distance LIMIT k. Query: "something to read about data"
--    embedded (by our imaginary model) as [1, 0.2, 0].
-- check: nearest_to_reading
SELECT e.product_id, p.product_name, ROUND((e.embedding <=> '[1, 0.2, 0]')::numeric, 2) AS distance
FROM product_embeddings e
JOIN products p USING (product_id)
ORDER BY e.embedding <=> '[1, 0.2, 0]', e.product_id
LIMIT 3;

-- 5. L2 and cosine can disagree. The USB-C hub's vector is short (0.4 long) but points
--    almost exactly at "gadgets". For a short gadget query, L2 ranks the hub first because
--    it is close in absolute terms; cosine ranks the headphones first because only the
--    direction counts. Most text embedding models are trained for cosine similarity and
--    many return unit-length vectors, for which all three orderings agree.
-- check: l2_ranking
SELECT product_id, ROUND((embedding <-> '[0, 0.3, 0]')::numeric, 2) AS l2
FROM product_embeddings
ORDER BY embedding <-> '[0, 0.3, 0]', product_id
LIMIT 3;

-- check: cosine_ranking
SELECT product_id, ROUND((embedding <=> '[0, 0.3, 0]')::numeric, 2) AS cosine_distance
FROM product_embeddings
ORDER BY embedding <=> '[0, 0.3, 0]', product_id
LIMIT 3;

-- 6. "More like this": the neighbours of an existing row, excluding the row itself.
-- check: more_like_desk
SELECT e.product_id, ROUND((e.embedding <=> d.embedding)::numeric, 2) AS distance
FROM product_embeddings e,
     (SELECT embedding FROM product_embeddings WHERE product_id = 6) d
WHERE e.product_id <> 6
ORDER BY e.embedding <=> d.embedding, e.product_id
LIMIT 3;

-- 7. Filtered vector search: ordinary predicates and joins work as usual. "Gadget for my
--    desk" [0, 0.6, 0.6], only products under 150.
-- check: filtered_search
SELECT e.product_id, p.product_name, p.unit_price, ROUND((e.embedding <=> '[0, 0.6, 0.6]')::numeric, 2) AS distance
FROM product_embeddings e
JOIN products p USING (product_id)
WHERE p.unit_price < 150
ORDER BY e.embedding <=> '[0, 0.6, 0.6]', e.product_id
LIMIT 3;

-- 8. A distance threshold ("only good matches"). Put the threshold OUTSIDE a materialized
--    CTE that does ORDER BY ... LIMIT, the form pgvector recommends with HNSW indexes.
-- check: distance_threshold
WITH nearest AS MATERIALIZED (
    SELECT product_id, embedding <=> '[0, 0.1, 1]' AS distance
    FROM product_embeddings
    ORDER BY distance, product_id
    LIMIT 5
)
SELECT product_id, ROUND(distance::numeric, 2) AS distance
FROM nearest
WHERE distance < 0.1
ORDER BY distance, product_id;

-- 9. Indexes. Without one, every query compares the query vector with every row: exact,
--    and fine for thousands of rows. For millions, use an approximate index (ANN). Each
--    index is built for ONE distance operator, chosen by its operator class:
--    vector_l2_ops (<->), vector_cosine_ops (<=>), vector_ip_ops (<#>), vector_l1_ops (<+>).
--
--    HNSW: a layered graph. m = links per node per layer (default 16; more = better recall,
--    bigger index); ef_construction = candidate list size while building (default 64; more =
--    better graph, slower build). Can be built on an empty table.
CREATE INDEX product_embeddings_hnsw ON product_embeddings
    USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64);

--    IVFFlat: k-means clusters the vectors into "lists"; a query searches the closest
--    "probes" lists. Build it AFTER loading data (the clusters come from the data); start
--    with lists = rows / 1000 (sqrt(rows) above a million). Ten rows, so two lists here,
--    and PostgreSQL prints a notice that the index was created with little data.
CREATE INDEX product_embeddings_ivf ON product_embeddings
    USING ivfflat (embedding vector_l2_ops) WITH (lists = 2);

-- check: vector_indexes
SELECT c.relname AS index_name, am.amname AS method, oc.opcname AS opclass, c.reloptions::text AS options
FROM pg_index i
JOIN pg_class c    ON c.oid = i.indexrelid
JOIN pg_am am      ON am.oid = c.relam
JOIN pg_opclass oc ON oc.oid = i.indclass[0]
WHERE i.indrelid = 'product_embeddings'::regclass AND am.amname IN ('hnsw', 'ivfflat')
ORDER BY index_name;

-- Query-time knobs. hnsw.ef_search = candidate list size per query (default 40; without
-- iterative scans it also caps how many rows one scan can return). ivfflat.probes = lists
-- to search (pgvector 1.0 default -1 = sqrt(lists)); probes = lists is exact, and then the
-- planner stops using the index.
-- show: query_settings
SELECT name, setting FROM pg_settings WHERE name LIKE 'hnsw.%' OR name LIKE 'ivfflat.%' ORDER BY name;

-- The planner picks an index only when the query is ORDER BY <operator> LIMIT with the
-- index's operator, ascending. Ten rows are cheaper to scan, so seq scans are switched off
-- to show the plans a large table would get.
SET enable_seqscan = off;
SET hnsw.ef_search = 40;

-- show: plan_hnsw_cosine
EXPLAIN (COSTS OFF)
SELECT product_id FROM product_embeddings ORDER BY embedding <=> '[1, 0.2, 0]' LIMIT 3;

SET ivfflat.probes = 1;

-- show: plan_ivfflat_l2
EXPLAIN (COSTS OFF)
SELECT product_id FROM product_embeddings ORDER BY embedding <-> '[1, 0.2, 0]' LIMIT 3;

-- A distance with no matching index (inner product here) cannot use either index.
-- show: plan_no_index_for_inner_product
EXPLAIN (COSTS OFF)
SELECT product_id FROM product_embeddings ORDER BY embedding <#> '[1, 0.2, 0]' LIMIT 3;

-- Through the HNSW index the answer matches the exact one: on ten rows the graph connects
-- every node. On real data an ANN index may miss some true neighbours (recall below 100 %).
-- check: nearest_via_hnsw
SELECT product_id FROM product_embeddings ORDER BY embedding <=> '[1, 0.2, 0]' LIMIT 3;

-- 10. Filtering with an ANN index. The index returns ef_search candidates and the WHERE
--     clause then drops some, which could leave fewer than LIMIT rows. pgvector 0.8 added
--     iterative index scans to keep searching; pgvector 1.0 turns them on for HNSW by
--     default (hnsw.iterative_scan = strict_order).
-- show: iterative_scan_setting
SELECT current_setting('hnsw.iterative_scan') AS hnsw_iterative_scan,
       current_setting('ivfflat.iterative_scan') AS ivfflat_iterative_scan;

-- check: filtered_via_hnsw
SELECT e.product_id
FROM product_embeddings e
JOIN products p USING (product_id)
WHERE p.category = 'Home'
ORDER BY e.embedding <=> '[0, 0.6, 0.6]'
LIMIT 3;

RESET enable_seqscan;
RESET hnsw.ef_search;
RESET ivfflat.probes;

-- 11. Smaller vectors: halfvec (2-byte floats, half the size, up to 4000 dimensions indexed)
--     and binary quantization (1 bit per dimension: positive -> 1) for a fast first pass
--     that a full-precision re-rank then corrects. halfvec keeps about 3 significant
--     digits, so 0.1 comes back as 0.099975586; binary_quantize maps each element > 0 to 1
--     and everything else to 0.
-- check: quantization
SELECT embedding::halfvec(3)::text      AS as_halfvec,
       binary_quantize(embedding)::text AS as_bits
FROM product_embeddings
WHERE product_id IN (1, 3)
ORDER BY product_id;

-- 12. Clean up. An extension can exist only once per database, so a copy left in this
--     lesson's schema would make CREATE EXTENSION vector fail in every other schema (and
--     its type would be invisible to them). CASCADE also drops the vector column and the
--     two vector indexes, which belong to this lesson anyway.
DROP EXTENSION vector CASCADE;
