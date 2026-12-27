-- Indexes: heaps, clustered, nonclustered, INCLUDE, filtered, columnstore (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sqlserver/indexes DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../../sql/seed/sqlserver.sql,sqlserver.sql
--
-- In SQL Server a table is either a HEAP (rows in no particular order, found by a
-- physical row id) or a CLUSTERED index (the rows themselves stored in a B-tree in key
-- order; there can be only one). Every NONCLUSTERED index is a separate B-tree whose
-- leaf rows point back to the row: by row id on a heap, by the clustered key on a
-- clustered table. COLUMNSTORE indexes store each column separately and compressed,
-- for scans and aggregations over millions of rows. Index usage and fragmentation
-- depend on the run, so they are printed only; the checks look at the catalog and at
-- query results.
-- GENERATE_SERIES needs SQL Server 2022 (compatibility level 160).

-- 1. Heap versus clustered table. SELECT ... INTO creates a heap (index_id 0). Adding a
--    clustered index rewrites the table in key order (index_id 1). A PRIMARY KEY creates
--    a clustered index by default unless one exists already.
SELECT value AS sale_id,
       (value % 500) + 1                                AS customer_id,
       (value % 10) + 1                                 AS product_id,
       DATEADD(DAY, value % 366, CAST('2024-01-01' AS DATE)) AS sale_date,
       CAST((value * 37) % 1000 + 0.5 AS DECIMAL(10,2)) AS amount,
       CASE WHEN value % 100 = 0 THEN 'returned' ELSE 'kept' END AS state
INTO sales_heap
FROM GENERATE_SERIES(1, 50000);

-- check: heap
SELECT index_id, type_desc FROM sys.indexes WHERE object_id = OBJECT_ID('sales_heap');

SELECT * INTO sales_rowstore FROM sales_heap;
ALTER TABLE sales_rowstore ADD CONSTRAINT pk_sales_rowstore PRIMARY KEY CLUSTERED (sale_id);

-- check: clustered
SELECT index_id, name, type_desc, is_primary_key FROM sys.indexes WHERE object_id = OBJECT_ID('sales_rowstore');

-- 2. Nonclustered index and key lookups. An index on customer_id finds the 100 sales of
--    one customer, but the query also wants amount, which is not in the index, so every
--    match needs a KEY LOOKUP into the clustered index (a RID LOOKUP on a heap). With
--    many matches the lookups cost more than a scan and the optimizer ignores the index:
--    for these 100 rows scattered over the whole table it prefers a clustered index scan.
--    The INDEX hint forces the seek + lookups so that section 5 can show them.
CREATE NONCLUSTERED INDEX ix_sales_customer ON sales_rowstore (customer_id);

-- check: lookup_query
SELECT COUNT(*) AS sales, SUM(amount) AS total
FROM sales_rowstore WITH (INDEX (ix_sales_customer))
WHERE customer_id = 42;

-- 3. INCLUDE columns make the index COVERING: amount and sale_date are stored in the
--    index leaf (not in the key, so they do not affect the order or the key size limit),
--    and the query is answered from the index alone, with no lookups.
CREATE NONCLUSTERED INDEX ix_sales_customer_covering
    ON sales_rowstore (customer_id) INCLUDE (amount, sale_date);

-- check: covered_query
SELECT COUNT(*) AS sales, SUM(amount) AS total, MAX(sale_date) AS last_sale
FROM sales_rowstore WITH (INDEX (ix_sales_customer_covering))
WHERE customer_id = 42;

-- Key columns versus included columns, from the catalog.
-- check: index_columns
SELECT i.name AS index_name, c.name AS column_name, ic.key_ordinal, ic.is_included_column
FROM sys.indexes i
JOIN sys.index_columns ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id
JOIN sys.columns c        ON c.object_id = ic.object_id AND c.column_id = ic.column_id
WHERE i.object_id = OBJECT_ID('sales_rowstore') AND i.name LIKE 'ix_%'
ORDER BY i.name, ic.is_included_column, ic.key_ordinal, c.name;

-- 4. Filtered indexes index only the rows matching a WHERE. Returned sales are 1% of
--    the table, so the index is 1% of the size and is maintained only for those rows.
--    Gotcha: a query with a parameter (state = @s) cannot use it, because the plan must
--    work for every value; use a literal or OPTION (RECOMPILE).
CREATE NONCLUSTERED INDEX ix_sales_returned
    ON sales_rowstore (sale_date) INCLUDE (amount)
    WHERE state = 'returned';

-- check: filtered_index_catalog
SELECT name, has_filter, filter_definition FROM sys.indexes WHERE name = 'ix_sales_returned';

-- check: filtered_index_query
SELECT COUNT(*) AS returned_sales, SUM(amount) AS returned_amount
FROM sales_rowstore
WHERE state = 'returned' AND sale_date >= '2024-07-01';

-- A filtered UNIQUE index solves a classic SQL Server surprise: a UNIQUE constraint
-- allows only ONE NULL (NULLs count as equal there, unlike the SQL standard and the
-- other three databases). "Unique when present" needs a filtered unique index.
CREATE TABLE contacts (contact_id INT PRIMARY KEY, email VARCHAR(100) NULL CONSTRAINT uq_contacts_email UNIQUE);
INSERT INTO contacts VALUES (1, 'a@example.com'), (2, NULL);
-- expect-error
INSERT INTO contacts VALUES (3, NULL);

ALTER TABLE contacts DROP CONSTRAINT uq_contacts_email;
CREATE UNIQUE INDEX ux_contacts_email ON contacts (email) WHERE email IS NOT NULL;
INSERT INTO contacts VALUES (3, NULL), (4, 'b@example.com');
-- expect-error
INSERT INTO contacts VALUES (5, 'a@example.com');

-- check: unique_when_present
SELECT contact_id, email FROM contacts ORDER BY contact_id;

-- 5. Index usage. sys.dm_db_index_usage_stats counts seeks, scans, lookups and updates
--    per index since the last restart (it is reset then, so judge "unused" only after a
--    full business cycle). Each counter goes up once per execution, not per row: the 100
--    key lookups of section 2 show as one user_lookup on the clustered index.
-- show: index_usage
SELECT i.name, s.user_seeks, s.user_scans, s.user_lookups, s.user_updates
FROM sys.dm_db_index_usage_stats s
JOIN sys.indexes i ON i.object_id = s.object_id AND i.index_id = s.index_id
WHERE s.database_id = DB_ID() AND s.object_id = OBJECT_ID('sales_rowstore')
ORDER BY i.name;

-- 6. Fragmentation. A clustered key that arrives in random order (NEWID()) splits pages
--    all over the index: the logical order of pages no longer matches their physical
--    order and pages are about a third empty. An ever-increasing key (IDENTITY, a sequence, a
--    date) only appends at the end.
CREATE TABLE guid_keys (id UNIQUEIDENTIFIER NOT NULL DEFAULT NEWID() PRIMARY KEY CLUSTERED, filler CHAR(200) NOT NULL);
CREATE TABLE identity_keys (id INT IDENTITY PRIMARY KEY CLUSTERED, filler CHAR(200) NOT NULL);
GO

DECLARE @i INT = 0;
WHILE @i < 20
BEGIN
    INSERT INTO guid_keys (filler)     SELECT 'x' FROM GENERATE_SERIES(1, 500);
    INSERT INTO identity_keys (filler) SELECT 'x' FROM GENERATE_SERIES(1, 500);
    SET @i += 1;
END;
GO

-- show: fragmentation_before
SELECT OBJECT_NAME(object_id) AS table_name, index_type_desc,
       CAST(avg_fragmentation_in_percent AS DECIMAL(5,1)) AS frag_pct,
       page_count, CAST(avg_page_space_used_in_percent AS DECIMAL(5,1)) AS page_full_pct
FROM sys.dm_db_index_physical_stats(DB_ID(), NULL, NULL, NULL, 'SAMPLED')
WHERE object_id IN (OBJECT_ID('guid_keys'), OBJECT_ID('identity_keys')) AND index_level = 0
ORDER BY table_name;

-- The random key fragments the index heavily, the increasing key hardly at all.
-- check: fragmentation_compared
SELECT OBJECT_NAME(object_id) AS table_name,
       CASE WHEN avg_fragmentation_in_percent > 30 THEN 'heavily fragmented' ELSE 'in order' END AS state
FROM sys.dm_db_index_physical_stats(DB_ID(), NULL, NULL, NULL, 'LIMITED')
WHERE object_id IN (OBJECT_ID('guid_keys'), OBJECT_ID('identity_keys')) AND index_level = 0
ORDER BY table_name;

-- REORGANIZE defragments the leaf level in place, online, in small transactions;
-- REBUILD writes a new copy (ONLINE = ON on Enterprise/Developer). On SSDs with a
-- buffer pool that holds the hot data, fragmentation matters much less than it used to:
-- update statistics first, rebuild only when page density (space used) is the problem.
ALTER INDEX ALL ON guid_keys REBUILD WITH (FILLFACTOR = 90);

-- check: after_rebuild
SELECT OBJECT_NAME(object_id) AS table_name,
       CASE WHEN avg_fragmentation_in_percent > 30 THEN 'heavily fragmented' ELSE 'in order' END AS state
FROM sys.dm_db_index_physical_stats(DB_ID(), OBJECT_ID('guid_keys'), NULL, NULL, 'LIMITED')
WHERE index_level = 0;

-- 7. Columnstore. A CLUSTERED columnstore index makes the whole table column-oriented:
--    each column of up to ~1 million rows (a rowgroup) is compressed separately, a query
--    reads only the columns it uses, and aggregations run in batch mode over ~900 rows at
--    a time. Made for fact tables. Small inserts first land in a row-oriented delta store
--    and are compressed later by the tuple mover (or REORGANIZE).
CREATE TABLE sales_columnstore (
    sale_id     INT           NOT NULL,
    customer_id INT           NOT NULL,
    product_id  INT           NOT NULL,
    sale_date   DATE          NOT NULL,
    amount      DECIMAL(10,2) NOT NULL,
    state       VARCHAR(10)   NOT NULL,
    INDEX cci_sales CLUSTERED COLUMNSTORE
);
INSERT INTO sales_columnstore WITH (TABLOCK) SELECT * FROM sales_heap;
ALTER INDEX cci_sales ON sales_columnstore REORGANIZE WITH (COMPRESS_ALL_ROW_GROUPS = ON);

-- Every row ends up in a compressed rowgroup.
-- check: columnstore_rowgroups
SELECT state_description, SUM(total_rows) AS rows_in_state
FROM sys.column_store_row_groups
WHERE object_id = OBJECT_ID('sales_columnstore') AND state_description = 'COMPRESSED'
GROUP BY state_description;

-- show: columnstore_size_vs_rowstore
SELECT t.name, SUM(a.total_pages) * 8 AS kb
FROM sys.tables t
JOIN sys.partitions p       ON p.object_id = t.object_id
JOIN sys.allocation_units a ON a.container_id = p.partition_id
WHERE t.name IN ('sales_heap', 'sales_columnstore')
GROUP BY t.name
ORDER BY t.name;

-- Same answer from both storage formats.
-- check: columnstore_aggregate
SELECT product_id, COUNT(*) AS sales, SUM(amount) AS total
FROM sales_columnstore
GROUP BY product_id
ORDER BY product_id;

-- A NONCLUSTERED columnstore index adds a column-oriented copy of chosen columns to a
-- normal rowstore table: OLTP keeps its B-tree indexes, reports get columnstore scans
-- ("real-time operational analytics").
CREATE NONCLUSTERED COLUMNSTORE INDEX ncci_sales_rowstore
    ON sales_rowstore (product_id, sale_date, amount);

-- check: index_types
SELECT OBJECT_NAME(object_id) AS table_name, name, type_desc
FROM sys.indexes
WHERE object_id IN (OBJECT_ID('sales_rowstore'), OBJECT_ID('sales_columnstore'))
ORDER BY table_name, index_id;

-- check: ncci_aggregate
SELECT DATEPART(QUARTER, sale_date) AS qtr, COUNT(*) AS sales, SUM(amount) AS total
FROM sales_rowstore
GROUP BY DATEPART(QUARTER, sale_date)
ORDER BY qtr;
