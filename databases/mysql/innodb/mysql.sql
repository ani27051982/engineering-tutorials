-- InnoDB storage in MySQL: the clustered primary key, secondary indexes, UUID keys,
-- row formats and AUTO_INCREMENT behaviour
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=mysql/innodb DB=mysql   (from databases/)
-- By hand: mysql -u root -p lesson_db < ../../sql/seed/mysql.sql, then the same with mysql.sql.
--
-- InnoDB stores every table AS a B-tree ordered by the primary key (the "clustered index"):
-- the leaf pages of the primary key hold the whole rows. A secondary index holds the indexed
-- columns plus the primary key value, and a lookup through it is a second B-tree search in
-- the clustered index. Almost every InnoDB design rule follows from that: keep primary keys
-- short and ever-increasing, and know that every secondary index carries a copy of the PK.
-- Sizes, page counts and plans vary between runs, so they are printed (-- show:), not checked.

-- 1. A table with an INT primary key and two secondary indexes.
CREATE TABLE members (
    id         INT AUTO_INCREMENT PRIMARY KEY,
    email      VARCHAR(100) NOT NULL,
    full_name  VARCHAR(100) NOT NULL,
    city       VARCHAR(50)  NOT NULL,
    KEY idx_email (email),
    KEY idx_city_name (city, full_name)
) ENGINE = InnoDB;

INSERT INTO members (email, full_name, city)
SELECT LOWER(CONCAT(REPLACE(customer_name, ' ', '.'), '@example.com')), customer_name, city
FROM customers
ORDER BY customer_id;

-- 2. information_schema.INNODB_INDEXES shows how many fields each index REALLY stores.
--    PRIMARY: id + the two hidden system columns DB_TRX_ID (last writer) and DB_ROLL_PTR
--    (pointer to the undo record) + every other column = 6. idx_email: email + id = 2:
--    the primary key is appended to every secondary index. TYPE 3 = clustered and unique,
--    0 = secondary.
-- check: index_fields
SELECT i.name AS index_name, i.type, i.n_fields
FROM information_schema.INNODB_INDEXES i
JOIN information_schema.INNODB_TABLES t ON t.table_id = i.table_id
WHERE t.name = CONCAT(DATABASE(), '/members')
ORDER BY i.index_id;

-- The fields InnoDB lists as the key of each index (the appended PK is implicit here).
-- check: index_key_fields
SELECT i.name AS index_name, f.pos, f.name AS field
FROM information_schema.INNODB_FIELDS f
JOIN information_schema.INNODB_INDEXES i ON i.index_id = f.index_id
JOIN information_schema.INNODB_TABLES t  ON t.table_id = i.table_id
WHERE t.name = CONCAT(DATABASE(), '/members')
ORDER BY i.index_id, f.pos;

-- show: innodb_tables_row
SELECT t.table_id, t.name, t.row_format, t.space, t.zip_page_size
FROM information_schema.INNODB_TABLES t
WHERE t.name LIKE CONCAT(DATABASE(), '/%');

-- 3. Because idx_email already contains id, this query never touches the table rows:
--    EXPLAIN says "Using index" (a covering index), even though id is not in the index
--    definition. Asking for full_name too needs the extra lookup in the clustered index.
-- show: plan_covering_through_pk
EXPLAIN SELECT id FROM members WHERE email = 'cedar.books@example.com';

-- show: plan_needs_clustered_lookup
EXPLAIN SELECT id, full_name FROM members WHERE email = 'cedar.books@example.com';

-- check: lookup_by_email
SELECT id, full_name FROM members WHERE email = 'cedar.books@example.com';

-- 4. No primary key? InnoDB uses the first UNIQUE NOT NULL index as the clustered index,
--    and if there is none it adds a hidden 6-byte row id and a GEN_CLUST_INDEX on it.
--    That hidden id is global to the server and cannot be used by your queries: always
--    declare a primary key.
CREATE TABLE audit_log (event_time DATETIME NOT NULL, message VARCHAR(200) NOT NULL);
CREATE TABLE tags (tag VARCHAR(30) NOT NULL, UNIQUE KEY uq_tag (tag));

-- check: implicit_clustered_index
SELECT SUBSTRING_INDEX(t.name, '/', -1) AS table_name, i.name AS index_name, i.type, i.n_fields
FROM information_schema.INNODB_INDEXES i
JOIN information_schema.INNODB_TABLES t ON t.table_id = i.table_id
WHERE t.name IN (CONCAT(DATABASE(), '/audit_log'), CONCAT(DATABASE(), '/tags'))
ORDER BY table_name, i.index_id;

-- 5. Random UUID keys. Rows are stored in key order, so an ever-increasing key appends to
--    the last page, while random keys insert all over the tree: pages split half-empty,
--    the working set no longer fits in the buffer pool, and every secondary index carries
--    a 16-byte (or, as CHAR(36), a 36+ byte) copy of the key. MD5 of a counter stands in for
--    random version 4 UUIDs here, so the data is the same on every run.
SET SESSION cte_max_recursion_depth = 20000;

CREATE TABLE keys_sequential (id BINARY(16) PRIMARY KEY, payload CHAR(100) NOT NULL, KEY idx_payload (payload(20)));
CREATE TABLE keys_random     (id BINARY(16) PRIMARY KEY, payload CHAR(100) NOT NULL, KEY idx_payload (payload(20)));

INSERT INTO keys_sequential (id, payload)
WITH RECURSIVE seq (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 20000)
SELECT UNHEX(LPAD(HEX(n), 32, '0')), REPEAT('x', 100) FROM seq;

INSERT INTO keys_random (id, payload)
WITH RECURSIVE seq (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 20000)
SELECT UNHEX(MD5(n)), REPEAT('x', 100) FROM seq;

-- check: same_row_counts
SELECT (SELECT COUNT(*) FROM keys_sequential) AS sequential_rows,
       (SELECT COUNT(*) FROM keys_random)     AS random_rows;

ANALYZE TABLE keys_sequential, keys_random;
SET SESSION information_schema_stats_expiry = 0;

-- Same rows, but the randomly inserted clustered index usually needs noticeably more pages.
-- show: size_sequential_vs_random
SELECT table_name, data_length, index_length, data_free
FROM information_schema.TABLES
WHERE table_schema = DATABASE() AND table_name IN ('keys_sequential', 'keys_random')
ORDER BY table_name;

-- 6. If you need UUIDs, store them as BINARY(16) with UUID_TO_BIN(u, 1). MySQL's UUID() is
--    version 1 (time-based) and puts the fast-changing time-low part first; the swap flag
--    1 moves the time-high part to the front, so values generated later sort later and
--    behave like an increasing key. BIN_TO_UUID(b, 1) reverses it. (Example from the
--    MySQL manual.)
-- check: uuid_swap
SELECT HEX(UUID_TO_BIN('6ccd780c-baba-1026-9564-5b8c656024db'))    AS no_swap,
       HEX(UUID_TO_BIN('6ccd780c-baba-1026-9564-5b8c656024db', 1)) AS swapped,
       BIN_TO_UUID(UUID_TO_BIN('6ccd780c-baba-1026-9564-5b8c656024db', 1), 1) AS round_trip,
       IS_UUID('6ccd780c-baba-1026-9564-5b8c656024db') AS is_uuid;

-- Two UUIDs from the same server, the second generated later: with the swap they sort in
-- creation order.
SET @first = UUID();
DO SLEEP(0.01);
SET @second = UUID();

-- check: swapped_uuids_increase
SELECT UUID_TO_BIN(@first, 1) < UUID_TO_BIN(@second, 1) AS later_sorts_later,
       LENGTH(UUID_TO_BIN(@first, 1)) AS bytes_binary,
       LENGTH(@first)                 AS chars_text;

-- 7. Row formats. DYNAMIC (the default) stores a long VARCHAR/BLOB/TEXT value entirely on
--    overflow pages with a 20-byte pointer in the row; COMPACT keeps a 768-byte prefix
--    in the row; REDUNDANT is the oldest format; COMPRESSED is DYNAMIC plus zlib-compressed
--    pages (KEY_BLOCK_SIZE).
CREATE TABLE fmt_compact    (id INT PRIMARY KEY, doc TEXT) ROW_FORMAT = COMPACT;
CREATE TABLE fmt_compressed (id INT PRIMARY KEY, doc TEXT) ROW_FORMAT = COMPRESSED KEY_BLOCK_SIZE = 8;

-- check: row_formats
SELECT SUBSTRING_INDEX(name, '/', -1) AS table_name, row_format, zip_page_size
FROM information_schema.INNODB_TABLES
WHERE name LIKE CONCAT(DATABASE(), '/fmt%') OR name = CONCAT(DATABASE(), '/members')
ORDER BY table_name;

-- check: default_row_format
SELECT @@innodb_default_row_format AS default_row_format, @@innodb_page_size AS page_size;

-- 8. AUTO_INCREMENT values are handed out before the row is written and never given back,
--    so gaps are normal. (innodb_autoinc_lock_mode = 2, the 8.0+ default, "interleaved".)
CREATE TABLE tickets (
    id   INT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(10) NOT NULL UNIQUE
);

INSERT INTO tickets (code) VALUES ('a'), ('b'), ('c');      -- 1, 2, 3

-- A failed insert (duplicate code) still used up value 4.
-- expect-error
INSERT INTO tickets (code) VALUES ('a');

INSERT INTO tickets (code) VALUES ('d');                     -- 5

-- A rolled-back transaction keeps its value too (6).
START TRANSACTION;
INSERT INTO tickets (code) VALUES ('e');
ROLLBACK;

INSERT INTO tickets (code) VALUES ('f');                     -- 7

-- INSERT ... SELECT does not know its row count in advance, so InnoDB reserves values in
-- growing batches (1, 2, 4, ...): 5 rows reserve 7 values and the last 2 are lost.
INSERT INTO tickets (code)
SELECT CONCAT('bulk', customer_id) FROM customers WHERE customer_id <= 5 ORDER BY customer_id;

INSERT INTO tickets (code) VALUES ('g');

-- An explicit larger id moves the counter past it.
INSERT INTO tickets (id, code) VALUES (100, 'h');
INSERT INTO tickets (code) VALUES ('i');                     -- 101

-- check: auto_increment_gaps
SELECT id, code FROM tickets ORDER BY id;

-- information_schema.TABLES is cached for 24 hours by default (information_schema_stats_expiry);
-- this session set it to 0 above, so AUTO_INCREMENT here is the live next value.
-- check: next_auto_increment
SELECT AUTO_INCREMENT FROM information_schema.TABLES
WHERE table_schema = DATABASE() AND table_name = 'tickets';

-- Since MySQL 8.0 the counter is persisted in the redo log and survives a restart; in 5.7
-- it was recomputed as MAX(id) + 1, so deleted top values were reused after a restart.
-- check: lock_mode
SELECT @@innodb_autoinc_lock_mode AS autoinc_lock_mode;
