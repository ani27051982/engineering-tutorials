-- MERGE: upserts, conditional updates, DELETE WHERE and DML error logging (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=oracle/merge DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../../sql/seed/oracle.sql, then @oracle.sql.
--
-- MERGE compares a source (table, view or query) with a target table on a join
-- condition and, in one statement, updates the rows that match and inserts the rows that
-- do not. Oracle has no INSERT ... ON CONFLICT (PostgreSQL) or ON DUPLICATE KEY UPDATE
-- (MySQL): MERGE is the upsert. Oracle's version adds two extensions to the standard:
-- a WHERE on each branch and a DELETE WHERE inside the update branch.

-- The target: a product catalog with an "active" flag and a price rule.
CREATE TABLE product_catalog (
    product_id   NUMBER PRIMARY KEY,
    product_name VARCHAR2(100) NOT NULL,
    category     VARCHAR2(50)  NOT NULL,
    unit_price   NUMBER(10,2)  NOT NULL CONSTRAINT ck_catalog_price CHECK (unit_price > 0),
    active       CHAR(1)       DEFAULT 'Y' NOT NULL
);
INSERT INTO product_catalog (product_id, product_name, category, unit_price)
SELECT product_id, product_name, category, unit_price FROM products;
-- Product 9 is already inactive.
UPDATE product_catalog SET active = 'N' WHERE product_id = 9;

-- The source: today's supplier feed.
CREATE TABLE price_feed (
    product_id   NUMBER,
    product_name VARCHAR2(100),
    category     VARCHAR2(50),
    unit_price   NUMBER(10,2),
    discontinued CHAR(1)
);
-- Products 1 (price up), 3 (unchanged), 7 (discontinued), 9 (unchanged, inactive), 10 (price
-- down), 11 (new) and 12 (new but discontinued). The remarks stand on their own lines because
-- SQL*Plus ends a statement only at a ; that closes the line.
INSERT INTO price_feed VALUES (1,  'SQL Pocket Guide',    'Books',       27,  'N');
INSERT INTO price_feed VALUES (3,  'Mechanical Keyboard', 'Electronics', 120, 'N');
INSERT INTO price_feed VALUES (7,  'Desk Lamp',           'Home',        35,  'Y');
INSERT INTO price_feed VALUES (9,  'Monitor Arm',         'Home',        80,  'N');
INSERT INTO price_feed VALUES (10, 'Webcam',              'Electronics', 65,  'N');
INSERT INTO price_feed VALUES (11, 'Laptop Stand',        'Home',        60,  'N');
INSERT INTO price_feed VALUES (12, 'Old Cable',           'Electronics', 5,   'Y');
COMMIT;

CREATE TABLE merge_stats (step VARCHAR2(30), rows_merged NUMBER);

-- 1. The full upsert.
--    * WHEN MATCHED ... UPDATE ... WHERE: only rows whose price changed or that are being
--      discontinued are updated. Skipping no-op updates saves redo, undo and trigger
--      firings, and keeps "last updated" columns honest.
--    * DELETE WHERE is checked AFTER the update, on the new values, and ONLY for rows the
--      update branch touched. Product 7 is updated to inactive and then deleted. Product 9
--      is inactive too but its update was skipped, so DELETE WHERE never sees it.
--    * WHEN NOT MATCHED ... INSERT ... WHERE: a new product that is already discontinued
--      (12) is not inserted. The insert WHERE can only see source columns.
--    SQL%ROWCOUNT counts rows updated + inserted (deleted rows are counted as updated).
DECLARE
    v_rows NUMBER;
BEGIN
    MERGE INTO product_catalog t
    USING price_feed s
    ON (t.product_id = s.product_id)
    WHEN MATCHED THEN
        UPDATE SET t.unit_price = s.unit_price,
                   t.active     = CASE s.discontinued WHEN 'Y' THEN 'N' ELSE 'Y' END
        WHERE t.unit_price <> s.unit_price OR s.discontinued = 'Y'
        DELETE WHERE t.active = 'N'
    WHEN NOT MATCHED THEN
        INSERT (product_id, product_name, category, unit_price)
        VALUES (s.product_id, s.product_name, s.category, s.unit_price)
        WHERE s.discontinued = 'N';
    v_rows := SQL%ROWCOUNT;                 -- a PL/SQL attribute: copy it before using it in SQL
    INSERT INTO merge_stats VALUES ('full upsert', v_rows);
    COMMIT;
END;
/

-- check: after_upsert
SELECT product_id, product_name, unit_price, active
FROM product_catalog
WHERE product_id IN (1, 3, 7, 9, 10, 11, 12)
ORDER BY product_id;

-- check: rows_merged
SELECT step, rows_merged FROM merge_stats ORDER BY step;

-- 2. Either branch may be left out (10g+): an update-only MERGE is a correlated update
--    that reads the source once, which is often faster than UPDATE ... SET col =
--    (SELECT ...) WHERE EXISTS (SELECT ...).
MERGE INTO product_catalog t
USING (SELECT category, 1.10 AS factor FROM (SELECT DISTINCT category FROM products) WHERE category = 'Books') s
ON (t.category = s.category)
WHEN MATCHED THEN UPDATE SET t.unit_price = ROUND(t.unit_price * s.factor, 2);
COMMIT;

-- check: update_only_merge
SELECT product_id, unit_price FROM product_catalog WHERE category = 'Books' ORDER BY product_id;

-- 3. Single-row upsert from the application: the source is a one-row query from DUAL
--    built from bind variables (literals here). Run it twice: insert, then update.
MERGE INTO product_catalog t
USING (SELECT 13 AS product_id, 'Cable Kit' AS product_name, 'Electronics' AS category, 15 AS unit_price FROM dual) s
ON (t.product_id = s.product_id)
WHEN MATCHED THEN UPDATE SET t.unit_price = s.unit_price
WHEN NOT MATCHED THEN INSERT (product_id, product_name, category, unit_price)
                      VALUES (s.product_id, s.product_name, s.category, s.unit_price);

MERGE INTO product_catalog t
USING (SELECT 13 AS product_id, 'Cable Kit' AS product_name, 'Electronics' AS category, 18 AS unit_price FROM dual) s
ON (t.product_id = s.product_id)
WHEN MATCHED THEN UPDATE SET t.unit_price = s.unit_price
WHEN NOT MATCHED THEN INSERT (product_id, product_name, category, unit_price)
                      VALUES (s.product_id, s.product_name, s.category, s.unit_price);
COMMIT;

-- check: single_row_upsert
SELECT product_id, product_name, unit_price FROM product_catalog WHERE product_id = 13;

-- Concurrency note: two sessions running this at the same moment for a NEW key can both
-- take the NOT MATCHED branch, and the second insert then fails with ORA-00001. MERGE is
-- one statement, not a lock on the missing key. Catch DUP_VAL_ON_INDEX and retry.

-- 4. Two classic errors.
--    ORA-30926: two source rows match the same target row, so the result would depend on
--    their order. Deduplicate the source (ROW_NUMBER, GROUP BY) first.
INSERT INTO price_feed VALUES (1, 'SQL Pocket Guide', 'Books', 29, 'N');
-- expect-error
MERGE INTO product_catalog t
USING price_feed s
ON (t.product_id = s.product_id)
WHEN MATCHED THEN UPDATE SET t.unit_price = s.unit_price;

--    ORA-38104: the columns in ON cannot be updated (the row would no longer match).
-- expect-error
MERGE INTO product_catalog t
USING (SELECT 1 AS product_id FROM dual) s
ON (t.product_id = s.product_id)
WHEN MATCHED THEN UPDATE SET t.product_id = 100;
ROLLBACK;

-- The fix for duplicates: keep one source row per key (the newest feed row here would
-- need a timestamp; we keep the highest price).
MERGE INTO product_catalog t
USING (SELECT product_id, unit_price
       FROM (SELECT f.*, ROW_NUMBER() OVER (PARTITION BY product_id ORDER BY unit_price DESC) AS rn
             FROM (SELECT product_id, unit_price FROM price_feed
                   UNION ALL SELECT 1, 29 FROM dual) f)
       WHERE rn = 1) s
ON (t.product_id = s.product_id)
WHEN MATCHED THEN UPDATE SET t.unit_price = s.unit_price WHERE t.unit_price <> s.unit_price;
COMMIT;

-- check: deduplicated_source
SELECT product_id, unit_price FROM product_catalog WHERE product_id IN (1, 10, 11) ORDER BY product_id;

-- 5. DML error logging. Normally one bad row (here a price of 0 that breaks the CHECK
--    constraint) makes the whole MERGE fail and roll back. LOG ERRORS INTO writes each
--    bad row to an error table and lets the good rows through. DBMS_ERRLOG creates the
--    table: ERR$_ + table name, every column as VARCHAR2, plus ORA_ERR_NUMBER$,
--    ORA_ERR_MESG$, ORA_ERR_OPTYP$ (I, U, D) and a free tag.
BEGIN
    DBMS_ERRLOG.CREATE_ERROR_LOG(dml_table_name => 'PRODUCT_CATALOG');
END;
/

CREATE TABLE price_fix (product_id NUMBER, unit_price NUMBER(10,2));
-- 0 breaks ck_catalog_price: once in an update (product 5), once in an insert (14).
INSERT INTO price_fix VALUES (3, 125);
INSERT INTO price_fix VALUES (5, 0);
INSERT INTO price_fix VALUES (14, 0);
INSERT INTO price_fix VALUES (15, 12);
COMMIT;

-- Without error logging: all or nothing.
-- expect-error
MERGE INTO product_catalog t
USING price_fix s ON (t.product_id = s.product_id)
WHEN MATCHED THEN UPDATE SET t.unit_price = s.unit_price
WHEN NOT MATCHED THEN INSERT (product_id, product_name, category, unit_price)
                      VALUES (s.product_id, 'Product ' || s.product_id, 'Misc', s.unit_price);

-- With error logging: good rows merge, bad rows are logged with a tag of our choice.
MERGE INTO product_catalog t
USING price_fix s ON (t.product_id = s.product_id)
WHEN MATCHED THEN UPDATE SET t.unit_price = s.unit_price
WHEN NOT MATCHED THEN INSERT (product_id, product_name, category, unit_price)
                      VALUES (s.product_id, 'Product ' || s.product_id, 'Misc', s.unit_price)
LOG ERRORS INTO err$_product_catalog ('price_fix run 1') REJECT LIMIT UNLIMITED;

-- check: good_rows_merged
SELECT product_id, unit_price FROM product_catalog WHERE product_id IN (3, 5, 14, 15) ORDER BY product_id;

-- check: error_rows_logged
SELECT ora_err_number$ AS err, ora_err_optyp$ AS op, ora_err_tag$ AS tag, product_id, unit_price
FROM err$_product_catalog
ORDER BY TO_NUMBER(product_id);

-- Gotcha: the error rows are written autonomously. ROLLBACK undoes the merged rows but
-- the error log keeps its rows, so a failed batch still leaves its evidence behind.
ROLLBACK;

-- check: error_log_survives_rollback
SELECT (SELECT unit_price FROM product_catalog WHERE product_id = 3) AS keyboard_price,
       (SELECT COUNT(*) FROM err$_product_catalog)                AS logged_errors
FROM dual;
