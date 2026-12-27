-- Indexes: B-tree basics, composite and covering indexes, filtered and expression
-- indexes, unique indexes, reading plans and sargability (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/indexes DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--
-- An index is a second, sorted copy of some columns with a pointer back to each row,
-- kept as a B-tree so the database can jump to a value in a few page reads instead of
-- scanning the whole table. A PRIMARY KEY is CLUSTERED by default: the table itself is
-- that B-tree, and every nonclustered index stores the clustering key as its pointer.
-- Plans depend on table size, statistics and version, so this script only prints them
-- (make run); what it compares with expected.json is that the queries return the right
-- rows and that the catalog holds exactly the indexes we built.

-- Setup: 10 000 events. A cross join of a ten-row digits table makes the rows the same
-- way in every database. user_id has 500 values (20 rows each), 1 in 50 rows is 'open',
-- created_at spans 2024-01-01 to 2025-12-30, emails are in mixed case on purpose.
CREATE TABLE digits (d INTEGER PRIMARY KEY);
INSERT INTO digits VALUES (0), (1), (2), (3), (4), (5), (6), (7), (8), (9);

CREATE TABLE events (
    event_id     INTEGER PRIMARY KEY,
    user_id      INTEGER NOT NULL,
    status       VARCHAR(10) NOT NULL,
    email        VARCHAR(100) NOT NULL,
    amount       NUMERIC(10,2) NOT NULL,
    created_at   DATE NOT NULL,
    external_ref VARCHAR(20) NOT NULL
);

INSERT INTO events (event_id, user_id, status, email, amount, created_at, external_ref)
SELECT n,
       n % 500 + 1,
       CASE WHEN n % 50 = 0 THEN 'open' ELSE 'closed' END,
       CONCAT(CONCAT('User', n % 500 + 1), '@Example.com'),
       n % 100,
       DATEADD(day, n % 730, CAST('2024-01-01' AS DATE)),
       CONCAT('EXT', n)
FROM (SELECT a.d * 1000 + b.d * 100 + c.d * 10 + e.d AS n
      FROM digits a CROSS JOIN digits b CROSS JOIN digits c CROSS JOIN digits e) numbers;

-- Fresh statistics, so the optimizer knows the table's size and value distribution.
UPDATE STATISTICS events;
GO

-- 1. B-tree basics. Without an index on user_id, finding one user's 20 rows means a
--    Clustered Index Scan (the whole table). With it: Index Seek, plus a Key Lookup per
--    row into the clustered index for the other columns.
--    SET SHOWPLAN_TEXT ON makes the server return the estimated plan INSTEAD of running
--    the query. It must be the only statement in its batch, hence the GO lines.
SET SHOWPLAN_TEXT ON;
GO
-- show: plan_no_index
SELECT event_id, amount FROM events WHERE user_id = 42;
GO
SET SHOWPLAN_TEXT OFF;
GO

CREATE INDEX ix_events_user ON events (user_id);
GO
SET SHOWPLAN_TEXT ON;
GO
-- show: plan_with_index
SELECT event_id, amount FROM events WHERE user_id = 42;
GO
SET SHOWPLAN_TEXT OFF;
GO

-- check: lookup_by_user
SELECT COUNT(*) AS events, SUM(amount) AS total FROM events WHERE user_id = 42;

-- 2. Composite index: (user_id, created_at) is sorted by user_id, then by created_at
--    inside each user, like a phone book sorted by surname then first name. It serves
--    "user_id = ?", "user_id = ? AND created_at range" and "user_id = ? ORDER BY
--    created_at" (the left prefix). It does NOT help "created_at = ?" alone, just as a
--    phone book does not help find everyone called Priya: at best the whole index is
--    scanned. Put equality columns first and the range column last.
CREATE INDEX ix_events_user_time ON events (user_id, created_at);
GO
SET SHOWPLAN_TEXT ON;
GO
-- show: plan_left_prefix_used
SELECT event_id FROM events
WHERE user_id = 42 AND created_at >= '2025-01-01';
GO
-- show: plan_left_prefix_missing
SELECT event_id FROM events WHERE created_at = '2025-01-01';
GO
SET SHOWPLAN_TEXT OFF;
GO

-- check: user_in_2025
SELECT COUNT(*) AS events FROM events WHERE user_id = 42 AND created_at >= '2025-01-01';

--    The composite index makes the single-column index on user_id redundant: anything
--    ix_events_user can do, the left prefix of ix_events_user_time does too. Redundant
--    indexes cost disk, memory and time on every INSERT/UPDATE/DELETE.
--    SQL Server's DROP INDEX names the table.
DROP INDEX ix_events_user ON events;

-- 3. Covering index: if the index holds every column the query needs, there is no Key
--    Lookup. INCLUDE (amount) stores the column in the leaf level only, not in the sort
--    key, so it is cheaper than a key column and does not count toward the key limits.
CREATE INDEX ix_events_user_cover ON events (user_id) INCLUDE (amount);
GO
SET SHOWPLAN_TEXT ON;
GO
-- show: plan_covering
SELECT user_id, SUM(amount) FROM events WHERE user_id = 42 GROUP BY user_id;
GO
SET SHOWPLAN_TEXT OFF;
GO

-- 4. Filtered index: index only the rows a query cares about. 'open' events are 2% of
--    the table, so the index has 200 entries instead of 10,000 and is cheaper to maintain. The
--    query's WHERE must match the filter, and with a parameter (WHERE status = @s) instead of
--    the literal the optimizer cannot prove the match and will not use it.
--    (Filtered indexes and indexes on computed columns need QUOTED_IDENTIFIER and
--    ANSI_NULLS ON. The drivers and SSMS set both; sqlcmd starts with QUOTED_IDENTIFIER
--    OFF, so start it with -I, or this CREATE INDEX fails with Msg 1934.)
CREATE INDEX ix_events_open ON events (user_id) WHERE status = 'open';
GO
SET SHOWPLAN_TEXT ON;
GO
-- show: plan_partial
SELECT event_id FROM events WHERE status = 'open' AND user_id = 51;
GO
SET SHOWPLAN_TEXT OFF;
GO

-- check: open_events_for_user
SELECT COUNT(*) AS open_events FROM events WHERE status = 'open' AND user_id = 51;

-- 5. Expression index and sargability. "Sargable" (Search ARGument ABLE) means the
--    predicate can use an index: column OP value. Wrapping the column in a function
--    hides it: an index on email cannot seek LOWER(email) = '...', because the index
--    is sorted by email, not by LOWER(email). SQL Server has no index on an expression;
--    you add a computed column and index that. The optimizer then matches LOWER(email)
--    in a query to the computed column by itself.
--    Note: the default collation (SQL_Latin1_General_CP1_CI_AS) is case-insensitive, so
--    email = 'user42@example.com' would match without LOWER at all, on a plain index.
ALTER TABLE events ADD email_lower AS LOWER(email);
CREATE INDEX ix_events_email_lower ON events (email_lower);
GO
SET SHOWPLAN_TEXT ON;
GO
-- show: plan_expression_index
SELECT event_id FROM events WHERE LOWER(email) = 'user42@example.com';
GO
SET SHOWPLAN_TEXT OFF;
GO

-- check: case_insensitive_lookup
SELECT COUNT(*) AS events FROM events WHERE LOWER(email) = 'user42@example.com';

--    ...or rewrite the predicate so the bare column is compared with a range. A month
--    filter written with YEAR() and MONTH() cannot seek into the index on created_at (at
--    best it scans the whole index); the equivalent half-open range seeks straight to
--    March and returns exactly the same rows.
CREATE INDEX ix_events_created ON events (created_at);
GO
SET SHOWPLAN_TEXT ON;
GO
-- show: plan_not_sargable
SELECT COUNT(*) FROM events WHERE YEAR(created_at) = 2025 AND MONTH(created_at) = 3;
GO
-- show: plan_sargable
SELECT COUNT(*) FROM events WHERE created_at >= '2025-03-01' AND created_at < '2025-04-01';
GO
SET SHOWPLAN_TEXT OFF;
GO

-- check: sargable_rewrite_same_rows
SELECT (SELECT COUNT(*) FROM events
        WHERE YEAR(created_at) = 2025 AND MONTH(created_at) = 3) AS with_function,
       (SELECT COUNT(*) FROM events
        WHERE created_at >= '2025-03-01' AND created_at < '2025-04-01') AS with_range;

-- 6. Unique index: the index refuses a second row with the same key. A PRIMARY KEY or
--    UNIQUE constraint creates one behind the scenes.
CREATE UNIQUE INDEX ux_events_external_ref ON events (external_ref);

-- expect-error
INSERT INTO events (event_id, user_id, status, email, amount, created_at, external_ref)
VALUES (10001, 1, 'open', 'x@example.com', 1, '2025-01-01', 'EXT7');

--    NULLs: unlike PostgreSQL, MySQL and Oracle, SQL Server treats NULLs in a unique
--    index as equal values, so only ONE row may have NULL. The second NULL fails.
CREATE TABLE accounts (account_id INTEGER PRIMARY KEY, tax_code VARCHAR(20));
CREATE UNIQUE INDEX ux_accounts_tax_code ON accounts (tax_code);
INSERT INTO accounts VALUES (1, NULL);

-- expect-error
INSERT INTO accounts VALUES (2, NULL);

--    The standard fix: a FILTERED unique index that leaves the NULLs out. Uniqueness is
--    then enforced for real values only, like in the other three databases.
DROP INDEX ux_accounts_tax_code ON accounts;
CREATE UNIQUE INDEX ux_accounts_tax_code ON accounts (tax_code) WHERE tax_code IS NOT NULL;
INSERT INTO accounts VALUES (2, NULL);
INSERT INTO accounts VALUES (3, 'GB123');

-- expect-error
INSERT INTO accounts VALUES (4, 'GB123');

-- check: nulls_in_unique_index
SELECT COUNT(*) AS accounts, COUNT(tax_code) AS with_tax_code FROM accounts;

-- 7. The catalog: sys.indexes (one row per index, plus the heap or clustered index) and
--    sys.index_columns (one row per column; is_included_column marks INCLUDE columns,
--    key_ordinal is 0 for them). The primary key index (PK__events__...) is left out.
-- check: index_list unordered
SELECT i.name AS index_name, CAST(i.is_unique AS INTEGER) AS is_unique
FROM sys.indexes i
WHERE i.object_id = OBJECT_ID('events')
  AND (i.name LIKE 'ix%' OR i.name LIKE 'ux%');

-- check: index_columns
SELECT i.name AS index_name, ic.index_column_id AS position, c.name AS column_name
FROM sys.indexes i
JOIN sys.index_columns ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id
JOIN sys.columns c        ON c.object_id = ic.object_id AND c.column_id = ic.column_id
WHERE i.object_id = OBJECT_ID('events')
  AND i.name IN ('ix_events_user_time', 'ix_events_user_cover', 'ux_events_external_ref')
ORDER BY i.name, ic.index_column_id;

-- 8. Reading plans. SHOWPLAN_TEXT (above) is the ESTIMATED plan. SET STATISTICS
--    PROFILE ON runs the query and then returns the ACTUAL plan as an extra result set,
--    with Rows (actual) next to EstimateRows: a big gap means stale statistics.
--    SET STATISTICS IO, TIME ON prints logical reads and CPU time as messages (shown by
--    sqlcmd and SSMS, not as rows). The graphical plan in SSMS / Azure Data Studio is
--    the same information as XML (SET SHOWPLAN_XML / STATISTICS XML).
SET STATISTICS PROFILE ON;
GO
-- show: plan_analyze
SELECT e.user_id, COUNT(*) AS events
FROM events e
WHERE e.user_id BETWEEN 40 AND 45 AND e.created_at >= '2025-01-01'
GROUP BY e.user_id;
GO
SET STATISTICS PROFILE OFF;
GO
