-- Indexes: B-tree basics, composite and covering indexes, partial and expression
-- indexes, unique indexes, reading plans and sargability (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/indexes DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql.
--
-- An index is a second, sorted copy of some columns with a pointer back to each row,
-- kept as a B-tree so the database can jump to a value in a few page reads instead of
-- scanning the whole table. In InnoDB the table itself is a B-tree ordered by the
-- primary key (a clustered index), and every secondary index stores the primary key as
-- its pointer. Plans depend on table size, statistics and version, so this script
-- only prints them (make run); what it compares with expected.json is that the queries
-- return the right rows and that the catalog holds exactly the indexes we built.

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
       MOD(n, 500) + 1,
       CASE WHEN MOD(n, 50) = 0 THEN 'open' ELSE 'closed' END,
       CONCAT(CONCAT('User', MOD(n, 500) + 1), '@Example.com'),
       MOD(n, 100),
       DATE_ADD(DATE '2024-01-01', INTERVAL MOD(n, 730) DAY),
       CONCAT('EXT', n)
FROM (SELECT a.d * 1000 + b.d * 100 + c.d * 10 + e.d AS n
      FROM digits a CROSS JOIN digits b CROSS JOIN digits c CROSS JOIN digits e) numbers;

-- Fresh statistics, so the optimizer knows the table's size and value distribution.
ANALYZE TABLE events;

-- 1. B-tree basics. Without an index on user_id, finding one user's 20 rows means a full
--    table scan of all 10 000 ("Table scan" in the tree format, type ALL in the classic
--    table format). With it: "Index lookup" (type ref).
--    EXPLAIN FORMAT=TREE (8.0.16+) is far easier to read than the default table.
-- show: plan_no_index
EXPLAIN FORMAT=TREE SELECT event_id, amount FROM events WHERE user_id = 42;

CREATE INDEX ix_events_user ON events (user_id);

-- show: plan_with_index
EXPLAIN FORMAT=TREE SELECT event_id, amount FROM events WHERE user_id = 42;

-- check: lookup_by_user
SELECT COUNT(*) AS events, SUM(amount) AS total FROM events WHERE user_id = 42;

-- 2. Composite index: (user_id, created_at) is sorted by user_id, then by created_at
--    inside each user, like a phone book sorted by surname then first name. It serves
--    "user_id = ?", "user_id = ? AND created_at range" and "user_id = ? ORDER BY
--    created_at" (the left prefix). It does not help "created_at = ?" alone, just as a
--    phone book does not help find everyone called Priya. (MySQL 8.0.13+ can sometimes
--    use a "skip scan" there, one probe per distinct user_id: only cheap when the first
--    column has few distinct values.) Put equality columns first, the range column last.
CREATE INDEX ix_events_user_time ON events (user_id, created_at);

-- show: plan_left_prefix_used
EXPLAIN FORMAT=TREE SELECT event_id FROM events
WHERE user_id = 42 AND created_at >= DATE '2025-01-01';

-- show: plan_left_prefix_missing
EXPLAIN FORMAT=TREE SELECT event_id FROM events WHERE created_at = DATE '2025-01-01';

-- check: user_in_2025
SELECT COUNT(*) AS events FROM events WHERE user_id = 42 AND created_at >= DATE '2025-01-01';

--    The composite index makes the single-column index on user_id redundant: anything
--    ix_events_user can do, the left prefix of ix_events_user_time does too. Redundant
--    indexes cost disk, memory and time on every INSERT/UPDATE/DELETE.
--    MySQL's DROP INDEX names the table.
DROP INDEX ix_events_user ON events;

-- 3. Covering index: if the index holds every column the query needs, the table is not
--    read at all ("Covering index lookup", "Using index" in the table format). MySQL has
--    no INCLUDE clause, so the extra column becomes a trailing key column. Every InnoDB
--    secondary index also carries the primary key, so event_id is covered for free.
CREATE INDEX ix_events_user_cover ON events (user_id, amount);

-- show: plan_covering
EXPLAIN FORMAT=TREE SELECT user_id, SUM(amount) FROM events WHERE user_id = 42 GROUP BY user_id;

-- 4. Partial index: MySQL has none (no CREATE INDEX ... WHERE). The closest is a
--    functional index (8.0.13+) on an expression that is NULL for the rows you do not
--    care about. Unlike Oracle, InnoDB DOES store NULL keys, so this index is not
--    smaller than a normal one; it only gives the optimizer an index on exactly the
--    expression the query uses. The query must repeat the expression word for word.
CREATE INDEX ix_events_open ON events ((CASE WHEN status = 'open' THEN user_id END));

-- show: plan_partial
EXPLAIN FORMAT=TREE SELECT event_id FROM events WHERE (CASE WHEN status = 'open' THEN user_id END) = 51;

-- check: open_events_for_user
SELECT COUNT(*) AS open_events FROM events WHERE (CASE WHEN status = 'open' THEN user_id END) = 51;

-- 5. Expression index and sargability. "Sargable" (Search ARGument ABLE) means the
--    predicate can use an index: column OP value. Wrapping the column in a function
--    hides it: an index on email cannot find LOWER(email) = '...', because the index is
--    sorted by email, not by LOWER(email). Either index the expression itself (a
--    functional index needs the extra parentheses, 8.0.13+)...
--    Note: MySQL's default collation (utf8mb4_0900_ai_ci) is already case-insensitive,
--    so email = 'user42@example.com' would match without LOWER at all, on a plain index.
CREATE INDEX ix_events_email_lower ON events ((LOWER(email)));
ANALYZE TABLE events;

-- show: plan_expression_index
EXPLAIN FORMAT=TREE SELECT event_id FROM events WHERE LOWER(email) = 'user42@example.com';

-- check: case_insensitive_lookup
SELECT COUNT(*) AS events FROM events WHERE LOWER(email) = 'user42@example.com';

--    ...or rewrite the predicate so the bare column is compared with a range. A month
--    filter written with EXTRACT cannot seek into the index on created_at (at best it
--    reads the whole index); the equivalent half-open range seeks straight to March and
--    returns exactly the same rows.
CREATE INDEX ix_events_created ON events (created_at);

-- show: plan_not_sargable
EXPLAIN FORMAT=TREE SELECT COUNT(*) FROM events WHERE EXTRACT(YEAR FROM created_at) = 2025 AND EXTRACT(MONTH FROM created_at) = 3;

-- show: plan_sargable
EXPLAIN FORMAT=TREE SELECT COUNT(*) FROM events WHERE created_at >= DATE '2025-03-01' AND created_at < DATE '2025-04-01';

-- check: sargable_rewrite_same_rows
SELECT (SELECT COUNT(*) FROM events
        WHERE EXTRACT(YEAR FROM created_at) = 2025 AND EXTRACT(MONTH FROM created_at) = 3) AS with_function,
       (SELECT COUNT(*) FROM events
        WHERE created_at >= DATE '2025-03-01' AND created_at < DATE '2025-04-01') AS with_range;

-- 6. Unique index: the index refuses a second row with the same key. A PRIMARY KEY or
--    UNIQUE constraint creates one behind the scenes.
CREATE UNIQUE INDEX ux_events_external_ref ON events (external_ref);

-- expect-error
INSERT INTO events (event_id, user_id, status, email, amount, created_at, external_ref)
VALUES (10001, 1, 'open', 'x@example.com', 1, DATE '2025-01-01', 'EXT7');

--    NULLs: in MySQL, PostgreSQL and Oracle a unique index accepts any number of NULLs
--    (NULL is not equal to NULL). SQL Server accepts only ONE NULL.
CREATE TABLE accounts (account_id INTEGER PRIMARY KEY, tax_code VARCHAR(20));
CREATE UNIQUE INDEX ux_accounts_tax_code ON accounts (tax_code);
INSERT INTO accounts VALUES (1, NULL);
INSERT INTO accounts VALUES (2, NULL);
INSERT INTO accounts VALUES (3, 'GB123');

-- expect-error
INSERT INTO accounts VALUES (4, 'GB123');

-- check: nulls_in_unique_index
SELECT COUNT(*) AS accounts, COUNT(tax_code) AS with_tax_code FROM accounts;

-- 7. The catalog: information_schema.statistics has one row per index COLUMN
--    (SHOW INDEX FROM events shows the same). non_unique is 0 for unique indexes. The
--    primary key (always called PRIMARY in MySQL) is left out to match the other
--    databases.
-- check: index_list unordered
SELECT DISTINCT index_name, 1 - non_unique AS is_unique
FROM information_schema.statistics
WHERE table_schema = DATABASE()
  AND table_name = 'events'
  AND (index_name LIKE 'ix%' OR index_name LIKE 'ux%');

--    Columns in key order. A functional index has NULL in column_name and the
--    expression in the expression column, so the plain indexes are picked by name.
-- check: index_columns
SELECT index_name, seq_in_index AS position, column_name
FROM information_schema.statistics
WHERE table_schema = DATABASE()
  AND table_name = 'events'
  AND index_name IN ('ix_events_user_time', 'ix_events_user_cover', 'ux_events_external_ref')
ORDER BY index_name, seq_in_index;

-- 8. Reading plans. EXPLAIN shows the plan the optimizer WOULD use, with estimated rows
--    and costs. EXPLAIN ANALYZE (8.0.18+) also RUNS the query and adds the actual rows,
--    loops and times per step: compare estimated and actual rows, a big gap means stale
--    statistics. EXPLAIN FORMAT=JSON has the most detail.
-- show: plan_analyze
EXPLAIN ANALYZE
SELECT e.user_id, COUNT(*)
FROM events e
WHERE e.user_id BETWEEN 40 AND 45 AND e.created_at >= DATE '2025-01-01'
GROUP BY e.user_id;
