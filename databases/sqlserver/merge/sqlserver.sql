-- MERGE with OUTPUT $action, its pitfalls, and the UPDATE + INSERT alternative (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sqlserver/merge DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../../sql/seed/sqlserver.sql,sqlserver.sql
--
-- SQL Server's MERGE synchronises a target table with a source in one statement: update
-- the matches, insert what is new, and (an extension to the standard) delete target rows
-- the source no longer has, with WHEN NOT MATCHED BY SOURCE. OUTPUT tells you what
-- happened to each row. MERGE is powerful and has a long list of traps, so the second
-- half of this lesson is about using it safely, or not at all.

CREATE TABLE price_list (
    product_id INT PRIMARY KEY,
    category   VARCHAR(50)   NOT NULL,
    unit_price DECIMAL(10,2) NOT NULL,
    note       VARCHAR(50)   NULL
);
INSERT INTO price_list (product_id, category, unit_price)
SELECT product_id, category, unit_price FROM products;

CREATE TABLE supplier_feed (
    product_id INT PRIMARY KEY,
    category   VARCHAR(50)   NOT NULL,
    unit_price DECIMAL(10,2) NOT NULL,
    note       VARCHAR(50)   NULL
);
INSERT INTO supplier_feed VALUES
(1,  'Books',       27,  NULL),          -- price up
(2,  'Books',       45,  NULL),          -- unchanged
(3,  'Electronics', 120, 'new model'),   -- only the note changed (NULL -> text)
(11, 'Home',        60,  NULL),          -- new product
(12, 'Books',       15,  'ebook');       -- new product

CREATE TABLE merge_rowcounts (step VARCHAR(30) PRIMARY KEY, row_count INT NOT NULL);
GO

-- 1. A full sync with OUTPUT. $action is 'INSERT', 'UPDATE' or 'DELETE'; inserted.* holds
--    the new values (NULL for deletes), deleted.* the old ones (NULL for inserts).
--    The extra condition on WHEN MATCHED skips rows that did not change. A plain
--    t.unit_price <> s.unit_price would miss a change from or to NULL (note), so
--    compare with EXISTS (SELECT source EXCEPT SELECT target): EXCEPT treats NULLs as
--    equal. WHEN NOT MATCHED BY SOURCE removes products the supplier dropped.
--    A MERGE must end with a semicolon (error 10713 otherwise). @@ROWCOUNT after a
--    MERGE is the total of all three actions.
CREATE TABLE price_audit (
    action     NVARCHAR(10),
    product_id INT,
    old_price  DECIMAL(10,2),
    new_price  DECIMAL(10,2)
);
GO

DECLARE @rows INT;
MERGE INTO price_list AS t
USING supplier_feed AS s
   ON t.product_id = s.product_id
WHEN MATCHED AND EXISTS (SELECT s.unit_price, s.note EXCEPT SELECT t.unit_price, t.note) THEN
    UPDATE SET t.unit_price = s.unit_price, t.note = s.note
WHEN NOT MATCHED BY TARGET THEN
    INSERT (product_id, category, unit_price, note) VALUES (s.product_id, s.category, s.unit_price, s.note)
WHEN NOT MATCHED BY SOURCE AND t.category = 'Electronics' THEN
    DELETE
OUTPUT $action, COALESCE(inserted.product_id, deleted.product_id), deleted.unit_price, inserted.unit_price
INTO price_audit (action, product_id, old_price, new_price);
SET @rows = @@ROWCOUNT;
INSERT INTO merge_rowcounts VALUES ('full sync', @rows);
GO

-- Product 2 matched but did not change: no row. The Electronics products the feed no
-- longer lists (4, 5, 10) were deleted; the AND on NOT MATCHED BY SOURCE kept the other
-- categories, which this feed does not cover.
-- check: output_action
SELECT action, product_id, old_price, new_price FROM price_audit ORDER BY product_id;

-- check: after_sync
SELECT product_id, category, unit_price, note FROM price_list ORDER BY product_id;
GO

-- 2. OUTPUT without INTO returns the rows to the client, handy for a summary.
-- check: action_summary
DECLARE @changes TABLE (action NVARCHAR(10));
MERGE INTO price_list AS t
USING (VALUES (3, 'Electronics', 125.00), (13, 'Home', 99.00)) AS s (product_id, category, unit_price)
   ON t.product_id = s.product_id
WHEN MATCHED THEN UPDATE SET t.unit_price = s.unit_price
WHEN NOT MATCHED THEN INSERT (product_id, category, unit_price) VALUES (s.product_id, s.category, s.unit_price)
OUTPUT $action INTO @changes;
SELECT action, COUNT(*) AS row_count FROM @changes GROUP BY action ORDER BY action;
GO

-- 3. Pitfall: filtering the target in the ON clause. The feed below only covers Home
--    products, and the intent is "sync the Home category". Putting the category filter
--    in ON does not restrict the target: every non-Home row simply "does not match", and
--    WHEN NOT MATCHED BY SOURCE deletes all of them.
SELECT * INTO price_list_copy FROM price_list;
CREATE TABLE home_feed (product_id INT PRIMARY KEY, unit_price DECIMAL(10,2) NOT NULL);
INSERT INTO home_feed VALUES (6, 340), (7, 35), (8, 260), (9, 80);
GO

DECLARE @rows INT;
MERGE INTO price_list_copy AS t
USING home_feed AS s
   ON t.product_id = s.product_id AND t.category = 'Home'
WHEN MATCHED THEN UPDATE SET t.unit_price = s.unit_price
WHEN NOT MATCHED BY SOURCE THEN DELETE;
SET @rows = @@ROWCOUNT;
INSERT INTO merge_rowcounts VALUES ('filter in ON', @rows);
GO

-- Everything outside Home is gone. Products 11 and 13 (Home, but not in the feed) are
-- gone too, which is the part we wanted.
-- check: filter_in_on_deletes_too_much
SELECT category, COUNT(*) AS products FROM price_list_copy GROUP BY category ORDER BY category;

-- The fix: filter the target with a CTE (or a view) and MERGE into that. Now "not
-- matched by source" only means "a Home product missing from the feed".
DROP TABLE price_list_copy;
SELECT * INTO price_list_copy FROM price_list;
GO

DECLARE @rows INT;
WITH home_products AS (
    SELECT * FROM price_list_copy WHERE category = 'Home'
)
MERGE INTO home_products AS t
USING home_feed AS s
   ON t.product_id = s.product_id
WHEN MATCHED THEN UPDATE SET t.unit_price = s.unit_price
WHEN NOT MATCHED BY SOURCE THEN DELETE;
SET @rows = @@ROWCOUNT;
INSERT INTO merge_rowcounts VALUES ('filter with CTE', @rows);
GO

-- check: filter_with_cte
SELECT category, COUNT(*) AS products, SUM(unit_price) AS total_price
FROM price_list_copy GROUP BY category ORDER BY category;

-- 4. Pitfall: duplicate keys in the source. If two source rows match the same target row,
--    MERGE fails with error 8672 (it refuses to guess which update wins). Deduplicate
--    the source first.
GO
-- expect-error
DECLARE @rows INT;
MERGE INTO price_list AS t
USING (SELECT 6 AS product_id, unit_price FROM home_feed) AS s
   ON t.product_id = s.product_id
WHEN MATCHED THEN UPDATE SET t.unit_price = s.unit_price;
GO

-- 5. Pitfall: race conditions. MERGE is one statement, but under the default READ
--    COMMITTED level two sessions upserting the same NEW key can both find "not matched"
--    and both insert: one gets a primary key violation (2627). Single-row upsert MERGEs
--    need WITH (HOLDLOCK) (= SERIALIZABLE for that table), which locks the key RANGE that
--    was searched, so the second session waits instead of inserting.
--    Other known trouble: MERGE bugs over the years with filtered indexes, indexed
--    views and triggers (which fire once per action type, with @@ROWCOUNT the total).
--    Many teams therefore prefer plain UPDATE + INSERT for upserts.
DECLARE @rows INT;
MERGE INTO price_list WITH (HOLDLOCK) AS t
USING (VALUES (14, 'Books', 30.00)) AS s (product_id, category, unit_price)
   ON t.product_id = s.product_id
WHEN MATCHED THEN UPDATE SET t.unit_price = s.unit_price
WHEN NOT MATCHED THEN INSERT (product_id, category, unit_price) VALUES (s.product_id, s.category, s.unit_price);
GO

-- 6. The alternative: UPDATE, and INSERT when nothing was updated, in one transaction.
--    UPDLOCK + SERIALIZABLE on the UPDATE locks the key (or the gap where it would be),
--    so no other session can insert it between the two statements. Easy to read, easy
--    to debug, and no MERGE quirks.
CREATE OR ALTER PROCEDURE upsert_price @product_id INT, @category VARCHAR(50), @unit_price DECIMAL(10,2)
AS
BEGIN
    SET NOCOUNT ON;
    SET XACT_ABORT ON;
    BEGIN TRANSACTION;
    UPDATE price_list WITH (UPDLOCK, SERIALIZABLE)
       SET unit_price = @unit_price
     WHERE product_id = @product_id;
    IF @@ROWCOUNT = 0
        INSERT INTO price_list (product_id, category, unit_price) VALUES (@product_id, @category, @unit_price);
    COMMIT;
END;
GO

EXEC upsert_price @product_id = 15, @category = 'Home', @unit_price = 45;   -- insert
EXEC upsert_price @product_id = 15, @category = 'Home', @unit_price = 49;   -- update
EXEC upsert_price @product_id = 14, @category = 'Books', @unit_price = 32;  -- update
GO

-- check: upserts
SELECT product_id, category, unit_price FROM price_list WHERE product_id >= 13 ORDER BY product_id;

-- How many rows each MERGE touched (@@ROWCOUNT = updates + inserts + deletes): the
-- filter in ON hit far more rows than the CTE version.
-- check: merge_rowcount
SELECT step, row_count FROM merge_rowcounts ORDER BY step;
